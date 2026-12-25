package com.github.kr328.clash

import com.github.kr328.clash.util.parseOfflineProxies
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
}
