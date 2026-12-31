package io.github.novakr12.diascope

import java.net.Inet4Address
import java.net.InetAddress
import java.net.URLDecoder
import java.net.UnknownHostException

const val DEFAULT_PORT = 8420

private const val LONGEST_NAME = 253
private const val HTTP_SCHEME = "http://"
private const val SCAN_SCHEME = "diascope://"
private val PRIVATE_SUFFIXES =
    arrayOf(".ts.net", ".local", ".lan", ".home", ".internal", ".localdomain", ".home.arpa")
private val NAME = Regex("[a-z0-9_-]+(\\.[a-z0-9_-]+)*")
private val NUMBER = Regex("[0-9]+|0x[0-9a-f]*")
private val IPV4 = Regex("(0|[1-9][0-9]{0,2})(\\.(0|[1-9][0-9]{0,2})){3}")
private val IPV6 = Regex("[0-9a-f:.]*:[0-9a-f:.]*:[0-9a-f:.]*")
private val TOKEN = Regex("[A-Za-z0-9_-]{8,128}")
private val CERT = Regex("[0-9a-f]{32}")

data class Address(val host: String, val port: Int, val token: String = "", val cert: String = "") {
    val url get() = if (cert.isEmpty()) "http://$this" else "https://$this"

    val saved
        get() = if (token.isEmpty()) toString() else "http://$this/open#token=$token&cert=$cert"

    fun withKey(token: String, cert: String): Address? = when {
        token.isEmpty() && cert.isEmpty() -> this
        TOKEN.matches(token) && CERT.matches(cert) -> copy(token = token, cert = cert)
        else -> null
    }

    override fun toString() = if (':' in host) "[$host]:$port" else "$host:$port"
}

fun parseAddress(text: String): Address? {
    val trimmed = text.trim()
    val address = trimmed.lowercase()
    if ("://" in address && !address.startsWith("http://")) return null
    val authority = address.removePrefix("http://").takeWhile { it !in "/?#" }
    val host: String
    val port: String
    when {
        authority.startsWith("[") -> {
            host = authority.substringBefore(']').drop(1)
            port = authority.substringAfter(']', "?")
            if (':' !in host || port.isNotEmpty() && !port.startsWith(":")) return null
        }
        authority.count { it == ':' } > 1 -> {
            host = authority
            port = ""
        }
        else -> {
            host = authority.substringBefore(':').removeSuffix(".")
            port = authority.drop(authority.substringBefore(':').length)
        }
    }
    val number = if (port.isEmpty()) DEFAULT_PORT else port.drop(1).toIntOrNull() ?: return null
    if (number !in 1..65_535 || '+' in port || !isPrivateHost(host)) return null
    return Address(host, number).withKey(valueOf(trimmed, "token"), valueOf(trimmed, "cert"))
}

fun parseScannedAddress(text: String): Address? {
    val trimmed = text.trim()
    return when {
        trimmed.startsWith(SCAN_SCHEME, ignoreCase = true) -> scannedLink(trimmed.drop(SCAN_SCHEME.length))
        trimmed.startsWith(HTTP_SCHEME, ignoreCase = true) -> parseAddress(trimmed)
        else -> null
    }
}

private fun scannedLink(parameters: String): Address? {
    val address = scannedValue(parameters, "address")
    if (address.isEmpty()) return null
    return parseAddress(address)?.withKey(scannedValue(parameters, "token"), scannedValue(parameters, "cert"))
}

private fun scannedValue(parameters: String, name: String): String {
    val value = parameters.split('?', '#', '&').drop(1)
        .firstOrNull { it.substringBefore('=').lowercase() == name }
        ?.substringAfter('=', "")
        ?: return ""
    return try {
        URLDecoder.decode(value, "UTF-8").trim()
    } catch (_: IllegalArgumentException) {
        ""
    }
}

private fun valueOf(link: String, name: String): String =
    link.split('?', '#', '&').drop(1)
        .firstOrNull { it.substringBefore('=').lowercase() == name }
        ?.substringAfter('=', "")
        ?.trim()
        .orEmpty()

// Only allow private LAN, link-local, and Tailscale hosts so a scanned link can't leak the token to a public server.
private fun isPrivateHost(host: String): Boolean = when {
    ':' in host -> IPV6.matches(host) && isPrivateIpv6(host)
    IPV4.matches(host) -> isPrivateIpv4(host.split('.').map(String::toInt))
    host.length > LONGEST_NAME || !NAME.matches(host) -> false
    NUMBER.matches(host.substringAfterLast('.')) -> false
    else -> '.' !in host || PRIVATE_SUFFIXES.any(host::endsWith)
}

private fun isPrivateIpv4(parts: List<Int>): Boolean {
    val (first, second) = parts
    if (parts.any { it > 255 }) return false
    return first == 10 ||
        first == 172 && second in 16..31 ||
        first == 192 && second == 168 ||
        first == 169 && second == 254 ||
        first == 100 && second in 64..127
}

private fun isPrivateIpv6(host: String): Boolean {
    val address = try {
        InetAddress.getByName(host)
    } catch (_: UnknownHostException) {
        return false
    }
    return when {
        address is Inet4Address -> isPrivateIpv4(address.address.map { it.toInt() and 0xff })
        address.isLinkLocalAddress -> true
        else -> address.address[0].toInt() and 0xfe == 0xfc
    }
}
