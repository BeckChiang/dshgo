package com.dshgo.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AutoConnectTest {
    private fun c(id: String, url: String, level: ConnectionProbe.Level, ms: Long = 20, device: String = "pc1") =
        AutoConnect.Candidate(id, device, url, level, ms)

    @Test fun noUsableCandidateReturnsNull() {
        val list = listOf(
            c("a", "http://192.168.1.5:3081", ConnectionProbe.Level.Offline),
            c("b", "http://100.75.57.100:3081", ConnectionProbe.Level.NoUpstream),
            c("c", "http://100.75.57.101:3081", ConnectionProbe.Level.NoProxy),
        )
        assertNull(AutoConnect.choose(list, "pc1", "http://192.168.1.5:3081", true))
    }

    @Test fun wifiPrefersLanOverTailscaleEvenIfTailscaleIsCurrent() {
        val lan = c("lan", "http://192.168.1.5:3081", ConnectionProbe.Level.Online, 30)
        val tail = c("tail", "http://100.75.57.100:3081", ConnectionProbe.Level.Online, 5)
        val pick = AutoConnect.choose(listOf(tail, lan), "pc1", tail.url, onLan = true)
        assertEquals(lan, pick)
    }

    @Test fun cellularPrefersTailscaleOverLan() {
        val lan = c("lan", "http://192.168.1.5:3081", ConnectionProbe.Level.Online, 5)
        val tail = c("tail", "http://100.75.57.100:3081", ConnectionProbe.Level.Online, 30)
        val pick = AutoConnect.choose(listOf(lan, tail), "pc1", lan.url, onLan = false)
        assertEquals(tail, pick)
    }

    @Test fun keepsCurrentOnlineAddressWhenChannelMatches() {
        val lanFast = c("lan", "http://192.168.1.5:3081", ConnectionProbe.Level.Online, 80)
        val lanSlow = c("lan2", "http://192.168.1.9:3081", ConnectionProbe.Level.Online, 5)
        val pick = AutoConnect.choose(listOf(lanFast, lanSlow), "pc1", lanFast.url, onLan = true)
        assertEquals(lanFast, pick)
    }

    @Test fun onlineBeatsLockedOnSameChannel() {
        val locked = c("a", "http://192.168.1.5:3081", ConnectionProbe.Level.Locked, 5)
        val online = c("b", "http://192.168.1.6:3081", ConnectionProbe.Level.Online, 40)
        val pick = AutoConnect.choose(listOf(locked, online), "pc1", "http://192.168.1.7:3081", onLan = true)
        assertEquals(online, pick)
    }

    @Test fun lockedIsUsableWhenNothingIsOnline() {
        val locked = c("a", "http://192.168.1.5:3081", ConnectionProbe.Level.Locked, 5)
        val pick = AutoConnect.choose(listOf(locked), "pc1", "http://192.168.1.7:3081", onLan = true)
        assertEquals(locked, pick)
    }

    @Test fun prefersActiveDeviceOverAnotherReachableComputer() {
        val mine = c("lan", "http://192.168.1.5:3081", ConnectionProbe.Level.Online, 90, "pc1")
        val other = c("other", "http://192.168.1.8:3081", ConnectionProbe.Level.Online, 5, "pc2")
        val pick = AutoConnect.choose(listOf(other, mine), "pc1", "", onLan = true)
        assertEquals(mine, pick)
    }

    @Test fun fallsBackToOtherComputerWhenActiveDeviceHasNoUsableAddress() {
        val mine = c("lan", "http://192.168.1.5:3081", ConnectionProbe.Level.Offline, 5, "pc1")
        val other = c("tail", "http://100.75.57.101:3081", ConnectionProbe.Level.Online, 20, "pc2")
        val pick = AutoConnect.choose(listOf(mine, other), "pc1", mine.url, onLan = true)
        assertEquals(other, pick)
    }
}
