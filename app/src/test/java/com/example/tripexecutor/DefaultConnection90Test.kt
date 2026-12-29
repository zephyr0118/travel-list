package com.example.tripexecutor.ui

import org.junit.Assert.*
import org.junit.Test

class DefaultConnection90Test {
    @Test fun switchesAndLateLoss(){
        val network=DefaultConnection<String>()
        assertFalse(network.observed)
        network.available("mobile")
        network.available("Wi-Fi")
        assertFalse(network.lost("mobile"))
        assertEquals("Wi-Fi",network.active)
        assertTrue(network.lost("Wi-Fi"))
        assertTrue(network.observed)
        assertNull(network.active)
        network.available("mobile")
        assertFalse(network.lost("Wi-Fi"))
        assertEquals("mobile",network.active)
    }
    @Test fun lossBeforeInitialQuery(){
        val network=DefaultConnection<Int>()
        assertTrue(network.lost(1))
        assertTrue(network.observed)
        assertNull(network.active)
    }
}
