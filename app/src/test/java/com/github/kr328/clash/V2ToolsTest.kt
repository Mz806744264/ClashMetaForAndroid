package com.github.kr328.clash

import com.github.kr328.clash.util.*
import org.junit.Assert.*
import org.junit.Test

class V2ToolsTest {
    private val baseYaml = """
        mixed-port: 7890
        proxies:
          - name: 香港01
            type: ss
            server: hk.example.com
            port: 8388
            password: secret1
          - {name: 日本01, type: vmess, server: jp.example.com, port: 443, uuid: 11111111-2222-3333-4444-555555555555}
        proxy-groups:
          - name: 节点选择
            type: select
            proxies: [香港01, 日本01]
        rules:
          - MATCH,节点选择
    """.trimIndent()

    @Test fun chainInjectAndStrip() {
        val chain = ChainConfig(server = "1.2.3.4", port = 1080,
            username = "u", password = "p", frontGroup = "节点选择")
        val injected = injectChain(baseYaml, chain)
        assertTrue(injected.contains("dialer-proxy: \"节点选择\""))
        assertTrue(injected.contains("type: socks5"))
        assertTrue(injected.contains("链式出口"))
        // 重复注入不叠加
        val twice = injectChain(injected, chain)
        assertEquals(1, twice.split("链式·落地").size - 2) // 节点名+组引用共2处
        // 移除干净
        val stripped = injectChain(injected, null)
        assertFalse(stripped.contains("链式"))
        assertTrue(stripped.contains("香港01"))
    }

    @Test fun chainValidate() {
        assertNotNull(validateChain(ChainConfig(server = "", port = 1080)))
        assertNotNull(validateChain(ChainConfig(server = "socks5://1.2.3.4", port = 1080)))
        assertNotNull(validateChain(ChainConfig(server = "1.2.3.4", port = 0)))
        assertNull(validateChain(ChainConfig(server = "1.2.3.4", port = 1080)))
    }

    @Test fun adBlockToggle() {
        val on = injectAdBlock(baseYaml, true)
        assertTrue(on.contains("DOMAIN-SUFFIX,doubleclick.net,REJECT"))
        val off = injectAdBlock(on, false)
        assertFalse(off.contains("doubleclick"))
        assertTrue(off.contains("MATCH,节点选择"))
    }

    @Test fun allowLan() {
        val on = injectAllowLan(baseYaml, true)
        assertTrue(on.contains("allow-lan: true"))
        val off = injectAllowLan(on, false)
        assertTrue(off.contains("allow-lan: false"))
        assertEquals(7890, lanPortOf(baseYaml))
    }

    @Test fun cleanlinessScoringAndCache() {
        assertEquals("住宅", cleanlinessOf(false, false, false, "2026-12-25").kind)
        assertTrue(cleanlinessOf(false, false, false, "2026-12-25").score >= 80)
        assertEquals("机房", cleanlinessOf(true, true, false, "2026-12-25").kind)
        assertTrue(cleanlinessOf(true, true, false, "2026-12-25").score < 55)
        assertEquals("移动", cleanlinessOf(false, false, true, "2026-12-25").kind)
        val cache = mapOf("香港01" to cleanlinessOf(false, false, false, "2026-12-25", "Hong Kong"))
        val round = parseCleanCache(serializeCleanCache(cache))
        assertEquals(cache["香港01"], round["香港01"])
        assertTrue(round["香港01"]!!.label().contains("12-25检测"))
        assertTrue(parseCleanCache("").isEmpty())
    }

    @Test fun nodeServersParse() {
        val servers = parseNodeServers(baseYaml)
        assertEquals("hk.example.com", servers["香港01"])
        assertEquals("jp.example.com", servers["日本01"])
    }

    @Test fun smartScoreOrder() {
        assertEquals(-1.0, smartScore(0, 10, 10), 0.001)
        // 快而稳 > 快而不稳 > 慢而稳
        assertTrue(smartScore(100, 10, 10) > smartScore(100, 2, 10))
        assertTrue(smartScore(100, 2, 10) > smartScore(1500, 10, 10))
        val h = parseHistory(serializeHistory(mapOf("香港01" to (8 to 10))))
        assertEquals(8 to 10, h["香港01"])
    }

    @Test fun redact() {
        val log = "GET https://example.com/sub?token=abc123 failed\n" +
            "server: hk.example.com password: secret1\n" +
            "uuid: 11111111-2222-3333-4444-555555555555 ip 1.2.3.4"
        val out = redactLog(log)
        assertFalse(out.contains("abc123"))
        assertFalse(out.contains("secret1"))
        assertFalse(out.contains("hk.example.com"))
        assertFalse(out.contains("11111111"))
        assertFalse(out.contains("1.2.3.4"))
        assertTrue(out.contains("已打码"))
    }

    @Test fun subscriptionInfo() {
        val info = parseSubscriptionUserinfo(
            "upload=1073741824; download=1073741824; total=10737418240; expire=1893456000"
        )
        assertNotNull(info)
        val text = formatSubInfo(info, 1893456000 - 86400 * 10)
        assertTrue(text.contains("剩余流量"))
        assertTrue(text.contains("还剩 10 天"))
        assertTrue(formatSubInfo(null, 0).contains("机场未提供"))
        assertNull(parseSubscriptionUserinfo(""))
    }

    @Test fun updateCompare() {
        assertTrue(isRemoteNewer(200_000, 100_000))
        assertFalse(isRemoteNewer(100_000, 100_000))
    }

    @Test fun allowLanExistingAndDuplicateHeal() {
        // 已有 allow-lan：替换不追加
        val existing = "allow-lan: false\n" + baseYaml
        val on = injectAllowLan(existing, true)
        assertEquals(1, on.lines().count { it.startsWith("allow-lan:") })
        assertTrue(on.contains("allow-lan: true"))
        // 已损坏：重复 allow-lan（截图 line1/line10）自愈保留最后一个
        val broken = "allow-lan: false\nmixed-port: 7890\nallow-lan: true\nproxies:\n  - {name: 香港01, type: ss}\n"
        val healed = healDuplicateTopKeys(broken)
        assertEquals(1, healed.lines().count { it.startsWith("allow-lan:") })
        assertTrue(healed.contains("allow-lan: true"))
        assertTrue(healed.contains("香港01"))
        // 引号键也认，不重复追加
        val quoted = injectAllowLan("\"allow-lan\": false\nproxies: []\n", true)
        assertEquals(1, quoted.lines().count { it.contains("allow-lan") })
        assertTrue(quoted.contains("allow-lan: true"))
        // 重复段合并不丢节点
        val dupSection = "proxies:\n  - {name: 甲, type: ss}\nrules:\n  - MATCH,DIRECT\nproxies:\n  - {name: 乙, type: ss}\n"
        val merged = healDuplicateTopKeys(dupSection)
        assertEquals(1, merged.lines().count { it == "proxies:" })
        assertTrue(merged.contains("甲") && merged.contains("乙"))
        // 流式 proxies 注入链式不产生重复段
        val flow = "proxies: [{name: 甲, type: ss, server: a.example.com, port: 1}]\nproxy-groups: [{name: 节点选择, type: select, proxies: [甲]}]\nrules: [MATCH,节点选择]\n"
        val chained = injectChain(flow, ChainConfig(server = "1.2.3.4", port = 1080, frontGroup = "节点选择"))
        assertEquals(1, chained.lines().count { it == "proxies:" })
        assertEquals(1, chained.lines().count { it == "proxy-groups:" })
        assertTrue(chained.contains("甲") && chained.contains("链式·落地"))
        // 正常配置自愈不变内容
        val normal = healDuplicateTopKeys(baseYaml)
        assertTrue(normal.contains("香港01") && normal.contains("MATCH,节点选择"))
    }
}
