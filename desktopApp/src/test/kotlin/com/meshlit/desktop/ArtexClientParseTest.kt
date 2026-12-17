package com.meshlit.desktop

import org.junit.Assert.*
import org.junit.Test

class ArtexClientParseTest {
    @Test fun loopbackMayUsePlainHttp() {
        val base = ArtexClient.parse("http://127.0.0.1:8787")
        assertTrue(base.loopback)
        assertEquals("http://127.0.0.1:8787", base.uri.toString())
    }

    @Test fun localhostAndIpv6LoopbackAreAlsoLoopback() {
        assertTrue(ArtexClient.parse("http://localhost:8787").loopback)
        assertTrue(ArtexClient.parse("http://[::1]:8787").loopback)
    }

    @Test fun aRemoteArttexMustUseHttps() {
        assertThrows(IllegalArgumentException::class.java) { ArtexClient.parse("http://arttex.example:8787") }
        assertFalse(ArtexClient.parse("https://arttex.example").loopback)
    }

    @Test fun theApiPathIsAcceptedAndStripped() {
        assertEquals("http://127.0.0.1:8787", ArtexClient.parse("http://127.0.0.1:8787/api").uri.toString())
    }

    @Test fun anyOtherPathIsRejected() {
        assertThrows(IllegalArgumentException::class.java) { ArtexClient.parse("http://127.0.0.1:8787/dashboard") }
    }

    @Test fun credentialsQueryAndFragmentAreRejected() {
        assertThrows(IllegalArgumentException::class.java) { ArtexClient.parse("http://user:pass@127.0.0.1:8787") }
        assertThrows(IllegalArgumentException::class.java) { ArtexClient.parse("http://127.0.0.1:8787?token=abc") }
        assertThrows(IllegalArgumentException::class.java) { ArtexClient.parse("http://127.0.0.1:8787#frag") }
    }

    @Test fun anEmptyOrWhitespaceAddressIsRejected() {
        assertThrows(IllegalArgumentException::class.java) { ArtexClient.parse("") }
        assertThrows(IllegalArgumentException::class.java) { ArtexClient.parse("   ") }
    }

    @Test fun anOpenSessionRequiresANonBlankToken() {
        val base = ArtexClient.parse("http://127.0.0.1:8787")
        assertThrows(IllegalArgumentException::class.java) { ArtexClient.open(base, "") }
        assertThrows(IllegalArgumentException::class.java) { ArtexClient.open(base, "token\nwith-newline") }
    }
}
