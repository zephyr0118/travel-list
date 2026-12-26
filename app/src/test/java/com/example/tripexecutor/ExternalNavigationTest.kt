package com.example.tripexecutor

import com.example.tripexecutor.platform.NavigationApp
import com.example.tripexecutor.platform.selectPreferredNavigationApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExternalNavigationTest {
    @Test fun `AC13 remembered external map is selected and missing app falls back to chooser`() {
        val apps = listOf(NavigationApp("amap", "高德地图", "com.autonavi.minimap"), NavigationApp("system", "系统地图", null))
        assertEquals("amap", selectPreferredNavigationApp(apps, "amap")?.id)
        assertNull(selectPreferredNavigationApp(apps.filterNot { it.id == "amap" }, "amap"))
        assertNull(selectPreferredNavigationApp(apps, null))
    }
}
