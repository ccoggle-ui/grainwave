// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.source

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.Collections
import java.util.concurrent.Executors
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Row 44 regression: the preflight probe must not read the playlist body on
 * the calling thread. Reading the fetched stream does socket I/O, which
 * throws on the Android main thread once the body outgrows the first
 * buffered chunk, so a large playlist failed from the Main-scope wizard.
 * The second case pins the same guarantee for the import pipeline
 * ([SourceImporter.importInto] body reads and writer calls).
 */
class SourcePreflightOffMainThreadTest {

    @Test
    fun `probe reads the playlist body off the calling thread`() {
        // Thread identity, not names: under -ea kotlinx-coroutines debug mode appends
        // " @coroutine#N" to a thread's name while a coroutine runs on it, so exact
        // name comparisons fail even when the work ran on the right thread.
        val callerThreads = Collections.synchronizedList(mutableListOf<Thread>())
        val ioThreads = Collections.synchronizedList(mutableListOf<Thread>())
        val callerDispatcher =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, CALLER_THREAD_NAME).also { callerThreads.add(it) }
            }.asCoroutineDispatcher()
        val ioDispatcher =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, IO_THREAD_NAME).also { ioThreads.add(it) }
            }.asCoroutineDispatcher()
        try {
            val body = RecordingInputStream(PLAYLIST)
            val fetcher =
                object : SourceFetcher {
                    override suspend fun open(
                        url: String,
                        headers: Map<String, String>,
                    ): FetchResponse = FetchResponse(200, body, url)
                }

            val callerThread =
                runBlocking(callerDispatcher) {
                    val callingThread = Thread.currentThread()
                    val result = SourcePreflight.probe(config(), fetcher, ioDispatcher = ioDispatcher)
                    assertEquals(
                        PreflightResult.Ok(channelCount = 3, groupTitles = listOf("News", "Sports")),
                        result,
                    )
                    callingThread
                }

            assertSame(callerThreads.single(), callerThread)
            val ioThread = ioThreads.single()
            assertTrue("expected body reads", body.readThreads.isNotEmpty())
            assertTrue(
                "body reads ran on ${body.readThreads.map { it.name }}, expected only the io thread " +
                    "(${ioThread.name}) and never the caller thread (${callerThread.name})",
                body.readThreads.none { it === callerThread } && body.readThreads.all { it === ioThread },
            )
        } finally {
            callerDispatcher.close()
            ioDispatcher.close()
        }
    }

    @Test
    fun `importInto reads the playlist body and calls the writer off the calling thread`() {
        val callerThreads = Collections.synchronizedList(mutableListOf<Thread>())
        val ioThreads = Collections.synchronizedList(mutableListOf<Thread>())
        val callerDispatcher =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, CALLER_THREAD_NAME).also { callerThreads.add(it) }
            }.asCoroutineDispatcher()
        val ioDispatcher =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, IO_THREAD_NAME).also { ioThreads.add(it) }
            }.asCoroutineDispatcher()
        try {
            val body = RecordingInputStream(PLAYLIST)
            val fetcher =
                object : SourceFetcher {
                    override suspend fun open(
                        url: String,
                        headers: Map<String, String>,
                    ): FetchResponse = FetchResponse(200, body, url)
                }
            val writer = RecordingWriter()
            val importer = SourceImporter(fetcher = fetcher, ioDispatcher = ioDispatcher)

            val callerThread =
                runBlocking(callerDispatcher) {
                    val callingThread = Thread.currentThread()
                    val outcome = importer.importInto(config(), selectedGroups = null, writer = writer) { }
                    assertEquals(
                        ImportOutcome.Success(channelCount = 3, groupCount = 2, epgMatched = 0),
                        outcome,
                    )
                    callingThread
                }

            assertSame(callerThreads.single(), callerThread)
            val ioThread = ioThreads.single()
            assertTrue("expected body reads", body.readThreads.isNotEmpty())
            assertTrue(
                "body reads ran on ${body.readThreads.map { it.name }}, expected only the io thread " +
                    "(${ioThread.name}) and never the caller thread (${callerThread.name})",
                body.readThreads.none { it === callerThread } && body.readThreads.all { it === ioThread },
            )
            assertTrue(
                "writer calls ran on ${writer.callThreads.map { it.name }}, expected only the io thread " +
                    "(${ioThread.name}) and never the caller thread (${callerThread.name})",
                writer.callThreads.isNotEmpty() &&
                    writer.callThreads.none { it === callerThread } &&
                    writer.callThreads.all { it === ioThread },
            )
        } finally {
            callerDispatcher.close()
            ioDispatcher.close()
        }
    }

    private fun config(): SourceConfig =
        SourceConfig(
            id = SourceId("probe-source"),
            kind = SourceKind.M3U,
            label = "Test source",
            playlistUrl = "https://example.com/list.m3u",
            epgUrl = null,
            credentialRef = null,
            enabled = true,
            headers = emptyMap(),
            hideAdultGroups = false,
            tlsPinSha256 = null,
            lastRefreshMs = null,
            channelCount = 0,
            createdAtMs = 0L,
        )

    /** Records the thread performing each writer call. */
    private class RecordingWriter : SourceWriter {
        val callThreads: MutableList<Thread> = Collections.synchronizedList(mutableListOf())

        private fun record() {
            callThreads.add(Thread.currentThread())
        }

        override suspend fun replaceCatalog(
            sourceId: SourceId,
            channels: List<ParsedChannel>,
            groups: List<String>,
        ) = record()

        override suspend fun stageProgrammes(
            sourceId: SourceId,
            batch: List<ParsedProgramme>,
        ) = record()

        override suspend fun commitProgrammeSwap(
            sourceId: SourceId,
            matchedExternalIds: Set<String>,
            nowMs: Long,
        ) = record()

        override suspend fun clearProgrammeStaging(sourceId: SourceId) = record()

        override suspend fun updateSourceMetadata(
            sourceId: SourceId,
            lastRefreshMs: Long?,
            lastRefreshError: String?,
            epgMatchedCount: Int?,
            channelCount: Int?,
        ) = record()
    }

    /** Records the thread performing each read. */
    private class RecordingInputStream(
        text: String,
    ) : InputStream() {
        private val delegate = ByteArrayInputStream(text.toByteArray(Charsets.UTF_8))

        val readThreads: MutableList<Thread> = Collections.synchronizedList(mutableListOf())

        override fun read(): Int {
            readThreads.add(Thread.currentThread())
            return delegate.read()
        }

        override fun read(
            buffer: ByteArray,
            offset: Int,
            length: Int,
        ): Int {
            readThreads.add(Thread.currentThread())
            return delegate.read(buffer, offset, length)
        }

        override fun close() = delegate.close()
    }

    private companion object {
        const val CALLER_THREAD_NAME: String = "probe-caller"
        const val IO_THREAD_NAME: String = "probe-io"

        val PLAYLIST: String =
            """
            #EXTM3U
            #EXTINF:-1 group-title="News",Channel One
            https://stream.example/one.m3u8
            #EXTINF:-1 group-title="Sports",Channel Two
            https://stream.example/two.m3u8
            #EXTINF:-1 group-title="News",Channel Three
            https://stream.example/three.m3u8
            """.trimIndent() + "\n"
    }
}
