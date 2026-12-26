package com.smart.proxy

import org.junit.Assert.assertNull
import org.junit.Test

class TlsSniExtractorTest {
    @Test fun emptyBufferHasNoSni() {
        assertNull(TlsSniExtractor.parseTlsClientHelloSni(ByteArray(0)))
    }
    @Test fun garbageBufferHasNoSni() {
        assertNull(TlsSniExtractor.parseTlsClientHelloSni(byteArrayOf(1, 2, 3, 4, 5)))
    }
}
