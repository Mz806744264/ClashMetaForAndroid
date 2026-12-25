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
    /** 结构诊断：只含文件名/大小/顶层键名，绝不含值。读不到时供复制发小吉。 */
    val diagnostic: String? = null,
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
    val providerPaths = mutableListOf<String>()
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
        val rawLine = rawLine0.trimStart('\uFEFF').replace("\t", "  ")
        if (rawLine.isBlank() || rawLine.trimStart().startsWith("#")) continue
        out.sawAnyContent = true
        val indent = rawLine.length - rawLine.trimStart().length
        val line = rawLine.trim()

        // 顶层键（无缩进、非列表项）
        if (indent == 0 && !line.startsWith("-") && line.contains(':')) {
            flushGroup()
            currentProxy = null
            section = cleanYamlScalar(line.substringBefore(':'))
            if (section == "payload") section = "proxies"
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
                    line.startsWith("name:") || line.startsWith("\"name\":") ||
                        line.startsWith("'name':") -> {
                        val name = cleanYamlScalar(line.substringAfter(':'))
                        currentProxy = name
                        if (name.isNotEmpty()) {
                            out.proxyTypes[name] =
                                pendingType ?: out.proxyTypes[name] ?: ""
                        }
                        pendingType = null
                    }
                    (line.startsWith("type:") || line.startsWith("\"type\":") ||
                        line.startsWith("'type':")) && currentProxy != null -> {
                        out.proxyTypes[currentProxy!!] =
                            cleanYamlScalar(line.substringAfter(':'))
                    }
                    line.startsWith("payload:") -> {
                        val rest = line.removePrefix("payload:").trim()
                        if (rest.contains('{')) collectFlowProxies(rest, out.proxyTypes)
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
                if (line.startsWith("path:")) {
                    val v = cleanYamlScalar(line.removePrefix("path:"))
                    if (v.isNotEmpty()) out.providerPaths.add(v)
                }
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
    // 主配置本身是 base64/URI 列表订阅时直接抠
    collectUriNodes(text, proxyTypes)
    collectBase64Nodes(text, proxyTypes)
    // 节点在 proxy-providers 缓存里时补齐
    collectProviderCache(file.parentFile ?: File("."), proxyTypes)

    // 深扫描兜底：常规解析为空时递归扫整个 profile/processing/pending/clash 目录
    var scanned: List<ScannedFile> = emptyList()
    val deepGroups = mutableListOf<OfflineGroup>()
    if (proxyTypes.isEmpty()) {
        scanned = try {
            deepScan(file, proxyTypes, deepGroups)
        } catch (e: Exception) {
            emptyList()
        }
    }

    // 分组 use: provider 展开：缓存里有节点就把没进分组的补进对应组
    var groups: List<OfflineGroup> = if (raw.groups.isNotEmpty()) raw.groups else deepGroups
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
        val diag = if (scanned.isEmpty()) {
            try {
                buildDiagnostic(deepScan(file, LinkedHashMap(), mutableListOf()))
            } catch (e: Exception) {
                null
            }
        } else buildDiagnostic(scanned)
        return OfflineParseResult(null, reason, diag)
    }

    val dedupGroups = groups.map { it.copy(members = it.members.distinct()) }
    val finalGroups = if (dedupGroups.isEmpty()) {
        listOf(OfflineGroup("全部节点", "select", proxyTypes.keys.toList()))
    } else {
        dedupGroups
    }
    return OfflineParseResult(
        OfflineProxies(finalGroups, proxyTypes, proxyTypes.size),
        null
    )
}

fun parseOfflineProxies(file: File): OfflineProxies? =
    parseOfflineProxiesDetailed(file).data

/** URI 列表（ss:// vmess:// 等）抠节点名：#片段或 vmess 的 ps 字段，不存地址凭据。 */
private fun collectUriNodes(text: String, into: MutableMap<String, String>) {
    val schemes = listOf("ss", "ssr", "vmess", "vless", "trojan", "hysteria2", "hy2", "tuic", "socks5", "http")
    for (raw in text.lineSequence()) {
        val line = raw.trim()
        val scheme = schemes.firstOrNull { line.startsWith("$it://") } ?: continue
        var name: String? = null
        if (scheme == "vmess") {
            try {
                val b64 = line.removePrefix("vmess://").substringBefore('#')
                val json = String(java.util.Base64.getMimeDecoder().decode(b64))
                name = Regex(""""ps"\s*:\s*"([^"]*)"""").find(json)?.groupValues?.get(1)
            } catch (e: Exception) {
            }
        }
        if (name.isNullOrEmpty() && line.contains('#')) {
            name = try {
                java.net.URLDecoder.decode(line.substringAfterLast('#'), "UTF-8")
            } catch (e: Exception) {
                line.substringAfterLast('#')
            }
        }
        if (!name.isNullOrEmpty()) into[name] = scheme
    }
}

/** 整段 base64 订阅解码后递归抠节点（URI 列表或 YAML）。 */
private fun collectBase64Nodes(text: String, into: MutableMap<String, String>) {
    val compact = text.replace(Regex("\\s"), "")
    if (compact.length < 40 || !compact.matches(Regex("[A-Za-z0-9+/=_-]+"))) return
    val decoded = try {
        String(java.util.Base64.getMimeDecoder().decode(compact))
    } catch (e: Exception) {
        return
    }
    if (decoded.contains("://")) collectUriNodes(decoded, into)
    if (decoded.contains("proxies") || decoded.contains("payload")) {
        parseYamlText(decoded).proxyTypes.forEach { (n, t) ->
            if (n !in into || into[n].isNullOrEmpty()) into[n] = t
        }
    }
}

/** 通用兜底：任意位置的 - name:/type: 块与流式对象（锚点/合并键写法）。 */
private fun collectGenericItems(text: String, into: MutableMap<String, String>) {
    collectFlowProxies(text.replace("\t", "  "), into)
    var pendingName: String? = null
    var pendingType: String? = null
    fun flush() {
        val n = pendingName
        if (!n.isNullOrEmpty() && pendingType != null &&
            pendingType !in listOf("select", "url-test", "fallback", "load-balance", "relay")
        ) {
            if (n !in into || into[n].isNullOrEmpty()) into[n] = pendingType!!
        }
        pendingName = null
        pendingType = null
    }
    for (raw in text.lineSequence()) {
        val line = raw.replace("\t", "  ").trim()
        when {
            line.startsWith("- ") || line == "-" -> {
                flush()
                val rest = line.removePrefix("-").trim()
                    .let { if (it.startsWith("&")) it.substringAfter(' ', "") else it }
                if (rest.startsWith("name:") || rest.startsWith("\"name\":")) {
                    pendingName = cleanYamlScalar(rest.substringAfter(':'))
                } else if (rest.startsWith("type:")) {
                    pendingType = cleanYamlScalar(rest.substringAfter(':'))
                }
            }
            line.startsWith("name:") || line.startsWith("\"name\":") -> {
                if (pendingName == null) pendingName = cleanYamlScalar(line.substringAfter(':'))
            }
            line.startsWith("type:") || line.startsWith("\"type\":") -> {
                if (pendingType == null) pendingType = cleanYamlScalar(line.substringAfter(':'))
            }
        }
    }
    flush()
}

private data class ScannedFile(val file: File, val topKeys: List<String>, val nodes: Int)

/** 顶层键名（只键名不值）供诊断。 */
private fun topLevelKeys(text: String): List<String> {
    val keys = mutableListOf<String>()
    for (raw in text.lineSequence().take(400)) {
        val line = raw.replace("\t", "  ")
        if (line.isBlank() || line.startsWith(" ") || line.startsWith("-") ||
            line.trimStart().startsWith("#")
        ) continue
        val key = cleanYamlScalar(line.substringBefore(':'))
        if (key.isNotEmpty() && key.length <= 40 && !key.contains("://") &&
            !key.contains(' ') && key !in keys
        ) keys.add(key)
        if (keys.size >= 20) break
    }
    return keys
}

/**
 * 递归深扫描：profile 目录全部文件 + processing/pending/clash 工作目录，
 * 任何文本文件含节点段都解析。限 128 文件、单文件 8MB 防卡。
 */
private fun deepScan(
    configFile: File,
    into: MutableMap<String, String>,
    groupsOut: MutableList<OfflineGroup>,
): List<ScannedFile> {
    val profileDir = configFile.parentFile ?: File(".")
    val roots = scanRoots(configFile)
    val scanned = mutableListOf<ScannedFile>()
    var budget = 128
    for (root in roots) {
        if (!root.isDirectory || budget <= 0) continue
        val files = try {
            root.walkTopDown().filter { f ->
                f.isFile && f.extension.lowercase() in
                    listOf("", "yaml", "yml", "json", "txt", "conf", "list")
            }.toList()
        } catch (e: Exception) {
            emptyList()
        }
        for (f in files.sortedByDescending { it.length() }) {
            if (budget <= 0) break
            if (f.length() !in 1..(8 * 1024 * 1024)) continue
            budget--
            val text = try {
                f.readText()
            } catch (e: Exception) {
                continue
            }
            if (text.contains('\u0000')) continue // 二进制跳过
            val before = into.size
            val parsed = parseYamlText(text, providerPayload = !text.contains("proxies:") &&
                !text.contains("proxy-groups:"))
            parsed.proxyTypes.forEach { (n, t) ->
                if (n !in into || into[n].isNullOrEmpty()) into[n] = t
            }
            for (g in parsed.groups) {
                if (groupsOut.none { it.name == g.name }) groupsOut.add(g)
            }
            // provider path 指向的文件（相对/绝对/子目录）
            for (path in parsed.providerPaths) {
                val target = if (path.startsWith("/")) File(path)
                else profileDir.resolve(path.removePrefix("./"))
                if (target.isFile && target.length() in 1..(8 * 1024 * 1024)) {
                    try {
                        val t = target.readText()
                        parseYamlText(t, providerPayload = !t.contains("proxies:"))
                            .proxyTypes.forEach { (n, ty) ->
                                if (n !in into || into[n].isNullOrEmpty()) into[n] = ty
                            }
                        collectUriNodes(t, into)
                        collectBase64Nodes(t, into)
                    } catch (e: Exception) {
                    }
                }
            }
            collectUriNodes(text, into)
            collectBase64Nodes(text, into)
            if (into.size == before) collectGenericItems(text, into)
            scanned.add(ScannedFile(f, topLevelKeys(text), into.size - before))
        }
    }
    return scanned
}

private fun buildDiagnostic(scanned: List<ScannedFile>): String {
    val sb = StringBuilder()
    sb.appendLine("小吉加速节点诊断（只有文件名/大小/键名，无订阅和密码）")
    sb.appendLine("扫了 ${scanned.size} 个文件：")
    for (s in scanned.take(40)) {
        sb.appendLine("- ${s.file.name} ${s.file.length()}B 键:${s.topKeys.joinToString(",")} 节点+${s.nodes}")
    }
    if (scanned.size > 40) sb.appendLine("…还有 ${scanned.size - 40} 个文件")
    return sb.toString().trim()
}

/** 深扫描根目录：与节点列表同一套（profile + processing/pending/clash）。 */
private fun scanRoots(configFile: File): List<File> {
    val profileDir = configFile.parentFile ?: File(".")
    // 配置直接放在系统临时目录时不深扫，避免扫到无关文件
    if (profileDir.absolutePath == File(System.getProperty("java.io.tmpdir") ?: "").absolutePath) {
        return emptyList()
    }
    val roots = mutableListOf(profileDir)
    val filesDir = profileDir.parentFile?.parentFile
    if (filesDir != null && profileDir.parentFile?.name == "imported") {
        roots.add(filesDir.resolve("processing"))
        roots.add(filesDir.resolve("pending").resolve(profileDir.name))
        roots.add(filesDir.resolve("clash"))
    }
    return roots
}

/** 从任意文本抠节点名 -> 服务器地址（块式/流式/payload/URI/base64）。仅内存使用，不落盘不显示。 */
private fun collectServersFromText(text: String, into: MutableMap<String, String>) {
    // 流式对象 {name: ..., server: ...}
    var depth = 0
    var start = -1
    for (i in text.indices) {
        when (text[i]) {
            '{' -> { if (depth == 0) start = i; depth++ }
            '}' -> {
                depth--
                if (depth == 0 && start >= 0) {
                    val obj = text.substring(start, i + 1)
                    val name = flowField(obj, "name")
                    val server = flowField(obj, "server")
                    if (!name.isNullOrEmpty() && !server.isNullOrEmpty() && name !in into) {
                        into[name] = server
                    }
                    start = -1
                }
            }
        }
    }
    // 块式列表项：- name: / server: 任意顺序，payload 段同样适用
    var curName: String? = null
    var curServer: String? = null
    fun flush() {
        val n = curName; val s = curServer
        if (!n.isNullOrEmpty() && !s.isNullOrEmpty() && n !in into) into[n] = s
        curName = null; curServer = null
    }
    fun fieldOf(line: String, field: String): String? {
        val prefixes = listOf("$field:", "\"$field\":", "'$field':")
        val hit = prefixes.firstOrNull { line.startsWith(it) } ?: return null
        return cleanYamlScalar(line.substring(hit.length))
    }
    for (raw0 in text.lineSequence()) {
        val raw = raw0.trimStart('\uFEFF').replace("\t", "  ")
        val line = raw.trim()
        if (line.isEmpty() || line.startsWith("#")) continue
        val indent = raw.length - raw.trimStart().length
        if (indent == 0 && !line.startsWith("-") && line.contains(':')) { flush(); continue }
        if (line.startsWith("-")) {
            flush()
            var rest = line.removePrefix("-").trim()
            if (rest.startsWith("&")) rest = rest.substringAfter(' ', "").trim()
            fieldOf(rest, "name")?.let { curName = it }
            fieldOf(rest, "server")?.let { curServer = it }
            continue
        }
        fieldOf(line, "name")?.let { if (curName == null) curName = it }
        fieldOf(line, "server")?.let { if (curServer == null) curServer = it }
    }
    flush()
    // URI 列表：抠 host（内部使用）
    val schemes = listOf("ss", "ssr", "vmess", "vless", "trojan", "hysteria2", "hy2", "tuic", "socks5")
    for (raw in text.lineSequence()) {
        val line = raw.trim()
        val scheme = schemes.firstOrNull { line.startsWith("$it://") } ?: continue
        var name: String? = null
        var host: String? = null
        if (scheme == "vmess") {
            try {
                val b64 = line.removePrefix("vmess://").substringBefore('#')
                val json = String(java.util.Base64.getMimeDecoder().decode(b64))
                name = Regex("\"ps\"\\s*:\\s*\"([^\"]*)\"").find(json)?.groupValues?.get(1)
                host = Regex("\"add\"\\s*:\\s*\"([^\"]*)\"").find(json)?.groupValues?.get(1)
            } catch (e: Exception) {
            }
        }
        if (host.isNullOrEmpty()) {
            val authority = line.substringAfter("://").substringBefore('/')
                .substringBefore('?').substringBefore('#').substringAfterLast('@')
            host = if (authority.startsWith("[")) {
                authority.substringAfter('[').substringBefore(']')
            } else authority.substringBefore(':')
        }
        if (name.isNullOrEmpty() && line.contains('#')) {
            name = try {
                java.net.URLDecoder.decode(line.substringAfterLast('#'), "UTF-8")
            } catch (e: Exception) {
                line.substringAfterLast('#')
            }
        }
        if (!name.isNullOrEmpty() && !host.isNullOrEmpty() && name !in into) into[name] = host
    }
    // 整段 base64 订阅解码递归
    val compact = text.replace(Regex("\\s"), "")
    if (compact.length >= 40 && compact.matches(Regex("[A-Za-z0-9+/=_-]+"))) {
        try {
            val decoded = String(java.util.Base64.getMimeDecoder().decode(compact))
            if (decoded != text) collectServersFromText(decoded, into)
        } catch (e: Exception) {
        }
    }
}

/**
 * 干净度专用：与节点列表共用同一深扫范围抠服务器地址。
 * 节点在 provider 缓存/payload/URI 里时也能读到，不再只认 config.yaml 的 proxies 段。
 * 返回值仅供手动检测时内存使用，绝不落盘/进日志/显示。
 */
fun parseNodeServersDeep(configFile: File): Map<String, String> {
    val into = linkedMapOf<String, String>()
    val profileDir = configFile.parentFile ?: File(".")
    val files = mutableListOf<File>()
    if (configFile.isFile) files.add(configFile)
    var budget = 128
    for (rootDir in scanRoots(configFile)) {
        if (!rootDir.isDirectory) continue
        try {
            rootDir.walkTopDown().filter { f ->
                f.isFile && f.extension.lowercase() in
                    listOf("", "yaml", "yml", "json", "txt", "conf", "list")
            }.sortedByDescending { it.length() }.forEach { f ->
                if (f.absolutePath != configFile.absolutePath) files.add(f)
            }
        } catch (e: Exception) {
        }
    }
    for (f in files) {
        if (budget <= 0) break
        if (f.length() !in 1..(8 * 1024 * 1024)) continue
        budget--
        val text = try { f.readText() } catch (e: Exception) { continue }
        if (text.contains('\u0000')) continue
        collectServersFromText(text, into)
        // provider path 指向的文件
        for (path in parseYamlText(text).providerPaths) {
            val target = if (path.startsWith("/")) File(path)
            else profileDir.resolve(path.removePrefix("./"))
            if (target.isFile && target.length() in 1..(8 * 1024 * 1024)) {
                try { collectServersFromText(target.readText(), into) } catch (e: Exception) {
                }
            }
        }
    }
    return into
}
