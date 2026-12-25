package com.github.kr328.clash

import com.github.kr328.clash.util.parseOfflineProxies
import com.github.kr328.clash.util.parseNodeServersDeep
import com.github.kr328.clash.util.parseOfflineProxiesDetailed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class OfflineProxiesTest {
    private fun tempConfig(content: String): File {
        val file = File.createTempFile("config", ".yaml")
        file.writeText(content)
        file.deleteOnExit()
        return file
    }

    @Test
    fun parsesBlockAndFlowWithoutCredentials() {
        val file = tempConfig(
            """
            proxies:
              - name: 香港01
                type: ss
                server: secret.example.com
                port: 443
                password: secret-password
              - {name: 日本01, type: vmess, server: hidden.example.com, uuid: secret-uuid}
            proxy-groups:
              - name: 节点选择
                type: select
                proxies:
                  - 香港01
                  - 日本01
                  - DIRECT
              - name: 自动测速
                type: url-test
                proxies: [香港01, 日本01]
            rules:
              - MATCH,节点选择
            """.trimIndent()
        )
        val data = parseOfflineProxies(file)
        assertNotNull(data)
        assertEquals(2, data!!.totalProxies)
        assertEquals("ss", data.proxyTypes["香港01"])
        assertEquals("vmess", data.proxyTypes["日本01"])
        assertEquals(2, data.groups.size)
        assertEquals("select", data.groups[0].type)
        assertEquals(listOf("香港01", "日本01", "DIRECT"), data.groups[0].members)
        assertEquals(listOf("香港01", "日本01"), data.groups[1].members)
        val rendered = data.toString()
        assertFalse(rendered.contains("secret"))
        assertFalse(rendered.contains("hidden.example.com"))
    }

    @Test
    fun missingOrBrokenConfigReturnsNull() {
        assertNull(parseOfflineProxies(File("/nonexistent/config.yaml")))
        val brokenDir = java.nio.file.Files.createTempDirectory("broken").toFile()
        val broken = File(brokenDir, "config.yaml").apply { writeText("not: [valid") }
        assertNull(parseOfflineProxies(broken))
        assertTrue(true)
    }

    @Test
    fun indentlessGroupsBomAndFlowList() {
        val file = tempConfig(
            "\uFEFFproxies: [{name: 香港01, type: ss, server: hidden}, {name: 日本01, type: vmess}]\n" +
                "proxy-groups:\n" +
                "- name: 节点选择\n" +
                "  type: select\n" +
                "  proxies:\n" +
                "  - 香港01\n" +
                "  - 日本01\n" +
                "- name: 自动\n" +
                "  type: url-test\n" +
                "  proxies: [香港01]\n"
        )
        val data = parseOfflineProxies(file)
        assertNotNull(data)
        assertEquals(2, data!!.totalProxies)
        assertEquals(listOf("香港01", "日本01"), data.groups[0].members)
        assertEquals("自动", data.groups[1].name)
    }

    @Test
    fun anchorAndNameNotFirst() {
        val file = tempConfig(
            """
            proxies:
              - &a {type: ss, name: 新加坡01, server: hidden}
              - type: trojan
                name: 美国01
            proxy-groups:
              - name: 选择
                type: select
                proxies: [新加坡01, 美国01]
            """.trimIndent()
        )
        val data = parseOfflineProxies(file)
        assertNotNull(data)
        assertEquals(2, data!!.totalProxies)
        assertEquals("ss", data.proxyTypes["新加坡01"])
        assertEquals("trojan", data.proxyTypes["美国01"])
    }

    @Test
    fun proxyProvidersCacheAndUseExpansion() {
        val dir = java.nio.file.Files.createTempDirectory("profile").toFile()
        val config = File(dir, "config.yaml")
        config.writeText(
            """
            proxy-providers:
              sub:
                type: http
                url: https://example.com/sub
                path: ./providers/sub.yaml
            proxy-groups:
              - name: 节点选择
                type: select
                use:
                  - sub
            """.trimIndent()
        )
        val cacheDir = File(dir, "providers/proxy").apply { mkdirs() }
        File(cacheDir, "abc123hash").writeText(
            """
            proxies:
              - name: 香港缓存01
                type: ss
                server: hidden
              - {name: 日本缓存01, type: vmess, uuid: secret}
            """.trimIndent()
        )
        val data = parseOfflineProxies(config)
        assertNotNull(data)
        assertEquals(2, data!!.totalProxies)
        assertTrue(data.groups[0].members.contains("香港缓存01"))
        assertFalse(data.toString().contains("secret"))
    }

    @Test
    fun membersOnlyFallbackAndReasons() {
        val file = tempConfig(
            """
            proxy-groups:
              - name: 节点选择
                type: select
                proxies: [香港01, 日本01, DIRECT]
            """.trimIndent()
        )
        val data = parseOfflineProxies(file)
        assertNotNull(data)
        assertEquals(2, data!!.totalProxies)

        val missing = parseOfflineProxiesDetailed(File("/nonexistent/config.yaml"))
        assertNull(missing.data)
        assertTrue(missing.reason!!.contains("更新订阅"))

        val empty = parseOfflineProxiesDetailed(tempConfig(""))
        assertNull(empty.data)
        assertTrue(empty.reason!!.contains("空"))

        val providerOnly = parseOfflineProxiesDetailed(
            tempConfig(
                "proxy-providers:\n  sub:\n    type: http\n    url: https://e.com\n" +
                    "proxy-groups:\n  - name: 选择\n    type: select\n    use: [sub]\n"
            )
        )
        assertNull(providerOnly.data)
        assertTrue(providerOnly.reason!!.contains("缓存"))
    }

    @Test
    fun payloadTabQuotedAndBase64() {
        val payload = tempConfig(
            "payload:\n\t- \"name\": \"香港P01\"\n\t  \"type\": ss\n\t  server: hidden\n"
        )
        val d1 = parseOfflineProxies(payload)
        assertNotNull(d1)
        assertEquals("ss", d1!!.proxyTypes["香港P01"])

        val uriList = "ss://YWVzLTI1Ni1nY206cGFzc0BoaWRkZW4uZXhhbXBsZTo0NDM=#%E6%97%A5%E6%9C%ACU01\n" +
            "trojan://pass@hidden.example:443#美国U02"
        val b64 = java.util.Base64.getEncoder().encodeToString(uriList.toByteArray())
        val d2 = parseOfflineProxies(tempConfig(b64))
        assertNotNull(d2)
        assertTrue(d2!!.proxyTypes.containsKey("日本U01"))
        assertTrue(d2.proxyTypes.containsKey("美国U02"))
        assertFalse(d2.toString().contains("hidden.example"))
    }

    @Test
    fun relativeProviderPathRecursiveAndDiagnostic() {
        val dir = java.nio.file.Files.createTempDirectory("profile2").toFile()
        val config = File(dir, "config.yaml")
        config.writeText(
            "proxy-providers:\n  sub:\n    type: http\n" +
                "    url: https://example.com/secret-sub\n    path: ./sub/dir/nodes.yaml\n" +
                "proxy-groups:\n  - name: 选择\n    type: select\n    use: [sub]\n"
        )
        val sub = File(dir, "sub/dir").apply { mkdirs() }
        File(sub, "nodes.yaml").writeText(
            "payload:\n  - name: 新加坡R01\n    type: vmess\n    server: hidden\n    uuid: secret-uuid\n"
        )
        val data = parseOfflineProxies(config)
        assertNotNull(data)
        assertTrue(data!!.proxyTypes.containsKey("新加坡R01"))
        assertFalse(data.toString().contains("secret"))

        // 读不到时诊断只含文件名/大小/键名
        val emptyDir = java.nio.file.Files.createTempDirectory("profile3").toFile()
        val emptyCfg = File(emptyDir, "config.yaml")
        emptyCfg.writeText("mixed-port: 7890\nsecret: topsecretvalue\nrules:\n  - MATCH,DIRECT\n")
        val result = parseOfflineProxiesDetailed(emptyCfg)
        assertNull(result.data)
        assertNotNull(result.diagnostic)
        assertTrue(result.diagnostic!!.contains("config.yaml"))
        assertTrue(result.diagnostic!!.contains("mixed-port"))
        assertFalse(result.diagnostic!!.contains("topsecretvalue"))
        assertFalse(result.diagnostic!!.contains("7890"))
    }

    @Test
    fun deepServersFromProviderCachePayloadAndUri() {
        // 节点不在 config.yaml 的 proxies 段，而在 provider 缓存 payload 里：
        // 列表深扫能看到，干净度深扫必须同样读到 server（fix5 回归）
        val dir = java.nio.file.Files.createTempDirectory("profile5").toFile()
        val config = File(dir, "config.yaml")
        config.writeText(
            "proxy-providers:\n  sub:\n    type: http\n" +
                "    url: https://example.com/secret-sub\n    path: ./providers/sub.yaml\n" +
                "proxy-groups:\n  - name: 选择\n    type: select\n    use: [sub]\n"
        )
        val providers = File(dir, "providers").apply { mkdirs() }
        File(providers, "sub.yaml").writeText(
            "payload:\n" +
                "  - name: 香港C01\n    type: hysteria2\n    server: hk1.example.com\n    port: 443\n" +
                "  - {name: 日本C01, type: ss, server: jp1.example.com, port: 8388}\n" +
                "  - server: us1.example.com\n    name: 美国C01\n    type: trojan\n"
        )
        val data = parseOfflineProxies(config)
        assertNotNull(data)
        assertEquals(3, data!!.totalProxies)

        val servers = parseNodeServersDeep(config)
        assertEquals("hk1.example.com", servers["香港C01"])
        assertEquals("jp1.example.com", servers["日本C01"])
        assertEquals("us1.example.com", servers["美国C01"])
        // 干净度按列表节点名取 server，全部命中
        assertTrue(data.proxyTypes.keys.all { it in servers })

        // URI 列表订阅同样抠 host
        val uriDir = java.nio.file.Files.createTempDirectory("profile6").toFile()
        val uriCfg = File(uriDir, "config.yaml")
        uriCfg.writeText(
            "ss://YWVz@sg1.example.com:8388#新加坡U01\n" +
                "trojan://pass@kr1.example.com:443#韩国U01\n"
        )
        val uriServers = parseNodeServersDeep(uriCfg)
        assertEquals("sg1.example.com", uriServers["新加坡U01"])
        assertEquals("kr1.example.com", uriServers["韩国U01"])
    }
}
