package com.github.kr328.clash.util

// V2 纯逻辑：链式注入、广告拦截、局域网、干净度、智能打分、脱敏、订阅信息。无 Android 依赖，可单测。
// 红线：节点服务器地址只在检测时内存使用，绝不写入缓存/日志/界面。

// ---------- 1. 本地链式节点 ----------
data class ChainConfig(
    val name: String = "链式·落地",
    val server: String = "",
    val port: Int = 0,
    val username: String = "",
    val password: String = "",
    val frontGroup: String = "",
)

fun validateChain(c: ChainConfig): String? = when {
    c.server.isBlank() -> "落地地址不能为空，填 SOCKS5 的 IP 或域名"
    c.server.contains(' ') || c.server.contains("://") -> "落地地址只填 IP 或域名，不要带 socks5:// 和空格"
    c.port !in 1..65535 -> "端口不对，填 1 到 65535 之间的数字"
    else -> null
}

private fun yamlQuote(s: String): String =
    "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

const val CHAIN_MARKER_BEGIN = "# xiaoji-chain-begin"
const val CHAIN_MARKER_END = "# xiaoji-chain-end"
const val CHAIN_GROUP_BEGIN = "# xiaoji-chain-group-begin"
const val CHAIN_GROUP_END = "# xiaoji-chain-group-end"

private fun stripMarkerBlock(yaml: String, begin: String, end: String): String {
    val out = mutableListOf<String>()
    var inside = false
    for (line in yaml.lines()) {
        when {
            line.contains(begin) -> inside = true
            line.contains(end) -> inside = false
            !inside -> out.add(line)
        }
    }
    return out.joinToString("\n")
}

fun stripChain(yaml: String): String =
    stripMarkerBlock(stripMarkerBlock(yaml, CHAIN_MARKER_BEGIN, CHAIN_MARKER_END),
        CHAIN_GROUP_BEGIN, CHAIN_GROUP_END)

/**
 * 把链式 SOCKS5 节点注入配置：proxies 段加节点（dialer-proxy 指向前置组），
 * proxy-groups 段加「链式出口」选择组。chain 为 null 时只移除。
 * 凭据只写进手机本地配置文件，不进日志。
 */
fun injectChain(yaml: String, chain: ChainConfig?): String {
    var text = stripChain(yaml)
    if (chain == null) return text
    val proxyBlock = buildString {
        appendLine("  $CHAIN_MARKER_BEGIN")
        appendLine("  - name: ${yamlQuote(chain.name)}")
        appendLine("    type: socks5")
        appendLine("    server: ${yamlQuote(chain.server)}")
        appendLine("    port: ${chain.port}")
        if (chain.username.isNotEmpty()) appendLine("    username: ${yamlQuote(chain.username)}")
        if (chain.password.isNotEmpty()) appendLine("    password: ${yamlQuote(chain.password)}")
        if (chain.frontGroup.isNotBlank())
            appendLine("    dialer-proxy: ${yamlQuote(chain.frontGroup.trim())}")
        appendLine("    udp: true")
        appendLine("  $CHAIN_MARKER_END")
    }
    text = insertUnderTopKey(text, "proxies", proxyBlock)
    val groupBlock = buildString {
        appendLine("  $CHAIN_GROUP_BEGIN")
        appendLine("  - name: ${yamlQuote("链式出口")}")
        appendLine("    type: select")
        appendLine("    proxies: [${yamlQuote(chain.name)}, DIRECT]")
        appendLine("  $CHAIN_GROUP_END")
    }
    text = insertUnderTopKey(text, "proxy-groups", groupBlock)
    return text
}

/** 在顶层 key: 行之后插入块；没有该段则在文末新建。流式段（key: [...]）改为新建段追加在文末同名会冲突，故流式时把块插到段后并保留原行——mihomo 对重复键取后者有风险，流式配置极少，界面会提示。 */
private fun insertUnderTopKey(yaml: String, key: String, block: String): String {
    val lines = yaml.lines()
    val idx = lines.indexOfFirst {
        val t = it.trim()
        !it.startsWith(" ") && !it.startsWith("\t") &&
            (t == "$key:" || t.startsWith("$key: #"))
    }
    if (idx < 0) {
        return yaml.trimEnd() + "\n$key:\n" + block
    }
    val out = StringBuilder()
    lines.forEachIndexed { i, line ->
        out.appendLine(line)
        if (i == idx) out.append(block)
    }
    return out.toString()
}

// ---------- 8. 广告域名拦截 ----------
const val AD_MARKER_BEGIN = "# xiaoji-adblock-begin"
const val AD_MARKER_END = "# xiaoji-adblock-end"

val AD_DOMAINS = listOf(
    "doubleclick.net", "googlesyndication.com", "googleadservices.com",
    "adservice.google.com", "ads.yahoo.com", "advertising.com",
    "adnxs.com", "adsrvr.org", "amazon-adsystem.com", "criteo.com",
    "taboola.com", "outbrain.com", "scorecardresearch.com",
    "quantserve.com", "moatads.com", "adform.net", "pubmatic.com",
    "rubiconproject.com", "openx.net", "smartadserver.com",
    "adcolony.com", "applovin.com", "unityads.unity3d.com",
    "vungle.com", "inmobi.com", "mopub.com", "chartboost.com",
    "umeng.com", "umengcloud.com", "talkingdata.com", "mob.com",
    "ad.xiaomi.com", "ad.intl.xiaomi.com", "adsfs.oppomobile.com",
    "adx.ads.oppomobile.com", "iadsdk.apple.com", "adapi.vivo.com.cn",
    "sdk.e.qq.com", "mi.gdt.qq.com", "pgdt.gtimg.cn",
    "ad.12306.cn", "ads.tiktok.com", "analytics.tiktok.com",
)

fun injectAdBlock(yaml: String, enabled: Boolean): String {
    val cleaned = stripMarkerBlock(yaml, AD_MARKER_BEGIN, AD_MARKER_END)
    if (!enabled) return cleaned
    val block = buildString {
        appendLine("  $AD_MARKER_BEGIN")
        AD_DOMAINS.forEach { appendLine("  - DOMAIN-SUFFIX,$it,REJECT") }
        appendLine("  $AD_MARKER_END")
    }
    return insertUnderTopKey(cleaned, "rules", block)
}

// ---------- 9. 局域网共享 ----------
fun injectAllowLan(yaml: String, enabled: Boolean): String {
    val lines = yaml.lines().toMutableList()
    var replaced = false
    for (i in lines.indices) {
        val line = lines[i]
        if (!line.startsWith(" ") && !line.startsWith("\t") &&
            line.trim().startsWith("allow-lan:")
        ) {
            lines[i] = "allow-lan: $enabled"
            replaced = true
            break
        }
    }
    if (!replaced) lines.add(0, "allow-lan: $enabled")
    // 确保有 mixed-port 给局域网设备填
    val hasPort = lines.any {
        !it.startsWith(" ") && (it.trim().startsWith("mixed-port:") ||
            it.trim().startsWith("port:"))
    }
    if (enabled && !hasPort) lines.add(1, "mixed-port: 7890")
    return lines.joinToString("\n")
}

fun lanPortOf(yaml: String): Int {
    for (line in yaml.lines()) {
        if (line.startsWith(" ") || line.startsWith("\t")) continue
        val t = line.trim()
        if (t.startsWith("mixed-port:")) return t.substringAfter(':').trim().toIntOrNull() ?: 7890
        if (t.startsWith("port:")) return t.substringAfter(':').trim().toIntOrNull() ?: 7890
    }
    return 7890
}

// ---------- 5. 订阅到期与剩余流量 ----------
data class SubInfo(val upload: Long, val download: Long, val total: Long, val expire: Long)

/** 解析 subscription-userinfo 响应头：upload=..; download=..; total=..; expire=.. */
fun parseSubscriptionUserinfo(header: String?): SubInfo? {
    if (header.isNullOrBlank()) return null
    val map = header.split(';').mapNotNull {
        val parts = it.trim().split('=', limit = 2)
        if (parts.size == 2) parts[0].trim() to parts[1].trim().toLongOrNull() else null
    }.toMap()
    if (map.isEmpty()) return null
    return SubInfo(map["upload"] ?: 0, map["download"] ?: 0,
        map["total"] ?: 0, map["expire"] ?: 0)
}

fun formatSubInfo(info: SubInfo?, nowEpochSec: Long): String {
    if (info == null || (info.total <= 0 && info.expire <= 0))
        return "机场未提供到期/流量信息（订阅响应里没有），以机场官网为准"
    val sb = StringBuilder()
    if (info.total > 0) {
        val used = info.upload + info.download
        val left = (info.total - used).coerceAtLeast(0)
        sb.append("剩余流量 ${formatBytesHuman(left)} / 共 ${formatBytesHuman(info.total)}")
    }
    if (info.expire > 0) {
        val days = (info.expire - nowEpochSec) / 86400
        if (sb.isNotEmpty()) sb.append("；")
        sb.append(
            when {
                days < 0 -> "已过期 ${-days} 天"
                days == 0L -> "今天到期"
                else -> "还剩 $days 天到期"
            }
        )
    }
    return sb.toString()
}

// ---------- 12. 节点 IP 干净度 ----------
data class CleanInfo(
    val kind: String,      // 住宅 / 机房 / 移动 / 未知
    val score: Int,        // 0-100，越高越干净
    val date: String,      // yyyy-MM-dd 检测日期
    val country: String = "",
) {
    fun label(): String {
        val level = when {
            score >= 80 -> "干净"
            score >= 55 -> "一般"
            else -> "偏脏"
        }
        val d = if (date.length >= 10) date.substring(5) else date
        return "$kind·$level$score · ${d}检测"
    }
}

/** 由 ip-api 的 proxy/hosting/mobile 字段判定类型与干净分。查不到不调用本函数，标未检测。 */
fun cleanlinessOf(proxy: Boolean, hosting: Boolean, mobile: Boolean, date: String,
                  country: String = ""): CleanInfo = when {
    hosting && proxy -> CleanInfo("机房", 20, date, country)
    hosting -> CleanInfo("机房", 38, date, country)
    mobile -> CleanInfo("移动", 85, date, country)
    proxy -> CleanInfo("未知", 55, date, country)
    else -> CleanInfo("住宅", 92, date, country)
}

fun serializeCleanCache(cache: Map<String, CleanInfo>): String =
    cache.entries.joinToString("\n") { (name, info) ->
        listOf(name.replace('\t', ' '), info.kind, info.score.toString(),
            info.date, info.country.replace('\t', ' ')).joinToString("\t")
    }

fun parseCleanCache(text: String?): Map<String, CleanInfo> {
    if (text.isNullOrBlank()) return emptyMap()
    val out = linkedMapOf<String, CleanInfo>()
    for (line in text.lines()) {
        val p = line.split('\t')
        if (p.size >= 4) {
            val score = p[2].toIntOrNull() ?: continue
            out[p[0]] = CleanInfo(p[1], score, p[3], p.getOrElse(4) { "" })
        }
    }
    return out
}

/**
 * 从配置里抠节点名 -> 服务器地址，仅供手动检测干净度时内存使用。
 * 返回值绝不落盘、不进日志、不显示。支持块式与流式。
 */
fun parseNodeServers(yaml: String): Map<String, String> {
    val out = linkedMapOf<String, String>()
    var section = ""
    var currentName: String? = null
    var pendingServer: String? = null
    for (raw in yaml.lines()) {
        val line = raw.trim()
        if (line.isEmpty() || line.startsWith("#")) continue
        val indent = raw.length - raw.trimStart().length
        if (indent == 0 && !line.startsWith("-") && line.contains(':')) {
            section = line.substringBefore(':').trim().trim('"', '\'')
            currentName = null
            if (section == "proxies" && line.contains('{')) {
                // 流式整段同行
                Regex("""\{[^{}]*\}""").findAll(line).forEach { m ->
                    val obj = m.value
                    val name = flowVal(obj, "name")
                    val server = flowVal(obj, "server")
                    if (!name.isNullOrEmpty() && !server.isNullOrEmpty()) out[name] = server
                }
            }
            continue
        }
        if (section != "proxies") continue
        when {
            line.startsWith("-") -> {
                val rest = line.removePrefix("-").trim()
                    .let { if (it.startsWith("&")) it.substringAfter(' ', "").trim() else it }
                currentName = null
                if (rest.startsWith("{")) {
                    val name = flowVal(rest, "name")
                    val server = flowVal(rest, "server")
                    if (!name.isNullOrEmpty() && !server.isNullOrEmpty()) out[name] = server
                    currentName = name
                } else if (rest.startsWith("name:")) {
                    currentName = cleanScalar(rest.substringAfter(':'))
                } else if (rest.startsWith("server:")) {
                    // server 在 name 前出现时暂存
                    pendingServer = cleanScalar(rest.substringAfter(':'))
                }
            }
            line.startsWith("name:") -> {
                currentName = cleanScalar(line.substringAfter(':'))
                val pending = pendingServer
                if (!currentName.isNullOrEmpty() && !pending.isNullOrEmpty()) {
                    out[currentName!!] = pending
                }
                pendingServer = null
            }
            line.startsWith("server:") -> {
                val server = cleanScalar(line.substringAfter(':'))
                if (!currentName.isNullOrEmpty() && server.isNotEmpty()) {
                    out[currentName!!] = server
                } else pendingServer = server
            }
            line.startsWith("{") -> {
                val name = flowVal(line, "name")
                val server = flowVal(line, "server")
                if (!name.isNullOrEmpty() && !server.isNullOrEmpty()) out[name] = server
            }
        }
    }
    return out
}

private fun cleanScalar(raw: String): String {
    var v = raw.trim().trimEnd(',')
    if (!v.startsWith("\"") && !v.startsWith("'")) {
        val hash = v.indexOf(" #")
        if (hash >= 0) v = v.substring(0, hash).trim()
    }
    if (v.length >= 2 && ((v.first() == '"' && v.last() == '"') ||
            (v.first() == '\'' && v.last() == '\''))
    ) v = v.substring(1, v.length - 1)
    return v.trim()
}

private fun flowVal(obj: String, field: String): String? {
    val regex = Regex("""(?:^|[{,]\s*)['"]?""" + field + """['"]?\s*:\s*("[^"]*"|'[^']*'|[^,}]+)""")
    return regex.find(obj)?.groupValues?.get(1)?.let { cleanScalar(it) }
}

// ---------- 7. 智能选节点打分 ----------
/** 延迟 60% + 历史成功率 40%。delay<=0（没测通）返回 -1 不参与。无历史按 0.7 中性。 */
fun smartScore(delayMs: Int, success: Int, total: Int): Double {
    if (delayMs <= 0) return -1.0
    val latency = 100.0 - minOf(delayMs, 2000) / 20.0
    val reliability = if (total <= 0) 0.7 else success.toDouble() / total
    return latency * 0.6 + reliability * 40.0
}

fun parseHistory(text: String?): MutableMap<String, Pair<Int, Int>> {
    val out = mutableMapOf<String, Pair<Int, Int>>()
    if (text.isNullOrBlank()) return out
    for (line in text.lines()) {
        val p = line.split('\t')
        if (p.size == 3) {
            val s = p[1].toIntOrNull() ?: continue
            val t = p[2].toIntOrNull() ?: continue
            out[p[0]] = s to t
        }
    }
    return out
}

fun serializeHistory(history: Map<String, Pair<Int, Int>>): String =
    history.entries.joinToString("\n") { (n, st) ->
        "${n.replace('\t', ' ')}\t${st.first}\t${st.second}"
    }

// ---------- 11. 日志脱敏 ----------
fun redactLog(text: String): String {
    var out = text
    // URL（订阅链接等）整段打码
    out = Regex("""https?://\S+""").replace(out, "https://***已打码***")
    // UUID
    out = Regex("""[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}""")
        .replace(out, "***UUID已打码***")
    // 键值型凭据
    out = Regex(
        """(?i)(password|passwd|pwd|token|secret|uuid|username|server|host|address|psk|key)(\s*[:=]\s*)("[^"]*"|'[^']*'|\S+)"""
    ).replace(out) { m -> "${m.groupValues[1]}${m.groupValues[2]}***已打码***" }
    // IPv4 全址打码（保留首段便于排查地区）
    out = Regex("""\b(\d{1,3})\.\d{1,3}\.\d{1,3}\.\d{1,3}\b""")
        .replace(out) { m -> "${m.groupValues[1]}.*.*.*" }
    // 长十六进制串（密钥/哈希）
    out = Regex("""\b[0-9a-fA-F]{32,}\b""").replace(out, "***已打码***")
    return out
}

// ---------- 10. 检查更新 ----------
fun isRemoteNewer(remoteEpochMs: Long, localEpochMs: Long): Boolean =
    remoteEpochMs > localEpochMs + 60_000
