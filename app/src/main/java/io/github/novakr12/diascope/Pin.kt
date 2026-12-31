package io.github.novakr12.diascope

import android.annotation.SuppressLint
import java.security.MessageDigest
import java.security.cert.Certificate
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

private const val HASH_BYTES = 16

// Pins HTTPS connections to the 16-byte (32-hex) SHA-256 cert prefix from the scanned QR code.
class Pin(private val cert: String) {
    private val sockets = SSLContext.getInstance("TLS").apply { init(null, arrayOf(Trust()), null) }.socketFactory
    private val names = HostnameVerifier { _, session -> isRight(session.peerCertificates.first()) }

    fun check(connection: HttpsURLConnection) {
        connection.sslSocketFactory = sockets
        connection.hostnameVerifier = names
    }

    // Set process-wide defaults so Android's MediaPlayer also trusts the pinned self-signed cert.
    fun checkVideos() {
        HttpsURLConnection.setDefaultSSLSocketFactory(sockets)
        HttpsURLConnection.setDefaultHostnameVerifier(names)
    }

    private fun isRight(certificate: Certificate): Boolean {
        val hash = MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
        return hash.take(HASH_BYTES).joinToString("") { "%02x".format(it) } == cert
    }

    @SuppressLint("CustomX509TrustManager")
    private inner class Trust : X509TrustManager {
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
            if (!isRight(chain.first())) throw CertificateException("Not the certificate of the scanned code")
        }

        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) =
            throw CertificateException("No computer connects to this app")

        override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
    }
}
