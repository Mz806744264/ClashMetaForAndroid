package com.github.kr328.clash.util

import java.io.File

/**
 * 离线解析配置，只取节点名/类型和分组结构。
 * 绝不读取或保存服务器地址、端口、密码、UUID 等凭据字段。
 *
 * 容错覆盖真实订阅常见写法：
 * - 块式 / 流式（proxies: [{...}, {...}]）/ 锚点（- &a {name: ...}）
 * - 无缩进列表（proxy-groups 下成员与分组同缩进）
 * - BOM 文件头
 * - 节点只在 proxy-providers 里：读 profile 目录 providers/ 下的缓存文件
 * - 节点只出现在分组名单里（provider 未缓存）：用分组名单兜底显示
 */
data class OfflineGroup(
    val name: String,
    val type: String,
    val members: List<String>,
)

data class OfflineProxies(
    val groups: List<OfflineGroup>,
    val proxyTypes: Map<String, String>,
    val totalProxies: Int,
)

/** data 为空时 reason 给大白话原因，界面必须显示，不能空白装死。 */
data class OfflineParseResult(
    val data: OfflineProxies?,
    val reason: String?,
)

private fun cleanYamlScalar(raw: String): String {
    var v = raw.trim().trimEnd(',')
    // 去掉锚点/别名标记：&anchor value / *alias
    if (v.startsWith("&")) {
        v = v.substringAfter(' ', "").trim()
    }
    if (!v.startsWith("\"") && !v.startsWith("'")) {
        val hash = v.indexOf(" #")
        if (hash >= 0) v = v.substring(0, hash).trim()
    }
    if (v.length >= 2 &&
        ((v.first() == '"' && v.last() == '"') || (v.first() == '\'' && v.last() == '\''))
    ) {
        v = v.substring(1, v.length - 1)
    }
    return v.trim()
}

private fun flowField(line: String, field: String): String? {
    val regex = Regex("""(?:^|[{,]\s*)['"]?""" + field + """['"]?\s*:\s*("[^"]*"|'[^']*'|[^,}]+)""")
    return regex.find(line)?.groupValues?.get(1)?.let { cleanYamlScalar(it) }
}

/** 从一行流式文本里抠出所有 {name: ..., type: ...} 节点。 */
private fun collectFlowProxies(text: String, into: MutableMap<String, String>) {
    var depth = 0
    var start = -1
    for (i in text.indices) {
        when (text[i]) {
            '{' -> {
                if (depth == 0) start = i
                depth++
            }
            '}' -> {
                depth--
                if (depth == 0 && start >= 0) {
                    val obj = text.substring(start, i + 1)
                    val name = flowField(obj, "name")
                    if (!name.isNullOrEmpty()) {
                        into[name] = flowField(obj, "type") ?: into[name] ?: ""
                    }
                    start = -1
                }
            }
        }
    }
}

private class RawParse {
    val proxyTypes = linkedMapOf<String, String>()
    val groups = mutableListOf<OfflineGroup>()
    val groupUses = mutableListOf<Pair<String, List<String>>>() // 组名 -> use 的 provider 名
    var sawProxyProviders = false
    var sawAnyContent = false
}

private fun parseYamlText(text: String, providerPayload: Boolean = false): RawParse {
    val out = RawParse()
    var section = if (providerPayload) "proxies" else ""
    var currentProxy: String? = null
    var pendingType: String? = null
    var groupName: String? = null
    var groupType = ""
    var groupMembers = mutableListOf<String>()
    var groupUse = mutableListOf<String>()
    var inGroupMembers = false
    var inGroupUse = false

    fun flushGroup() {
        val name = groupName ?: return
        out.groups.add(OfflineGroup(name, groupType, groupMembers.toList()))
        if (groupUse.isNotEmpty()) out.groupUses.add(name to groupUse.toList())
        groupName = null
        groupType = ""
        groupMembers = mutableListOf()
        groupUse = mutableListOf()
        inGroupMembers = false
        inGroupUse = false
    }

    fun addMemberList(rest: String, target: MutableList<String>) {
        target.addAll(
            rest.trim('[', ']').split(',')
                .map { cleanYamlScalar(it) }
                .filter { it.isNotEmpty() }
        )
    }

    for (rawLine0 in text.lineSequence()) {
        val rawLine = rawLine0.trimStart('\uFEFF')
        if (rawLine.isBlank() || rawLine.trimStart().startsWith("#")) continue
        out.sawAnyContent = true
        val indent = rawLine.length - rawLine.trimStart().length
        val line = rawLine.trim()

        // 顶层键（无缩进、非列表项）
        if (indent == 0 && !line.startsWith("-") && line.contains(':')) {
            flushGroup()
            currentProxy = null
            section = cleanYamlScalar(line.substringBefore(':'))
            if (section == "proxy-providers") out.sawProxyProviders = true
            // proxies: [{...}] 流式同行
            val rest = line.substringAfter(':', "").trim()
            if (section == "proxies" && rest.contains('{')) {
                collectFlowProxies(rest, out.proxyTypes)
            }
            continue
        }

        when (section) {
            "proxies" -> {
                when {
                    line.startsWith("-") -> {
                        var rest = line.removePrefix("-").trim()
                        if (rest.startsWith("&")) rest = rest.substringAfter(' ', "").trim()
                        when {
                            rest.startsWith("{") -> {
                                collectFlowProxies(rest, out.proxyTypes)
                                currentProxy = flowField(rest, "name")
                            }
                            rest.startsWith("name:") || rest.startsWith("\"name\":") ||
                                rest.startsWith("'name':") -> {
                                val name = cleanYamlScalar(rest.substringAfter(':'))
                                currentProxy = name
                                if (name.isNotEmpty() && name !in out.proxyTypes) {
                                    out.proxyTypes[name] = ""
                                }
                            }
                            rest.startsWith("type:") -> {
                                // name 在后面行，先记下类型等 name 行
                                currentProxy = null
                                pendingType = cleanYamlScalar(rest.removePrefix("type:"))
                            }
                            else -> currentProxy = null
                        }
                    }
                    line.startsWith("{") -> collectFlowProxies(line, out.proxyTypes)
                    line.startsWith("name:") -> {
                        val name = cleanYamlScalar(line.removePrefix("name:"))
                        currentProxy = name
                        if (name.isNotEmpty()) {
                            out.proxyTypes[name] =
                                pendingType ?: out.proxyTypes[name] ?: ""
                        }
                        pendingType = null
                    }
                    line.startsWith("type:") && currentProxy != null -> {
                        out.proxyTypes[currentProxy!!] =
                            cleanYamlScalar(line.removePrefix("type:"))
                    }
                    // server/port/password/uuid 等字段一律不读不存
                }
            }

            "proxy-groups" -> {
                val isGroupItem = line.startsWith("-") && run {
                    var rest = line.removePrefix("-").trim()
                    if (rest.startsWith("&")) rest = rest.substringAfter(' ', "").trim()
                    rest.startsWith("name:") || rest.startsWith("{")
                }
                when {
                    isGroupItem && !inGroupMembers && !inGroupUse -> {
                        flushGroup()
                        var rest = line.removePrefix("-").trim()
                        if (rest.startsWith("&")) rest = rest.substringAfter(' ', "").trim()
                        if (rest.startsWith("{")) {
                            groupName = flowField(rest, "name")
                            groupType = flowField(rest, "type") ?: ""
                            Regex("""proxies\s*:\s*\[([^\]]*)]""")
                                .find(rest)?.groupValues?.get(1)
                                ?.let { addMemberList(it, groupMembers) }
                            Regex("""use\s*:\s*\[([^\]]*)]""")
                                .find(rest)?.groupValues?.get(1)
                                ?.let { addMemberList(it, groupUse) }
                        } else {
                            groupName = cleanYamlScalar(rest.substringAfter(':'))
                        }
                    }
                    line.startsWith("-") && (inGroupMembers || inGroupUse) -> {
                        // 无缩进列表：成员与分组同缩进也认；但 "- name:" 是新分组
                        if (isGroupItem) {
                            flushGroup()
                            var rest = line.removePrefix("-").trim()
                            if (rest.startsWith("&")) {
                                rest = rest.substringAfter(' ', "").trim()
                            }
                            groupName = if (rest.startsWith("{")) {
                                groupType = flowField(rest, "type") ?: ""
                                flowField(rest, "name")
                            } else {
                                cleanYamlScalar(rest.substringAfter(':'))
                            }
                        } else {
                            val member = cleanYamlScalar(line.removePrefix("-"))
                            if (member.isNotEmpty()) {
                                if (inGroupUse) groupUse.add(member)
                                else groupMembers.add(member)
                            }
                        }
                    }
                    line.startsWith("name:") && groupName == null -> {
                        groupName = cleanYamlScalar(line.removePrefix("name:"))
                        inGroupMembers = false
                        inGroupUse = false
                    }
                    line.startsWith("type:") -> {
                        groupType = cleanYamlScalar(line.removePrefix("type:"))
                        inGroupMembers = false
                        inGroupUse = false
                    }
                    line.startsWith("proxies:") -> {
                        val rest = line.removePrefix("proxies:").trim()
                        if (rest.startsWith("[")) {
                            addMemberList(rest, groupMembers)
                            inGroupMembers = false
                        } else {
                            inGroupMembers = true
                        }
                        inGroupUse = false
                    }
                    line.startsWith("use:") -> {
                        val rest = line.removePrefix("use:").trim()
                        if (rest.startsWith("[")) {
                            addMemberList(rest, groupUse)
                            inGroupUse = false
                        } else {
                            inGroupUse = true
                        }
                        inGroupMembers = false
                    }
                    line.contains(':') -> {
                        inGroupMembers = false
                        inGroupUse = false
                    }
                }
            }

            "proxy-providers" -> {
                out.sawProxyProviders = true
                // inline provider 的 payload 节点也抠
                if (line.contains('{')) collectFlowProxies(line, out.proxyTypes)
            }
        }
    }
    flushGroup()
    return out
}

/** 读 profile 目录 providers/ 下全部缓存文件里的节点（hash 文件名也认）。 */
private fun collectProviderCache(profileDir: File, into: MutableMap<String, String>) {
    val dir = profileDir.resolve("providers")
    if (!dir.isDirectory) return
    dir.walkTopDown()
        .filter { it.isFile && it.length() in 1..(8 * 1024 * 1024) }
        .take(64)
        .forEach { file ->
            try {
                val text = file.readText()
                // 规则 provider 文件没有 proxies/name 节点结构，解析自然为空
                val parsed = parseYamlText(text, providerPayload = !text.contains("proxies:"))
                parsed.proxyTypes.forEach { (n, t) ->
                    if (n !in into || into[n].isNullOrEmpty()) into[n] = t
                }
            } catch (e: Exception) {
                // 单个缓存坏不影响其他
            }
        }
}

fun parseOfflineProxiesDetailed(file: File): OfflineParseResult {
    if (!file.isFile) {
        return OfflineParseResult(
            null,
            "配置还没下载下来（本地没有配置文件），先去配置页点更新订阅，更新成功再来看节点"
        )
    }
    val text = try {
        file.readText()
    } catch (e: Exception) {
        return OfflineParseResult(null, "配置文件读不出来，先去配置页更新订阅再试")
    }
    if (text.isBlank()) {
        return OfflineParseResult(
            null,
            "配置文件是空的，订阅还没更新成功，先去配置页点更新订阅（更新时先关掉其他 VPN）"
        )
    }

    val raw = try {
        parseYamlText(text)
    } catch (e: Exception) {
        return OfflineParseResult(null, "配置格式看不懂，先去配置页更新订阅，仍不行截图发我")
    }

    val proxyTypes = LinkedHashMap(raw.proxyTypes)
    // 节点在 proxy-providers 缓存里时补齐
    collectProviderCache(file.parentFile ?: File("."), proxyTypes)

    // 分组 use: provider 展开：缓存里有节点就把没进分组的补进对应组
    var groups: List<OfflineGroup> = raw.groups
    if (raw.groupUses.isNotEmpty() && proxyTypes.isNotEmpty()) {
        val usedNames = raw.groupUses.map { it.first }.toSet()
        groups = groups.map { group ->
            if (group.name in usedNames) {
                val extra = proxyTypes.keys.filter { it !in group.members }
                group.copy(members = group.members + extra)
            } else group
        }
    }

    // 兜底：节点只出现在分组名单里（provider 未缓存）也显示名字
    val groupNames = groups.map { it.name }.toSet()
    for (group in groups) {
        for (member in group.members) {
            if (member !in proxyTypes && member !in groupNames &&
                member != "DIRECT" && member != "REJECT"
            ) {
                proxyTypes[member] = ""
            }
        }
    }

    if (proxyTypes.isEmpty() && groups.all { it.members.isEmpty() }) {
        val reason = if (raw.sawProxyProviders) {
            "这个订阅的节点在云端分组里，本地还没缓存。先点连接启动一次（或去配置页更新订阅），节点缓存下来后不启动也能看"
        } else {
            "配置里没找到节点，可能订阅还没更新成功或格式不支持。先去配置页更新订阅，仍看不到截图发我"
        }
        return OfflineParseResult(null, reason)
    }

    val finalGroups = if (groups.isEmpty()) {
        listOf(OfflineGroup("全部节点", "select", proxyTypes.keys.toList()))
    } else {
        groups
    }
    return OfflineParseResult(
        OfflineProxies(finalGroups, proxyTypes, proxyTypes.size),
        null
    )
}

fun parseOfflineProxies(file: File): OfflineProxies? =
    parseOfflineProxiesDetailed(file).data
