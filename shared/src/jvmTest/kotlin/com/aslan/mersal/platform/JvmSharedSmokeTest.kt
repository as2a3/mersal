package com.aslan.mersal.platform

import org.bouncycastle.jce.provider.BouncyCastleProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class JvmSharedSmokeTest {

    @Test
    fun bouncyCastleIsAvailable() {
        assertEquals("BC", BouncyCastleProvider().name)
    }

    @Test
    fun jvmSharedIsReachable() {
        assertNotNull(JvmShared)
    }
}
