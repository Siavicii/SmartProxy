package com.smart.proxy

import org.junit.Assert.assertFalse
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
        assertTrue(pac.contains("PROXY 10.0.0.1:1080; DIRECT"))
    }

    @Test fun pacIrAndOfficeDomainsGoDirect() {
        val pac = PacScript.buildPacScript(
            listOf(".ir", ".ac.ir", "automation.company.com", "didgah.com"),
            emptyList(), emptyList(), "192.168.1.2", 8080
        )
        assertTrue(pac.contains("""dnsDomainIs(host, ".ir") || host == "ir""""))
        assertTrue(pac.contains("""dnsDomainIs(host, ".ac.ir") || host == "ac.ir""""))
        assertTrue(pac.contains("""dnsDomainIs(host, ".automation.company.com")"""))
        assertTrue(pac.contains("return \"DIRECT\";"))
    }

    @Test fun pacLocalAndPrivateHostsAlwaysDirect() {
        val pac = PacScript.buildPacScript(emptyList(), emptyList(), emptyList(), "192.168.1.2", 8080)
        assertTrue(pac.contains("isPlainHostName(host)"))
        assertTrue(pac.contains("host == \"localhost\""))
        assertTrue(pac.contains("shExpMatch(host, \"192.168.*\")"))
        assertTrue(pac.contains("isInNet(host, \"172.16.0.0\", \"255.240.0.0\")"))
    }

    @Test fun pacBlockedBeatsProxyBeatsDirect() {
        val pac = PacScript.buildPacScript(
            listOf(".ir"), listOf("youtube.com"), listOf("ads.example.com"), "192.168.1.2", 8080
        )
        val blockedAt = pac.indexOf("PROXY 127.0.0.1:9")
        val proxyAt = pac.indexOf("youtube.com")
        val directAt = pac.indexOf("\".ir\"")
        assertTrue(blockedAt in 0 until proxyAt)
        assertTrue(proxyAt < directAt)
    }

    @Test fun pacIpRuleMatchesHostExactly() {
        val pac = PacScript.buildPacScript(listOf("192.168.1.50"), emptyList(), emptyList(), "192.168.1.2", 8080)
        assertTrue(pac.contains("host == \"192.168.1.50\""))
        assertFalse(pac.contains("dnsDomainIs(host, \".192.168.1.50\")"))
    }

    @Test fun pacBlankRulesAreIgnored() {
        val pac = PacScript.buildPacScript(listOf("", "  "), listOf(""), listOf(" "), "192.168.1.2", 8080)
        assertFalse(pac.contains("PROXY 127.0.0.1:9"))
        assertTrue(pac.contains("FindProxyForURL"))
    }

    @Test fun pacStripsQuotesFromRules() {
        // A quote in a user rule must not break out of the generated JS string.
        val pac = PacScript.buildPacScript(listOf("evil\".com"), emptyList(), emptyList(), "192.168.1.2", 8080)
        assertFalse(pac.contains("evil\""))
        assertTrue(pac.contains("evil.com"))
    }

    @Test fun pacAcceptsSetsAsCollections() {
        val pac = PacScript.buildPacScript(setOf(".ir"), setOf("youtube.com"), emptySet(), "192.168.1.2", 8080)
        assertTrue(pac.contains("\".ir\""))
        assertTrue(pac.contains("youtube.com"))
    }
}
