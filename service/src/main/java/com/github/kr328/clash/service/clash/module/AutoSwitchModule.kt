package com.github.kr328.clash.service.clash.module

import android.app.Service
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.github.kr328.clash.common.log.Log
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.core.model.ProxySort
import com.github.kr328.clash.service.R
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.coroutines.coroutineContext

/**
 * 后台自动换：VPN 运行期间常驻监控（不依赖代理页打开）。
 * 当前节点连续 2 次健康检查失败，换同地区延迟最低的，冷却 5 分钟，通知提示。
 * 开关存 xiaoji_v2/auto_switch（默认开），地区筛选读 ui/proxy_region_filter。
 */
class AutoSwitchModule(service: Service) : Module<Unit>(service) {
    override suspend fun run() {
        delay(45_000)
        val failCounts = mutableMapOf<String, Int>()
        var lastSwitchAt = 0L
        while (coroutineContext.isActive) {
            try {
                val enabled = service.getSharedPreferences("xiaoji_v2", Service.MODE_PRIVATE)
                    .getBoolean("auto_switch", true)
                if (enabled) {
                    val region = service.getSharedPreferences("ui", Service.MODE_PRIVATE)
                        .getString("proxy_region_filter", "全部") ?: "全部"
                    for (groupName in Clash.queryGroupNames(true)) {
                        val group = Clash.queryGroup(groupName, ProxySort.Default)
                        if (!group.type.equals("Selector", true)) continue
                        Clash.healthCheck(groupName).await()
                        val fresh = Clash.queryGroup(groupName, ProxySort.Default)
                        val current = fresh.proxies.firstOrNull { it.name == fresh.now }
                        val failed = current == null || current.delay <= 0 ||
                            current.delay > 10_000
                        if (!failed) {
                            failCounts[groupName] = 0
                            continue
                        }
                        val fails = (failCounts[groupName] ?: 0) + 1
                        failCounts[groupName] = fails
                        val nowMs = System.currentTimeMillis()
                        if (fails >= 2 && nowMs - lastSwitchAt > 300_000) {
                            val candidate = fresh.proxies
                                .filter { it.name != fresh.now && !it.isGroup }
                                .filter { regionMatches(it.name, region) }
                                .filter { it.delay in 1..10_000 }
                                .minByOrNull { it.delay }
                            if (candidate != null &&
                                Clash.patchSelector(groupName, candidate.name)
                            ) {
                                lastSwitchAt = nowMs
                                failCounts[groupName] = 0
                                notifySwitch(candidate.name, candidate.delay)
                                Log.i("AutoSwitch: $groupName -> ${candidate.name}")
                            } else if (candidate == null) {
                                lastSwitchAt = nowMs
                                notifyNoCandidate(region)
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                // 监控失败不打扰，下一轮再试
            }
            delay(60_000)
        }
    }

    private fun notifySwitch(name: String, delayMs: Int) {
        notify("节点已自动切换", "原节点连不上，已换到 $name（${delayMs}ms）")
    }

    private fun notifyNoCandidate(region: String) {
        notify(
            "节点连不上",
            "${if (region == "全部") "全部" else region}地区内没有可用节点，未换到其他地区，打开小吉加速手动选"
        )
    }

    private fun notify(title: String, text: String) {
        try {
            val manager = NotificationManagerCompat.from(service)
            manager.createNotificationChannel(
                NotificationChannelCompat.Builder(
                    CHANNEL, NotificationManagerCompat.IMPORTANCE_DEFAULT
                ).setName("自动换节点").build()
            )
            val notification = NotificationCompat.Builder(service, CHANNEL)
                .setSmallIcon(R.drawable.ic_logo_service)
                .setContentTitle(title)
                .setContentText(text)
                .setAutoCancel(true)
                .build()
            manager.notify(NOTIFY_ID, notification)
        } catch (e: Exception) {
            // 通知发不出不影响切换本身
        }
    }

    companion object {
        private const val CHANNEL = "xiaoji_auto_switch"
        private const val NOTIFY_ID = 20261225

        // 与 design/Region 对齐的常用地区关键词（service 不能依赖 design，精简复制）
        private val keywords: Map<String, List<String>> = mapOf(
            "香港" to listOf("香港", "Hong Kong", "HongKong", "🇭🇰", "HK"),
            "台湾" to listOf("台湾", "台灣", "Taiwan", "Taipei", "台北", "🇹🇼", "TW"),
            "日本" to listOf("日本", "Japan", "Tokyo", "东京", "Osaka", "大阪", "🇯🇵", "JP"),
            "韩国" to listOf("韩国", "Korea", "Seoul", "首尔", "🇰🇷", "KR"),
            "新加坡" to listOf("新加坡", "Singapore", "狮城", "🇸🇬", "SG"),
            "美国" to listOf("美国", "United States", "America", "Los Angeles", "洛杉矶", "San Jose", "Seattle", "西雅图", "New York", "纽约", "🇺🇸", "US"),
            "英国" to listOf("英国", "United Kingdom", "Britain", "London", "伦敦", "🇬🇧", "UK"),
            "德国" to listOf("德国", "Germany", "Frankfurt", "法兰克福", "🇩🇪", "DE"),
            "法国" to listOf("法国", "France", "Paris", "巴黎", "🇫🇷", "FR"),
            "加拿大" to listOf("加拿大", "Canada", "Toronto", "多伦多", "Vancouver", "🇨🇦", "CA"),
            "澳大利亚" to listOf("澳大利亚", "澳洲", "Australia", "Sydney", "悉尼", "🇦🇺", "AU"),
            "印度" to listOf("印度", "India", "🇮🇳", "IN"),
            "荷兰" to listOf("荷兰", "Netherlands", "Amsterdam", "🇳🇱", "NL"),
            "泰国" to listOf("泰国", "Thailand", "Bangkok", "曼谷", "🇹🇭", "TH"),
            "越南" to listOf("越南", "Vietnam", "🇻🇳", "VN"),
            "菲律宾" to listOf("菲律宾", "Philippines", "Manila", "🇵🇭", "PH"),
            "马来西亚" to listOf("马来西亚", "Malaysia", "吉隆坡", "🇲🇾", "MY"),
            "印度尼西亚" to listOf("印度尼西亚", "印尼", "Indonesia", "Jakarta", "🇮🇩", "ID"),
            "俄罗斯" to listOf("俄罗斯", "Russia", "Moscow", "莫斯科", "🇷🇺", "RU"),
            "土耳其" to listOf("土耳其", "Turkey", "Istanbul", "🇹🇷", "TR"),
        )

        /** 中转节点取箭头后段、最后出现的地区关键词判地区，与 design/Region 对齐。 */
        fun regionOf(nodeName: String): String? {
            val arrows = listOf("→", "->", "➜", "»", "›", "=>")
            var segment = nodeName
            var bestArrow = -1
            var arrowLen = 0
            for (a in arrows) {
                val idx = nodeName.lastIndexOf(a)
                if (idx > bestArrow) { bestArrow = idx; arrowLen = a.length }
            }
            if (bestArrow >= 0) segment = nodeName.substring(bestArrow + arrowLen)
            return regionOfSegment(segment) ?: regionOfSegment(nodeName)
        }

        private fun regionOfSegment(text: String): String? {
            var best: String? = null
            var bestPos = -1
            var bestLen = 0
            for ((region, words) in keywords) {
                for (word in words) {
                    val positions = if (word.length == 2 && word.all { it.isLetter() }) {
                        Regex("(?i)(?<![A-Za-z])$word(?![A-Za-z])")
                            .findAll(text).map { it.range.first }.toList()
                    } else {
                        val list = mutableListOf<Int>()
                        var idx = text.indexOf(word, ignoreCase = true)
                        while (idx >= 0) {
                            list.add(idx)
                            idx = text.indexOf(word, idx + 1, ignoreCase = true)
                        }
                        list
                    }
                    for (pos in positions) {
                        if (pos > bestPos || (pos == bestPos && word.length > bestLen)) {
                            best = region; bestPos = pos; bestLen = word.length
                        }
                    }
                }
            }
            return best
        }

        fun regionMatches(nodeName: String, region: String): Boolean {
            if (region == "全部") return true
            return regionOf(nodeName) == region
        }
    }
}
