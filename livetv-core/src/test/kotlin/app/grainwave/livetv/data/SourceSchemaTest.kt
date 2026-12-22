// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.data

import androidx.sqlite.db.SupportSQLiteDatabase
import app.grainwave.livetv.source.SourceCascadeDeleter
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy
import java.security.MessageDigest

/**
 * Guards the exported Room schemas: v1 stays as shipped, v2 adds the direct-source tables.
 * Gradle unit tests run with the module dir (`livetv-core`) as working dir, so the schema dir
 * is the module-relative `schemas/...`; the repo-root path is tried as a fallback.
 */
class SourceSchemaTest {
    private fun schemaFile(version: Int): File {
        val relative = "schemas/${LiveTvDatabase::class.qualifiedName}/$version.json"
        val candidates = listOf(File(relative), File("livetv-core/$relative"))
        return candidates.firstOrNull { it.isFile }
            ?: error("schema $version.json not found; searched: ${candidates.map { it.absolutePath }}")
    }

    private fun database(version: Int): JsonObject =
        Json.parseToJsonElement(schemaFile(version).readText()).jsonObject["database"]!!.jsonObject

    private fun entities(database: JsonObject): List<JsonObject> =
        database["entities"]!!.jsonArray.map { it.jsonObject }

    private fun entity(database: JsonObject, tableName: String): JsonObject =
        entities(database).single { it["tableName"]!!.jsonPrimitive.content == tableName }

    private fun columnNames(entity: JsonObject): List<String> =
        entity["fields"]!!.jsonArray.map { it.jsonObject["columnName"]!!.jsonPrimitive.content }

    private fun indexColumns(entity: JsonObject): List<List<String>> =
        entity["indices"]?.jsonArray?.map { index ->
            index.jsonObject["columnNames"]!!.jsonArray.map { it.jsonPrimitive.content }
        } ?: emptyList()

    private fun primaryKeyColumns(entity: JsonObject): List<String> =
        entity["primaryKey"]!!.jsonObject["columnNames"]!!.jsonArray.map { it.jsonPrimitive.content }

    private fun version(database: JsonObject): Int =
        database["version"]!!.jsonPrimitive.content.toInt()

    private val expectedProgrammeIndexes = listOf(
        listOf("sourceId", "channelExternalId", "startUtcMs"),
        listOf("sourceId", "endUtcMs", "startUtcMs"),
    )

    @Test
    fun `both exported schemas exist and carry their versions`() {
        assertTrue(schemaFile(1).isFile)
        assertTrue(schemaFile(2).isFile)
        assertEquals(1, version(database(1)))
        assertEquals(2, version(database(2)))
    }

    @Test
    fun `v2 adds the source and programme tables with programme indexes and primary keys`() {
        val database = database(2)
        val tables = entities(database).map { it["tableName"]!!.jsonPrimitive.content }
        listOf("livetv_sources", "livetv_programmes", "livetv_programmes_staging", "livetv_local_ids")
            .forEach { assertTrue("missing table $it in $tables", it in tables) }

        listOf("livetv_programmes", "livetv_programmes_staging").forEach { table ->
            val programmes = entity(database, table)
            assertEquals(expectedProgrammeIndexes, indexColumns(programmes))
            assertEquals(
                listOf("sourceId", "channelExternalId", "startUtcMs", "title"),
                primaryKeyColumns(programmes),
            )
        }
        assertEquals(listOf("sourceId"), primaryKeyColumns(entity(database, "livetv_sources")))
        assertEquals(
            listOf("sourceId", "externalId"),
            primaryKeyColumns(entity(database, "livetv_local_ids")),
        )
    }

    @Test
    fun `v2 livetv_channels gains externalId and streamRef while v1 did not have them`() {
        val v2Channels = entity(database(2), "livetv_channels")
        assertTrue("externalId" in columnNames(v2Channels))
        assertTrue("streamRef" in columnNames(v2Channels))

        val v1Channels = entity(database(1), "livetv_channels")
        assertTrue("externalId" !in columnNames(v1Channels))
        assertTrue("streamRef" !in columnNames(v1Channels))
    }

    @Test
    fun `stableGroupId matches the SHA-256 first-eight-hex-chars vector`() {
        val title = "News"
        val hex = MessageDigest.getInstance("SHA-256")
            .digest(title.toByteArray(Charsets.UTF_8))
            .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
        val masked = hex.substring(0, 8).toLong(16).toInt() and 0x7fffffff
        val expected = if (masked == 0) 1 else masked
        assertEquals(expected, stableGroupId(title))
    }

    @Test
    fun `stableGroupId is always positive and non-zero`() {
        val titles = listOf("", "News", "Sports", "Movies", "24/7", "Ünïcodé")
        titles.forEach { title ->
            assertTrue("stableGroupId('$title') must be positive", stableGroupId(title) > 0)
        }
        assertEquals(1, stableGroupId("Anything") { 0 })
        assertTrue(assignStableGroupIds(titles).values.all { it > 0 })
    }

    @Test
    fun `stable group ids are deterministic and assign keeps distinct titles in input order`() {
        val titles = listOf("News", "Sports", "News", "Movies", "Sports")
        assertEquals(stableGroupId("News"), stableGroupId("News"))
        val first = assignStableGroupIds(titles)
        assertEquals(first, assignStableGroupIds(titles))
        assertEquals(listOf("News", "Sports", "Movies"), first.keys.toList())
        assertEquals(first.values.toSet().size, first.size)
    }

    @Test
    fun `assignStableGroupIds salts colliding titles until unique`() {
        // Real SHA-256 collisions are infeasible to find, so force them: "Beta" and
        // even its "#2" salt collide with "Alpha"; only the "#3" salt is unique.
        val collidingHash: (String) -> Int = { title ->
            when (title) {
                "Alpha", "Beta", "Beta#2" -> 42
                "Beta#3" -> 43
                else -> title.hashCode()
            }
        }
        val assigned = assignStableGroupIds(listOf("Alpha", "Beta", "Alpha"), collidingHash)
        assertEquals(mapOf("Alpha" to 42, "Beta" to 43), assigned)
        assertEquals(listOf("Alpha", "Beta"), assigned.keys.toList())
        assertEquals(assigned, assignStableGroupIds(listOf("Alpha", "Beta", "Alpha"), collidingHash))
    }

    @Test
    fun `v5 schema drops staging secondary index while keeping live programme index`() {
        val database = database(5)
        assertEquals(5, version(database))
        assertEquals(
            listOf(listOf("sourceId", "endUtcMs", "startUtcMs")),
            indexColumns(entity(database, "livetv_programmes")),
        )
        assertTrue(indexColumns(entity(database, "livetv_programmes_staging")).isEmpty())
    }

    @Test
    fun `MIGRATION_4_5 drops staging secondary index with exact SQL`() {
        assertEquals(4, LiveTvDatabase.MIGRATION_4_5.startVersion)
        assertEquals(5, LiveTvDatabase.MIGRATION_4_5.endVersion)
        val executedSql = mutableListOf<String>()
        val db = Proxy.newProxyInstance(
            SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java),
        ) { _, method, args ->
            if (method.name == "execSQL" && args != null && args.isNotEmpty()) {
                executedSql.add(args[0] as String)
            }
            null
        } as SupportSQLiteDatabase

        LiveTvDatabase.MIGRATION_4_5.migrate(db)

        assertEquals(
            listOf("DROP INDEX IF EXISTS `index_livetv_programmes_staging_sourceId_endUtcMs_startUtcMs`"),
            executedSql,
        )
    }

    @Test
    fun `MIGRATION_9_10 adds the sportsOnly column the v10 schema declares and clears gateway etags`() {
        val executedSql = mutableListOf<String>()
        val db = Proxy.newProxyInstance(
            SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java),
        ) { _, method, args ->
            if (method.name == "execSQL" && args != null && args.isNotEmpty()) {
                executedSql.add(args[0] as String)
            }
            null
        } as SupportSQLiteDatabase

        LiveTvDatabase.MIGRATION_9_10.migrate(db)

        assertEquals(
            listOf(
                "ALTER TABLE `livetv_groups` ADD COLUMN `sportsOnly` INTEGER NOT NULL DEFAULT 0",
                "UPDATE `livetv_meta` SET `token` = '' WHERE `scope` NOT LIKE 'src:%'",
            ),
            executedSql.drop(1),
        )
        val column =
            entity(database(10), "livetv_groups")["fields"]!!.jsonArray
                .map { it.jsonObject }
                .single { it["columnName"]!!.jsonPrimitive.content == "sportsOnly" }
        assertEquals("INTEGER", column["affinity"]!!.jsonPrimitive.content)
        assertEquals("true", column["notNull"]!!.jsonPrimitive.content)
        assertEquals("0", column["defaultValue"]!!.jsonPrimitive.content)
    }

    @Test
    fun `SourceCascadeDeleter default chunk size is 25000`() {
        assertEquals(25_000, SourceCascadeDeleter.DEFAULT_CHUNK_SIZE)
    }
}
