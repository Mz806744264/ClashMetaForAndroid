package com.github.kr328.clash

import com.github.kr328.clash.util.*
import org.junit.Assert.*
import org.junit.Test

class V1ToolsTest {
    @Test fun validateDomain() {
        assertNull(validateRuleInput("example.com"))
        assertNull(validateRuleInput("*.example.com"))
        assertNull(validateRuleInput("192.168.1.1"))
        assertNull(validateRuleInput("10.0.0.0/8"))
        assertNotNull(validateRuleInput(""))
        assertNotNull(validateRuleInput("http://example.com"))
        assertNotNull(validateRuleInput("nodot"))
        assertNotNull(validateRuleInput("bad..com"))
        assertNotNull(validateRuleInput("exa mple.com"))
        assertNotNull(validateRuleInput("999.1.1.1/99"))
    }

    @Test fun buildRules() {
        assertEquals("DOMAIN-SUFFIX,example.com,GLOBAL", buildRule("example.com", RuleAction.Proxy))
        assertEquals("DOMAIN-SUFFIX,example.com,DIRECT", buildRule("*.example.com", RuleAction.Direct))
        assertEquals("IP-CIDR,1.2.3.4/32,REJECT,no-resolve", buildRule("1.2.3.4", RuleAction.Reject))
        assertEquals("IP-CIDR,10.0.0.0/8,DIRECT,no-resolve", buildRule("10.0.0.0/8", RuleAction.Direct))
    }

    @Test fun injectAndStrip() {
        val yaml = "port: 7890\nrules:\n  - MATCH,DIRECT\n"
        val out = injectCustomRules(yaml, listOf("DOMAIN-SUFFIX,example.com,GLOBAL"))
        assertTrue(out.indexOf("example.com") < out.indexOf("MATCH"))
        // 重复注入不叠加
        val out2 = injectCustomRules(out, listOf("DOMAIN-SUFFIX,a.com,DIRECT"))
        assertEquals(1, out2.split("xiaoji-custom-rules-begin").size - 1)
        assertFalse(out2.contains("example.com"))
        assertEquals(yaml.trim(), stripCustomRules(out).trim())
        // 无 rules 段新建
        val out3 = injectCustomRules("port: 7890\n", listOf("DOMAIN-SUFFIX,a.com,DIRECT"))
        assertTrue(out3.contains("rules:"))
    }

    @Test fun dedupe() {
        assertEquals(2, duplicateNodeCount(listOf(
            "香港01" to "ss", "香港01" to "ss", "日本01" to "vmess", "香港01" to "ss")))
        assertEquals(0, duplicateNodeCount(listOf("a" to "ss", "a" to "vmess")))
    }

    @Test fun trafficAccumulate() {
        var book = TrafficBook()
        book = accumulateTraffic(book, 1000, "2026-12-25", "2026-12")
        assertEquals(1000, book.dayBytes)
        book = accumulateTraffic(book, 1500, "2026-12-25", "2026-12")
        assertEquals(1500, book.dayBytes)
        // 内核重启归零
        book = accumulateTraffic(book, 200, "2026-12-25", "2026-12")
        assertEquals(1700, book.dayBytes)
        // 跨天清零、跨月不清
        book = accumulateTraffic(book, 300, "2026-12-26", "2026-12")
        assertEquals(100, book.dayBytes)
        assertEquals(1800, book.monthBytes)
    }

    @Test fun formatAndBar() {
        assertEquals("0 B", formatBytesHuman(0))
        assertEquals("1.0 KB", formatBytesHuman(1024))
        assertEquals(16, trafficBar(50, 100).length)
        assertEquals(16, trafficBar(0, 0).length)
    }
}
