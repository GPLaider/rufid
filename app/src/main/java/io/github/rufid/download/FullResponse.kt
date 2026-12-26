package io.github.rufid.download

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLConnection

internal inline fun <T> withFullHttpResponse(
    url: String,
    connectTimeout: Int,
    readTimeout: Int,
    block: (URLConnection) -> T,
): T {
    val connection = URL(url).openConnection()
    connection.connectTimeout = connectTimeout
    connection.readTimeout = readTimeout
    try {
        if (connection is HttpURLConnection) {
            val status = connection.responseCode
            if (status == HttpURLConnection.HTTP_PARTIAL) {
                throw IOException("Server returned partial content (HTTP 206).")
            }
            if (status != HttpURLConnection.HTTP_OK) {
                throw IOException("Server returned unexpected HTTP status $status.")
            }
            if (connection.getHeaderField("Content-Range") != null) {
                throw IOException("Server returned an unsolicited Content-Range header.")
            }
        }
        return block(connection)
    } finally {
        if (connection is HttpURLConnection) {
            connection.disconnect()
        }
    }
}
