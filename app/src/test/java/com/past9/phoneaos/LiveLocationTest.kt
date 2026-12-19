package com.past9.phoneaos

import com.past9.phoneaos.remote.DeviceTools
import com.past9.phoneaos.remote.LiveLocation
import org.junit.Assert.assertEquals
import org.junit.Test

class LiveLocationTest {
    @Test fun durationAndIntervalAreBounded() {
        assertEquals(5 to 15, LiveLocation.bounds(5, 15))
        assertEquals(1 to 1, LiveLocation.bounds(0, -1))
        assertEquals(60 to 120, LiveLocation.bounds(999, 999))
    }
    @Test fun liveToolsFollowLocationSharing() {
        assertEquals("location", DeviceTools.groupOf("location_live_start"))
        assertEquals("location", DeviceTools.groupOf("location_live_stop"))
    }
}
