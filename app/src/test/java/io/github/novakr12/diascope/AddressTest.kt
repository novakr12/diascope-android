package io.github.novakr12.diascope

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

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
}
