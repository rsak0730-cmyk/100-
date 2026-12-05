package com.aegisvault.app.core.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

/**
 * A connection failure used to read "Network unavailable" whatever the cause, so
 * a typo in the address, a sleeping server and a wrong clock all looked the same.
 * Each cause now has its own sentence; these pin them.
 */
class NetworkErrorMessagesTest {

    @Test
    fun `unknown host points at the address`() {
        assertTrue(describeNetworkError(UnknownHostException("x")).contains("Can't find the server"))
    }

    @Test
    fun `timeout says the server may be waking up`() {
        assertTrue(describeNetworkError(SocketTimeoutException("x")).contains("waking up"))
    }

    @Test
    fun `refused connection is its own message`() {
        assertTrue(describeNetworkError(ConnectException("x")).contains("Couldn't reach"))
    }

    @Test
    fun `tls failure mentions the clock`() {
        assertTrue(describeNetworkError(SSLHandshakeException("x")).contains("date and time"))
    }

    @Test
    fun `a bad header value does not blame the address alone`() {
        assertTrue(describeNetworkError(IllegalArgumentException("x")).contains("secret"))
    }

    @Test
    fun `platform error pages become plain language`() {
        assertTrue(httpFailureMessage(503, "HTTP 503").contains("starting up"))
        assertTrue(httpFailureMessage(401, "HTTP 401").contains("secret"))
        assertTrue(httpFailureMessage(413, "HTTP 413").contains("larger"))
    }

    @Test
    fun `unknown statuses keep their fallback`() {
        assertEquals("HTTP 418 teapot", httpFailureMessage(418, "HTTP 418 teapot"))
    }
}
