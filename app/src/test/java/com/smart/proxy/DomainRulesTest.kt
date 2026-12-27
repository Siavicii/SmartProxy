package com.smart.proxy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DomainRulesTest {

    // ---------- cleanHostOnly ----------

    @Test fun cleanHostStripsPortAndCase() {
        assertEquals("example.com", DomainRules.cleanHostOnly("Example.COM:8080"))
    }

    @Test fun cleanHostTrimsWhitespace() {
        assertEquals("example.com", DomainRules.cleanHostOnly("  example.com  "))
        assertEquals("", DomainRules.cleanHostOnly("   "))
    }

    @Test fun cleanHostStripsIpv6Brackets() {
        assertEquals("::1", DomainRules.cleanHostOnly("[::1]"))
        assertEquals("fe80::1", DomainRules.cleanHostOnly("[FE80::1]"))
    }

    @Test fun cleanHostKeepsBareIpv6Intact() {
        // Several colons = IPv6 literal, not host:port, so nothing is stripped.
        assertEquals("2001:db8::1", DomainRules.cleanHostOnly("2001:DB8::1"))
    }

    @Test fun cleanHostStripsOfficeAutomationPort() {
        assertEquals("woa-app3.areeo.ac.ir", DomainRules.cleanHostOnly("woa-app3.areeo.ac.ir:9022"))
    }

    // ---------- matchesDomainRule: .ir / Iranian routing ----------

    @Test fun irRuleMatchesIranianHosts() {
        assertTrue(DomainRules.matchesDomainRule("areeo.ac.ir", ".ir"))
        assertTrue(DomainRules.matchesDomainRule("woa-app3.areeo.ac.ir", ".ir"))
        assertTrue(DomainRules.matchesDomainRule("www.digikala.com", ".digikala.com"))
        assertTrue(DomainRules.matchesDomainRule("my.gov.ir", ".gov.ir"))
        assertTrue(DomainRules.matchesDomainRule("shaparak.ir", ".ir"))
    }

    @Test fun irRuleDoesNotMatchLookalikes() {
        assertFalse(DomainRules.matchesDomainRule("example.ir.evil.com", ".ir"))
        assertFalse(DomainRules.matchesDomainRule("fakeir.com", ".ir"))
        assertFalse(DomainRules.matchesDomainRule("example.iri", ".ir"))
        assertFalse(DomainRules.matchesDomainRule("ir.example.com", ".ir"))
    }

    @Test fun acIrRuleMatchesOnlyAcademicSubdomains() {
        assertTrue(DomainRules.matchesDomainRule("woa-app3.areeo.ac.ir", ".ac.ir"))
        assertTrue(DomainRules.matchesDomainRule("areeo.ac.ir", ".ac.ir"))
        assertFalse(DomainRules.matchesDomainRule("areeo.gov.ir", ".ac.ir"))
        assertFalse(DomainRules.matchesDomainRule("fakeac.ir", ".ac.ir"))
    }

    // ---------- matchesDomainRule: general ----------

    @Test fun domainRuleMatchesSubdomainsOnly() {
        assertTrue(DomainRules.matchesDomainRule("www.example.com", ".example.com"))
        assertFalse(DomainRules.matchesDomainRule("badexample.com", ".example.com"))
    }

    @Test fun dottedRuleAlsoMatchesBareDomain() {
        assertTrue(DomainRules.matchesDomainRule("example.com", ".example.com"))
        assertTrue(DomainRules.matchesDomainRule("ir", ".ir"))
    }

    @Test fun bareRuleMatchesExactAndSubdomains() {
        assertTrue(DomainRules.matchesDomainRule("example.com", "example.com"))
        assertTrue(DomainRules.matchesDomainRule("deep.sub.example.com", "example.com"))
        assertFalse(DomainRules.matchesDomainRule("badexample.com", "example.com"))
        assertFalse(DomainRules.matchesDomainRule("example.com.evil.com", "example.com"))
    }

    @Test fun ruleIsCaseAndSpaceInsensitive() {
        assertTrue(DomainRules.matchesDomainRule("www.example.com", "  .Example.COM "))
    }

    @Test fun emptyRuleNeverMatches() {
        assertFalse(DomainRules.matchesDomainRule("example.com", ""))
        assertFalse(DomainRules.matchesDomainRule("example.com", "   "))
    }

    @Test fun ipRuleMatchesExactlyOnly() {
        assertTrue(DomainRules.matchesDomainRule("192.168.1.1", "192.168.1.1"))
        assertFalse(DomainRules.matchesDomainRule("192.168.1.10", "192.168.1.1"))
        assertFalse(DomainRules.matchesDomainRule("x.192.168.1.1", "192.168.1.1"))
    }

    @Test fun ipv6RuleMatchesExactlyOnly() {
        assertTrue(DomainRules.matchesDomainRule("::1", "::1"))
        assertFalse(DomainRules.matchesDomainRule("::2", "::1"))
    }

    // ---------- isOfficeAutomationHost ----------

    @Test fun officeAutomationSubdomainsDetected() {
        assertTrue(DomainRules.isOfficeAutomationHost("automation.company.com"))
        assertTrue(DomainRules.isOfficeAutomationHost("edari.company.com"))
        assertTrue(DomainRules.isOfficeAutomationHost("oa.didgah.com"))
        assertTrue(DomainRules.isOfficeAutomationHost("didgah.company.net"))
    }

    @Test fun officeAutomationBrandsDetected() {
        val brands = listOf(
            "chargoon", "hamkaran", "faragostar", "gamaelectronic", "behsad",
            "rayvarz", "bpms", "mizito", "payvast", "tadbir", "rahkaran", "sepand"
        )
        for (brand in brands) {
            assertTrue(brand, DomainRules.isOfficeAutomationHost("$brand.example.com"))
            assertTrue(brand, DomainRules.isOfficeAutomationHost("www.$brand.com"))
        }
    }

    @Test fun officeAutomationDetectionIgnoresCaseAndPort() {
        assertTrue(DomainRules.isOfficeAutomationHost("AUTOMATION.Company.COM:9022"))
        assertTrue(DomainRules.isOfficeAutomationHost("Didgah.Example.com:443"))
    }

    @Test fun ordinaryHostsAreNotOfficeAutomation() {
        assertFalse(DomainRules.isOfficeAutomationHost("www.google.com"))
        assertFalse(DomainRules.isOfficeAutomationHost("www.youtube.com"))
        assertFalse(DomainRules.isOfficeAutomationHost("github.com"))
        // "office"/"erp" alone are deliberately not keywords (Microsoft 365 etc.).
        assertFalse(DomainRules.isOfficeAutomationHost("office365.com"))
        assertFalse(DomainRules.isOfficeAutomationHost("erp.example.com"))
    }

    @Test fun areeoOfficeHostGoesDirectViaIrRuleNotKeyword() {
        // Regression: woa-app3.areeo.ac.ir has no automation keyword, so the
        // keyword check misses it; it must still route direct via the .ir rule.
        val host = DomainRules.cleanHostOnly("woa-app3.areeo.ac.ir:9022")
        assertFalse(DomainRules.isOfficeAutomationHost(host))
        assertTrue(DomainRules.matchesDomainRule(host, ".ir"))
        assertTrue(DomainRules.matchesDomainRule(host, ".ac.ir"))
    }

    // ---------- isPrivateIp ----------

    @Test fun privateIpsDetected() {
        assertTrue(DomainRules.isPrivateIp("192.168.1.1"))
        assertTrue(DomainRules.isPrivateIp("10.0.0.5"))
        assertFalse(DomainRules.isPrivateIp("8.8.8.8"))
    }

    @Test fun privateIpRangesAndBoundaries() {
        assertTrue(DomainRules.isPrivateIp("127.0.0.1"))
        assertTrue(DomainRules.isPrivateIp("172.16.0.1"))
        assertTrue(DomainRules.isPrivateIp("172.31.255.255"))
        assertFalse(DomainRules.isPrivateIp("172.15.0.1"))
        assertFalse(DomainRules.isPrivateIp("172.32.0.1"))
        assertFalse(DomainRules.isPrivateIp("192.169.1.1"))
        assertFalse(DomainRules.isPrivateIp("169.254.1.1"))
    }

    @Test fun privateIpv6Detected() {
        assertTrue(DomainRules.isPrivateIp("::1"))
        assertTrue(DomainRules.isPrivateIp("fe80::1"))
        assertTrue(DomainRules.isPrivateIp("fd00::1"))
        assertFalse(DomainRules.isPrivateIp("2001:db8::1"))
    }

    @Test fun invalidIpsAreNotPrivate() {
        assertFalse(DomainRules.isPrivateIp("999.168.1.1"))
        assertFalse(DomainRules.isPrivateIp("192.168.1"))
        assertFalse(DomainRules.isPrivateIp("example.com"))
        assertFalse(DomainRules.isPrivateIp(""))
    }

    // ---------- normalizeHostOrIp ----------

    @Test fun normalizeHostOrIp() {
        assertEquals(".example.com", DomainRules.normalizeHostOrIp("https://www.Example.com/path"))
        assertEquals("192.168.1.1", DomainRules.normalizeHostOrIp("192.168.1.1:8080"))
        assertNull(DomainRules.normalizeHostOrIp("  "))
    }

    @Test fun normalizeStripsSchemeWwwPathQueryAndPort() {
        assertEquals(".example.com", DomainRules.normalizeHostOrIp("http://example.com:8080/a?b=1"))
        assertEquals(".areeo.ac.ir", DomainRules.normalizeHostOrIp("https://www.areeo.ac.ir/oa/login.jsp"))
    }

    @Test fun normalizeKeepsLeadingDotAndIps() {
        assertEquals(".example.com", DomainRules.normalizeHostOrIp(".example.com"))
        assertEquals("8.8.8.8", DomainRules.normalizeHostOrIp("8.8.8.8"))
        assertEquals("::1", DomainRules.normalizeHostOrIp("[::1]:8080"))
    }

    @Test fun normalizeRejectsEmptyInput() {
        assertNull(DomainRules.normalizeHostOrIp(""))
        assertNull(DomainRules.normalizeHostOrIp("https://"))
        assertNull(DomainRules.normalizeHostOrIp("www."))
    }

    // ---------- DGA / entropy ----------

    @Test fun dgaDetection() {
        assertFalse(DomainRules.isLikelyDgaDomain("www.google.com"))
    }

    @Test fun dgaDetectsRandomLookingDomain() {
        assertTrue(DomainRules.isLikelyDgaDomain("xqzvkjwpfmgbtdhsnr.com"))
    }

    @Test fun dgaIgnoresShortHyphenatedAndKnownCdnDomains() {
        assertFalse(DomainRules.isLikelyDgaDomain("example.com"))
        assertFalse(DomainRules.isLikelyDgaDomain("my-long-company-name.com"))
        assertFalse(DomainRules.isLikelyDgaDomain("d1234567890.cloudfront.net"))
        assertFalse(DomainRules.isLikelyDgaDomain("localhost"))
    }

    @Test fun shannonEntropyValues() {
        assertEquals(0.0, DomainRules.shannonEntropy(""), 0.0001)
        assertEquals(0.0, DomainRules.shannonEntropy("aaaa"), 0.0001)
        assertEquals(1.0, DomainRules.shannonEntropy("ab"), 0.0001)
        assertEquals(2.0, DomainRules.shannonEntropy("abcd"), 0.0001)
    }
}
