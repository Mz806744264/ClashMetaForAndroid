package com.github.kr328.clash

import com.github.kr328.clash.util.parseOfflineProxies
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
        assertNull(parseOfflineProxies(tempConfig("not: [valid")))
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
}
