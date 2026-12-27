package com.smart.proxy

import org.junit.Assert.assertTrue
import org.junit.Test

class PacScriptTest {
    @Test fun pacContainsProxyAndRules() {
        val pac = PacScript.buildPacScript(listOf(".ir"), listOf("youtube.com"), listOf("ads.example.com"), "192.168.1.2", 8080)
        assertTrue(pac.contains("PROXY 192.168.1.2:8080"))
        assertTrue(pac.contains("youtube.com"))
        assertTrue(pac.contains("ads.example.com"))
    }
    @Test fun pacEmptyRulesStillValid() {
        val pac = PacScript.buildPacScript(emptyList(), emptyList(), emptyList(), "10.0.0.1", 1080)
        assertTrue(pac.contains("FindProxyForURL"))
    }
}
