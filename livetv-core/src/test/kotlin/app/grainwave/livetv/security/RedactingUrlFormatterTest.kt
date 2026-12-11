// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.security

import app.grainwave.livetv.source.SourceKind
import org.junit.Assert.assertEquals
import org.junit.Test

class RedactingUrlFormatterTest {
    @Test
    fun `userinfo is stripped and port preserved`() {
        assertEquals(
            "https://example.com:8080/path/file.m3u8?x=1",
            RedactingUrlFormatter.formatUrl("https://user:s3cret@example.com:8080/path/file.m3u8?x=1"),
        )
    }

    @Test
    fun `userinfo without password is stripped`() {
        assertEquals(
            "https://example.com/",
            RedactingUrlFormatter.formatUrl("https://user@example.com/"),
        )
    }

    @Test
    fun `at signs in path and query are not treated as userinfo`() {
        assertEquals(
            "https://example.com/@user/p?email=a@b.com&token=***",
            RedactingUrlFormatter.formatUrl("https://example.com/@user/p?email=a@b.com&token=s3cret"),
        )
    }

    @Test
    fun `sensitive query value is masked and other params kept`() {
        assertEquals(
            "https://example.com/list.m3u8?token=***&x=1",
            RedactingUrlFormatter.formatUrl("https://example.com/list.m3u8?token=abc&x=1"),
        )
    }

    @Test
    fun `every sensitive query key is masked case-insensitively`() {
        val keys =
            listOf(
                "token",
                "access_token",
                "auth",
                "password",
                "pass",
                "passwd",
                "key",
                "api_key",
                "session",
                "expires",
                "signature",
                "sig",
            )
        for (key in keys) {
            assertEquals(
                "key $key",
                "https://h/?$key=***&x=1",
                RedactingUrlFormatter.formatUrl("https://h/?$key=abc&x=1"),
            )
        }
        assertEquals(
            "https://h/?TOKEN=***&Access_Token=***&x=1",
            RedactingUrlFormatter.formatUrl("https://h/?TOKEN=abc&Access_Token=def&x=1"),
        )
    }

    @Test
    fun `similarly named query keys are left alone`() {
        val url = "https://h/?tokens=abc&monkey=see&keyboard=1&x=1"
        assertEquals(url, RedactingUrlFormatter.formatUrl(url))
    }

    @Test
    fun `empty sensitive value is masked and valueless key left alone`() {
        assertEquals(
            "https://h/?token=***&session&x=1",
            RedactingUrlFormatter.formatUrl("https://h/?token=&session&x=1"),
        )
    }

    @Test
    fun `query value containing equals signs is fully masked`() {
        assertEquals(
            "https://h/?auth=***&x=1",
            RedactingUrlFormatter.formatUrl("https://h/?auth=a=b=c&x=1"),
        )
    }

    @Test
    fun `trailing ampersand and fragment are preserved`() {
        assertEquals(
            "https://h/p?token=***&x=1#section-2",
            RedactingUrlFormatter.formatUrl("https://h/p?token=abc&x=1#section-2"),
        )
        assertEquals(
            "https://h/p?token=***&",
            RedactingUrlFormatter.formatUrl("https://h/p?token=abc&"),
        )
    }

    @Test
    fun `question mark inside fragment is not a query`() {
        val url = "https://h/p#next?token=abc"
        assertEquals(url, RedactingUrlFormatter.formatUrl(url))
    }

    @Test
    fun `percent encoded sensitive key is masked`() {
        assertEquals(
            "https://h/?tok%65n=***&x=1",
            RedactingUrlFormatter.formatUrl("https://h/?tok%65n=abc&x=1"),
        )
    }

    @Test
    fun `live credentials are masked`() {
        assertEquals(
            "http://panel.example:8080/live/***/***/123.ts",
            RedactingUrlFormatter.formatUrl("http://panel.example:8080/live/alice/s3cret/123.ts"),
        )
    }

    @Test
    fun `live credentials are masked for every kind`() {
        for (kind in SourceKind.entries) {
            assertEquals(
                "kind $kind",
                "http://h/live/***/***/123.ts",
                RedactingUrlFormatter.formatUrl("http://h/live/alice/s3cret/123.ts", kind),
            )
        }
    }

    @Test
    fun `live credentials are masked without a trailing stream segment`() {
        assertEquals(
            "http://h/live/***/***",
            RedactingUrlFormatter.formatUrl("http://h/live/alice/s3cret"),
        )
    }

    @Test
    fun `a lone live segment is left unmasked`() {
        assertEquals(
            "http://h/live/alice",
            RedactingUrlFormatter.formatUrl("http://h/live/alice", SourceKind.M3U),
        )
    }

    @Test
    fun `empty live segments are not masked`() {
        assertEquals(
            "http://h/live//123.ts",
            RedactingUrlFormatter.formatUrl("http://h/live//123.ts"),
        )
        assertEquals(
            "http://h/live/alice/",
            RedactingUrlFormatter.formatUrl("http://h/live/alice/"),
        )
    }

    @Test
    fun `relative live url credentials are masked`() {
        assertEquals(
            "/live/***/***/123.ts",
            RedactingUrlFormatter.formatUrl("/live/alice/s3cret/123.ts"),
        )
    }

    @Test
    fun `uppercase live prefix is masked`() {
        assertEquals(
            "http://h/LIVE/***/***/123.ts",
            RedactingUrlFormatter.formatUrl("http://h/LIVE/alice/s3cret/123.ts"),
        )
    }

    @Test
    fun `userinfo live credentials and token are masked together`() {
        assertEquals(
            "https://h/live/***/***/1.ts?token=***&x=1",
            RedactingUrlFormatter.formatUrl(
                "https://user:pass@h/live/alice/s3cret/1.ts?token=abc&x=1",
                SourceKind.M3U,
            ),
        )
    }

    @Test
    fun `clean urls pass through byte-identical`() {
        val urls =
            listOf(
                "https://gateway.example:8443/api/channels?group=Family&sort=name",
                "http://192.168.1.20:8080/playlist.m3u8?id=42&output=ts",
                "https://example.com/live/news",
                "/guide/today.html?day=mon",
            )
        for (url in urls) {
            assertEquals(url, RedactingUrlFormatter.formatUrl(url))
        }
        assertEquals(
            "https://h/get.php?username=alice&type=m3u_plus",
            RedactingUrlFormatter.formatUrl(
                "https://h/get.php?username=alice&type=m3u_plus",
                SourceKind.M3U,
            ),
        )
    }

    @Test
    fun `empty and blank urls pass through`() {
        assertEquals("", RedactingUrlFormatter.formatUrl(""))
        assertEquals("   ", RedactingUrlFormatter.formatUrl("   "))
    }

    @Test
    fun `redactText replaces every occurrence of a secret`() {
        assertEquals(
            "password *** rejected; *** again",
            RedactingUrlFormatter.redactText("password hunter2 rejected; hunter2 again", listOf("hunter2")),
        )
    }

    @Test
    fun `redactText masks longest secret first`() {
        assertEquals(
            "token is *** end",
            RedactingUrlFormatter.redactText("token is s3cret-long end", listOf("s3cret", "s3cret-long")),
        )
    }

    @Test
    fun `redactText ignores empty blank and short secrets`() {
        assertEquals(
            "ab plain text",
            RedactingUrlFormatter.redactText("ab plain text", listOf("", "   ", "ab")),
        )
    }

    @Test
    fun `redactText treats secrets literally not as regex`() {
        assertEquals(
            "literal ***0rd and pattern pXssYw0rd",
            RedactingUrlFormatter.redactText("literal p.ss*w0rd and pattern pXssYw0rd", listOf("p.ss*w")),
        )
    }

    @Test
    fun `redactText redacts embedded urls even without secrets`() {
        assertEquals(
            "loading https://h/live/***/***/123.ts?token=***&x=1 done",
            RedactingUrlFormatter.redactText(
                "loading https://user:pass@h/live/alice/s3cret/123.ts?token=abc&x=1 done",
            ),
        )
    }

    @Test
    fun `redactText leaves clean embedded urls and punctuation alone`() {
        assertEquals(
            "see (https://example.com/guide?day=mon).",
            RedactingUrlFormatter.redactText("see (https://example.com/guide?day=mon)."),
        )
    }

    @Test
    fun `redactText keeps trailing punctuation after a redacted embedded url`() {
        assertEquals(
            "failed (https://h/p?token=***).",
            RedactingUrlFormatter.redactText("failed (https://h/p?token=abc)."),
        )
    }

    @Test
    fun `redactText replaces secrets inside otherwise clean urls`() {
        assertEquals(
            "open https://h/p?x=*** now",
            RedactingUrlFormatter.redactText("open https://h/p?x=hunter2 now", listOf("hunter2")),
        )
    }

    @Test
    fun `redactText leaves plain text unchanged by default`() {
        assertEquals("nothing to hide", RedactingUrlFormatter.redactText("nothing to hide"))
    }
}
