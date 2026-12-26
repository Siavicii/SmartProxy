package com.smart.proxy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DomainRulesTest {
    @Test fun cleanHostStripsPortAndCase() {
        assertEquals("example.com", DomainRules.cleanHostOnly("Example.COM:8080"))
    }
    @Test fun domainRuleMatchesSubdomainsOnly() {
        assertTrue(DomainRules.matchesDomainRule("www.example.com", ".example.com"))
        assertFalse(DomainRules.matchesDomainRule("badexample.com", ".example.com"))
    }
    @Test fun privateIpsDetected() {
        assertTrue(DomainRules.isPrivateIp("192.168.1.1"))
        assertTrue(DomainRules.isPrivateIp("10.0.0.5"))
        assertFalse(DomainRules.isPrivateIp("8.8.8.8"))
    }
    @Test fun normalizeHostOrIp() {
        assertEquals(".example.com", DomainRules.normalizeHostOrIp("https://www.Example.com/path"))
        assertEquals("192.168.1.1", DomainRules.normalizeHostOrIp("192.168.1.1:8080"))
        assertNull(DomainRules.normalizeHostOrIp("  "))
    }
    @Test fun dgaDetection() {
        assertFalse(DomainRules.isLikelyDgaDomain("www.google.com"))
    }
}
