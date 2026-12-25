package com.github.kr328.clash.util

// V1 纯逻辑：自定义规则校验/注入、节点去重统计、流量累计。无 Android 依赖，可单测。

enum class RuleAction(val policy: String, val label: String) {
    Proxy("GLOBAL", "走代理"),
    Direct("DIRECT", "直连"),
    Reject("REJECT", "拦截"),
}

/** 返回 null 表示合法，否则返回大白话错误。 */
fun validateRuleInput(raw: String): String? {
    val s = raw.trim()
    if (s.isEmpty()) return "不能为空，填一个域名或 IP，例如 example.com"
    if (s.contains(' ') || s.contains(',') || s.contains("://"))
        return "格式不对：只填域名或 IP，不要带 http:// 和空格"
    if (isIpv4(s)) return null
    if (s.contains('/')) {
        val parts = s.split('/')
        if (parts.size == 2 && isIpv4(parts[0]) && parts[1].toIntOrNull() in 0..32) return null
        return "IP 段格式不对，例如 192.168.1.0/24"
    }
    val domain = s.removePrefix("*.")
    if (!domain.contains('.')) return "域名要带后缀，例如 example.com"
    if (domain.startsWith('.') || domain.endsWith('.') || domain.contains(".."))
        return "域名格式不对，检查一下点的位置"
    val labelOk = domain.split('.').all { part ->
        part.isNotEmpty() && part.length <= 63 &&
            part.all { it.isLetterOrDigit() || it == '-' } &&
            !part.startsWith('-') && !part.endsWith('-')
    }
    if (!labelOk) return "域名里有不允许的字符，只能用字母、数字、- 和点"
    return null
}

fun isIpv4(s: String): Boolean {
    val parts = s.split('.')
    return parts.size == 4 && parts.all { p ->
        p.isNotEmpty() && p.length <= 3 && p.all { it.isDigit() } &&
            (p.toIntOrNull() ?: -1) in 0..255
    }
}

/** 生成 mihomo 规则行。调用前先 validateRuleInput。 */
fun buildRule(raw: String, action: RuleAction): String {
    val s = raw.trim()
    return when {
        s.contains('/') -> "IP-CIDR,$s,${action.policy},no-resolve"
        isIpv4(s) -> "IP-CIDR,$s/32,${action.policy},no-resolve"
        else -> "DOMAIN-SUFFIX,${s.removePrefix("*.")},${action.policy}"
    }
}

const val RULE_MARKER_BEGIN = "# xiaoji-custom-rules-begin"
const val RULE_MARKER_END = "# xiaoji-custom-rules-end"

/**
 * 把自定义规则注入配置 rules 列表最前面（优先于订阅规则）。
 * 找不到 rules: 段时在文件末尾新建。重复注入先清旧标记块。
 */
fun injectCustomRules(yaml: String, rules: List<String>): String {
    val cleaned = stripCustomRules(healDuplicateTopKeys(yaml))
    if (rules.isEmpty()) return cleaned
    val block = buildString {
        appendLine("  $RULE_MARKER_BEGIN")
        rules.forEach { appendLine("  - $it") }
        appendLine("  $RULE_MARKER_END")
    }
    val lines = cleaned.lines()
    val idx = lines.indexOfFirst { it.trim() == "rules:" }
    if (idx < 0) {
        return cleaned.trimEnd() + "\nrules:\n" + block
    }
    val out = StringBuilder()
    lines.forEachIndexed { i, line ->
        out.appendLine(line)
        if (i == idx) out.append(block)
    }
    return out.toString()
}

fun stripCustomRules(yaml: String): String {
    val lines = yaml.lines()
    val out = mutableListOf<String>()
    var inside = false
    for (line in lines) {
        when {
            line.contains(RULE_MARKER_BEGIN) -> inside = true
            line.contains(RULE_MARKER_END) -> inside = false
            !inside -> out.add(line)
        }
    }
    return out.joinToString("\n")
}

/** 同名同类型重复节点数（全部订阅聚合去重提示用）。 */
fun duplicateNodeCount(nodes: List<Pair<String, String>>): Int {
    val seen = mutableSetOf<Pair<String, String>>()
    var dup = 0
    for (n in nodes) if (!seen.add(n)) dup++
    return dup
}

data class TrafficBook(
    val dayKey: String = "",
    val dayBytes: Long = 0,
    val monthKey: String = "",
    val monthBytes: Long = 0,
    val lastSessionTotal: Long = 0,
)

/**
 * 累计流量：sessionTotal 是内核本次运行总流量（重启归零）。
 * 增量 = 本次 - 上次记录；若变小说明重启过，增量 = 本次全部。
 */
fun accumulateTraffic(book: TrafficBook, sessionTotal: Long, today: String, month: String): TrafficBook {
    val delta = if (sessionTotal >= book.lastSessionTotal)
        sessionTotal - book.lastSessionTotal else sessionTotal
    return TrafficBook(
        dayKey = today,
        dayBytes = (if (book.dayKey == today) book.dayBytes else 0) + delta,
        monthKey = month,
        monthBytes = (if (book.monthKey == month) book.monthBytes else 0) + delta,
        lastSessionTotal = sessionTotal,
    )
}

fun formatBytesHuman(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var v = bytes.toDouble()
    var u = "B"
    for (unit in units) {
        v /= 1024
        u = unit
        if (v < 1024) break
    }
    return String.format("%.1f %s", v, u)
}

/** 简单条形图（文本），max 为参照最大值。 */
fun trafficBar(value: Long, max: Long, width: Int = 16): String {
    if (max <= 0) return "░".repeat(width)
    val filled = ((value.toDouble() / max) * width).toInt().coerceIn(0, width)
    return "█".repeat(filled) + "░".repeat(width - filled)
}
