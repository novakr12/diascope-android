package io.github.novakr12.diascope

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

private const val TOKEN = "0123456789abcdef0123456789abcdef"
private const val CERT = "fedcba9876543210fedcba9876543210"

class AddressTest {
    @Test
    fun privateIpv4AddressesAreAccepted() {
        val accepted = mapOf(
            "192.168.1.20" to "192.168.1.20:8420",
            "http://192.168.1.20:8420" to "192.168.1.20:8420",
            "http://192.168.1.20:8420/some/page?x=1#y" to "192.168.1.20:8420",
            "10.0.0.1:1" to "10.0.0.1:1",
            "172.16.0.1" to "172.16.0.1:8420",
            "172.31.255.255" to "172.31.255.255:8420",
            "169.254.1.1" to "169.254.1.1:8420",
            "100.64.0.1" to "100.64.0.1:8420",
            "100.127.255.254" to "100.127.255.254:8420",
        )
        accepted.forEach { (text, expected) ->
            assertEquals(text, expected, parseAddress(text)?.toString())
        }
    }

    @Test
    fun localHostNamesAreAccepted() {
        val accepted = mapOf(
            " Photo-PC " to "photo-pc:8420",
            "HTTP://photo-pc:9000/" to "photo-pc:9000",
            "photo-pc.tail1234.ts.net" to "photo-pc.tail1234.ts.net:8420",
            "photo-pc.tail1234.ts.net." to "photo-pc.tail1234.ts.net:8420",
            "photo-pc.local" to "photo-pc.local:8420",
            "nas.lan" to "nas.lan:8420",
            "nas.home" to "nas.home:8420",
            "nas.internal" to "nas.internal:8420",
            "nas.localdomain" to "nas.localdomain:8420",
            "nas.home.arpa" to "nas.home.arpa:8420",
        )
        accepted.forEach { (text, expected) ->
            assertEquals(text, expected, parseAddress(text)?.toString())
        }
    }

    @Test
    fun privateIpv6AddressesAreAccepted() {
        val accepted = mapOf(
            "[fd7a:115c:a1e0::1]:8420" to "[fd7a:115c:a1e0::1]:8420",
            "fd7a:115c:a1e0::1" to "[fd7a:115c:a1e0::1]:8420",
            "[fe80::1]" to "[fe80::1]:8420",
        )
        accepted.forEach { (text, expected) ->
            assertEquals(text, expected, parseAddress(text)?.toString())
        }
    }

    @Test
    fun malformedAndForeignTextIsRefused() {
        val refused = listOf(
            "",
            " ",
            "http://",
            "https://192.168.1.20",
            "ftp://192.168.1.20",
            "example.com",
            "evil.example:8420",
            "192.168.1.20.evil.example",
            "ts.net.evil.example",
            "evilts.net",
            "user@192.168.1.20",
            "http://192.168.1.20@evil.example",
            "photo pc",
            "photo..pc",
        )
        refused.forEach { text -> assertNull(text, parseAddress(text)) }
    }

    @Test
    fun addressesOutsidePrivateRangesAreRefused() {
        val refused = listOf(
            "8.8.8.8",
            "172.32.0.1",
            "172.15.0.1",
            "100.63.0.1",
            "100.128.0.1",
            "192.169.1.1",
            "127.0.0.1",
            "0.0.0.0",
            "10.0.0.256",
            "010.0.0.1",
            "0x0a000001",
            "167772161",
            "10.1",
            "nas.local.1",
        )
        refused.forEach { text -> assertNull(text, parseAddress(text)) }
    }

    @Test
    fun badPortsAreRefused() {
        val refused = listOf(
            "192.168.1.20:0",
            "192.168.1.20:65536",
            "192.168.1.20:+80",
            "192.168.1.20:abc",
            "192.168.1.20:8420:1",
        )
        refused.forEach { text -> assertNull(text, parseAddress(text)) }
    }

    @Test
    fun publicAndBrokenIpv6AddressesAreRefused() {
        val refused = listOf(
            "[2001:4860:4860::8888]:8420",
            "[::1]:8420",
            "[::ffff:8.8.8.8]:8420",
            "[fd7a::1",
            "[192.168.1.20]",
        )
        refused.forEach { text -> assertNull(text, parseAddress(text)) }
    }

    @Test
    fun overlongHostNameIsRefused() {
        assertNull(parseAddress("a".repeat(254)))
    }

    @Test
    fun urlIsBuiltFromHostAndPort() {
        assertEquals("http://[fd7a::1]:80", Address("fd7a::1", 80).url)
        assertEquals("http://photo-pc:8420", Address("photo-pc", 8420).url)
    }

    @Test
    fun plainAddressesHaveNoToken() {
        for (text in listOf("192.168.1.20", "photo-pc:8420", "http://photo-pc:8420/")) {
            val address = parseAddress(text)!!
            assertEquals(text, "", address.token)
            assertEquals(text, address.toString(), address.saved)
        }
    }

    @Test
    fun tokenizedShareUrlsAreAccepted() {
        val accepted = listOf(
            "http://192.168.1.20:8420/?token=$TOKEN&cert=$CERT",
            "http://192.168.1.20:8420?token=$TOKEN&cert=$CERT",
            "http://192.168.1.20:8420/share?token=$TOKEN&cert=$CERT",
            "http://192.168.1.20:8420/?size=sm&token=$TOKEN&cert=$CERT&x=1",
            "192.168.1.20:8420/?token=$TOKEN&cert=$CERT",
            "http://photo-pc:8420/?token=$TOKEN&cert=$CERT#top",
        )
        for (text in accepted) {
            val address = parseAddress(text)!!
            assertEquals(text, TOKEN, address.token)
            assertEquals(text, "host:port".let { if ("photo-pc" in text) "photo-pc:8420" else "192.168.1.20:8420" }, address.toString())
        }
    }

    @Test
    fun theTokenIsKeptOutOfTheVisibleAddress() {
        val address = parseAddress("http://192.168.1.20:8420/?token=$TOKEN&cert=$CERT")!!
        assertEquals("192.168.1.20:8420", address.toString())
        assertEquals("https://192.168.1.20:8420", address.url)
        assertEquals("192.168.1.20:8420", address.copy(token = "", cert = "").toString())
        assertEquals("[fd7a::1]:8420", parseAddress("[fd7a::1]:8420/?token=$TOKEN&cert=$CERT")!!.toString())
    }

    @Test
    fun savedRoundTripsThroughTheParser() {
        val address = parseAddress("http://192.168.1.20:8420/?token=$TOKEN&cert=$CERT")!!
        assertEquals("http://192.168.1.20:8420/open#token=$TOKEN&cert=$CERT", address.saved)
        assertEquals(address, parseAddress(address.saved))
        assertEquals(TOKEN, parseAddress(address.saved)?.token)
        val gated = Address("photo-pc", 8420, TOKEN, CERT)
        assertEquals(gated, parseAddress(gated.saved))
        val ipv6 = Address("fd7a::1", 80, TOKEN, CERT)
        assertEquals("http://[fd7a::1]:80/open#token=$TOKEN&cert=$CERT", ipv6.saved)
        assertEquals(ipv6, parseAddress(ipv6.saved))
    }

    @Test
    fun aLinkWithACertificateIsEncrypted() {
        val link = "http://192.168.1.20:8420/open#token=$TOKEN&cert=$CERT"
        val address = parseAddress(link)!!
        assertEquals(Address("192.168.1.20", 8420, TOKEN, CERT), address)
        assertEquals("https://192.168.1.20:8420", address.url)
        assertEquals(link, address.saved)
        for (cert in listOf("short", CERT.uppercase(), CERT + "0", "g".repeat(32))) {
            assertNull(cert, parseAddress("http://192.168.1.20:8420/open#token=$TOKEN&cert=$cert"))
        }
        for (rest in listOf("cert=$CERT", "token=$TOKEN", "token=$TOKEN&", "token=$TOKEN&cert=")) {
            assertNull(rest, parseAddress("http://192.168.1.20:8420/open#$rest"))
        }
    }

    @Test
    fun tokenCaseIsKept() {
        assertEquals("AbCdEf_1234-x", parseAddress("http://192.168.1.20/?token=AbCdEf_1234-x&cert=$CERT")?.token)
    }

    @Test
    fun badTokensAreRefused() {
        val refused = listOf(
            "http://192.168.1.20:8420/?token=short&cert=$CERT",
            "http://192.168.1.20:8420/?token=${"a".repeat(129)}&cert=$CERT",
            "http://192.168.1.20:8420/?token=abc%2Fdefghij&cert=$CERT",
            "http://192.168.1.20:8420/?token=abc+defghij&cert=$CERT",
            "http://192.168.1.20:8420/?token=abc.defghij&cert=$CERT",
            "http://192.168.1.20:8420/?token=abc/defghij&cert=$CERT",
            "http://192.168.1.20:8420/?token=abc%20defghij&cert=$CERT",
        )
        refused.forEach { text -> assertNull(text, parseAddress(text)) }
    }

    @Test
    fun anEmptyTokenIsNoToken() {
        val address = parseAddress("http://192.168.1.20:8420/?token=")!!
        assertEquals("", address.token)
        assertEquals("192.168.1.20:8420", address.saved)
    }

    @Test
    fun scannedLinksAreAccepted() {
        val direct = "http://192.168.1.20:8420/open#token=$TOKEN&cert=$CERT"
        assertEquals(Address("192.168.1.20", 8420, TOKEN, CERT), parseScannedAddress(direct))
        assertEquals(Address("192.168.1.20", 8420, TOKEN, CERT), parseScannedAddress("  $direct\n"))
        assertEquals(Address("192.168.1.20", 8420), parseScannedAddress("HTTP://192.168.1.20:8420"))
        val link = "diascope://open?address=http%3A%2F%2F192.168.1.20%3A8420&token=$TOKEN&cert=$CERT"
        assertEquals(Address("192.168.1.20", 8420, TOKEN, CERT), parseScannedAddress(link))
        assertEquals(Address("192.168.1.20", 8420, TOKEN, CERT), parseScannedAddress(link.replace("diascope://", "DIASCOPE://")))
        assertEquals(Address("192.168.1.20", 8420), parseScannedAddress("diascope://open?address=192.168.1.20"))
        assertEquals(Address("photo-pc.tail1234.ts.net", 9000, TOKEN, CERT), parseScannedAddress(
            "diascope://open?address=http%3A%2F%2Fphoto-pc.tail1234.ts.net%3A9000&token=$TOKEN&cert=$CERT"
        ))
    }

    @Test
    fun plainWordsAndForeignLinksAreNotScannedAsAddresses() {
        val refused = listOf(
            "",
            " ",
            "coffee",
            "photo-pc",
            "192.168.1.20",
            "diascope://open",
            "diascope://open?address=",
            "diascope://open?address=evil.example",
            "diascope://open?address=https%3A%2F%2Fexample.com",
            "diascope://open?address=http%3A%2F%2F192.168.1.20%3A8420%zz",
            "https://example.com",
            "https://192.168.1.20:8420/open#token=$TOKEN&cert=$CERT",
            "ftp://192.168.1.20",
        )
        refused.forEach { text -> assertNull(text, parseScannedAddress(text)) }
    }

    @Test
    fun aScannedLinkWithBrokenKeysIsRefused() {
        val link = "http://192.168.1.20:8420/open#token=$TOKEN&cert=$CERT"
        for (broken in listOf(
            "http://192.168.1.20:8420/open#token=short&cert=$CERT",
            "http://192.168.1.20:8420/open#token=$TOKEN&cert=short",
            "http://192.168.1.20:8420/open#token=$TOKEN",
            "http://192.168.1.20:8420/open#cert=$CERT",
            "http://192.168.1.20:8420/open#token=abc%2Fdefghij&cert=$CERT",
        )) {
            assertNull(broken, parseScannedAddress(broken))
        }
        assertEquals(TOKEN, parseScannedAddress(link)?.token)
        assertNull(parseScannedAddress("diascope://open?address=http%3A%2F%2F192.168.1.20%3A8420&token=short&cert=$CERT"))
        assertNull(parseScannedAddress("diascope://open?address=http%3A%2F%2F192.168.1.20&token=$TOKEN"))
        assertNull(parseScannedAddress("diascope://open?address=http%3A%2F%2F192.168.1.20&cert=$CERT"))
    }
}
