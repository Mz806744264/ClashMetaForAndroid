package com.github.kr328.clash.design

import com.github.kr328.clash.design.model.Region
import com.github.kr328.clash.design.util.classifyProfileError
import com.github.kr328.clash.design.util.sanitizeErrorDetail
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RegionAndProfileErrorTest {
    @Test
    fun regionChineseEnglishFlagAndCode() {
        assertEquals("香港", Region.of("香港 01"))
        assertEquals("香港", Region.of("🇭🇰 HK-02"))
        assertEquals("日本", Region.of("Tokyo JP 01"))
        assertEquals("美国", Region.of("US-Los Angeles-01"))
        assertEquals("新加坡", Region.of("SG 新加坡"))
        assertEquals("英国", Region.of("GB London"))
        assertEquals("其他", Region.of("节点-01"))
        // 代码词界：普通英文词不应误判
        assertEquals("其他", Region.of("PLUS-01"))
        // 中转节点归箭头后地区，计数随之修正
        assertEquals("日本", Region.of("香港中转 → 日本-东京 01"))
        assertEquals("韩国", Region.of("香港中转 → 韩国 01"))
        assertEquals("美国", Region.of("香港中转 → 美国高速原生"))
        assertEquals("香港", Region.of("日本中转 → 香港 01"))
        val transit = Region.counts(listOf("香港中转 → 日本-东京", "香港中转 → 韩国01", "香港01"))
        assertTrue(transit.contains("日本" to 1))
        assertTrue(transit.contains("韩国" to 1))
        assertTrue(transit.contains("香港" to 1))
    }

    @Test
    fun regionCountsAndMatches() {
        val counts = Region.counts(listOf("香港01", "香港02", "日本01", "神秘01"))
        assertEquals("全部" to 4, counts.first())
        assertTrue(counts.contains("香港" to 2))
        assertTrue(counts.contains("其他" to 1))
        assertTrue(Region.matches("香港01", "香港"))
        assertFalse(Region.matches("香港01", "日本"))
        assertTrue(Region.matches("香港01", Region.ALL))
    }

    @Test
    fun profileErrorClassification() {
        assertTrue(classifyProfileError("timeout", vpnActive = true, zh = true)
            .contains("VPN"))
        assertTrue(classifyProfileError("HTTP 403", vpnActive = false, zh = true)
            .contains("失效或过期"))
        assertTrue(classifyProfileError("unknown host", vpnActive = false, zh = true)
            .contains("网络连不上"))
        assertTrue(classifyProfileError("certificate error", vpnActive = false, zh = true)
            .contains("安全连接"))
        assertTrue(classifyProfileError("yaml parse failed", vpnActive = false, zh = true)
            .contains("格式不对"))
    }

    @Test
    fun errorDetailSanitizesUrl() {
        val detail = sanitizeErrorDetail("Get https://example.com/sub/secret-token failed")
        assertFalse(detail.contains("secret-token"))
        assertTrue(detail.contains("已隐藏"))
    }
}
