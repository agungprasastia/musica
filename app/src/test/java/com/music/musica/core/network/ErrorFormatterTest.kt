package com.music.musica.core.network

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class ErrorFormatterTest {

    @Test
    fun unknownHostException_mapsToNoInternet() {
        val err = UnknownHostException("""Unable to resolve host "music.youtube.com": No address associated with hostname""")
        assertEquals(FriendlyErrorKind.NO_INTERNET, classifyFriendlyError(err))
    }

    @Test
    fun wrappedNetworkCause_mapsToNoInternet() {
        val wrapped = IllegalStateException("Source error", IOException("wrapper", ConnectException("Network is unreachable")))
        assertEquals(FriendlyErrorKind.NO_INTERNET, classifyFriendlyError(wrapped))
    }

    @Test
    fun socketTimeout_mapsToTimeout() {
        assertEquals(FriendlyErrorKind.TIMEOUT, classifyFriendlyError(SocketTimeoutException("timeout")))
    }

    @Test
    fun http401Or403_mapsToRejected() {
        assertEquals(FriendlyErrorKind.REJECTED, classifyFriendlyError(IllegalStateException("HTTP 401 Unauthorized")))
        assertEquals(FriendlyErrorKind.REJECTED, classifyFriendlyError(IllegalStateException("Request failed with 403")))
    }

    @Test
    fun arbitraryException_mapsToGeneric() {
        assertEquals(FriendlyErrorKind.GENERIC, classifyFriendlyError(RuntimeException("Unexpected JSON token at line 42")))
    }
}
