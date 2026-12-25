package com.github.kr328.clash.util

import java.io.File

/**
 * 离线解析当前配置，只取节点名/类型和分组结构。
 * 绝不读取或保存服务器地址、端口、密码、UUID 等凭据字段。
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

private fun cleanYamlScalar(raw: String): String {
    var v = raw.trim().trimEnd(',')
    // 去掉行尾注释（引号内的 # 不处理，节点名极少包含）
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
    val regex = Regex("""(?:^|[{,]\s*)""" + field + """\s*:\s*("[^"]*"|'[^']*'|[^,}]+)""")
    return regex.find(line)?.groupValues?.get(1)?.let { cleanYamlScalar(it) }
}

fun parseOfflineProxies(file: File): OfflineProxies? {
    if (!file.isFile) return null

    val proxyTypes = linkedMapOf<String, String>()
    val groups = mutableListOf<OfflineGroup>()

    var section = ""
    var currentProxy: String? = null
    var groupName: String? = null
    var groupType = ""
    var groupMembers = mutableListOf<String>()
    var inGroupMembers = false

    fun flushGroup() {
        val name = groupName ?: return
        groups.add(OfflineGroup(name, groupType, groupMembers.toList()))
        groupName = null
        groupType = ""
        groupMembers = mutableListOf()
        inGroupMembers = false
    }

    try {
        file.bufferedReader().useLines { lines ->
            for (rawLine in lines) {
                if (rawLine.isBlank() || rawLine.trimStart().startsWith("#")) continue
                val indent = rawLine.length - rawLine.trimStart().length
                val line = rawLine.trim()

                if (indent == 0 && !line.startsWith("-")) {
                    flushGroup()
                    currentProxy = null
                    section = line.substringBefore(':').trim()
                    continue
                }

                when (section) {
                    "proxies" -> {
                        if (line.startsWith("-")) {
                            val rest = line.removePrefix("-").trim()
                            val name = when {
                                rest.startsWith("{") -> flowField(rest, "name")
                                rest.startsWith("name:") -> cleanYamlScalar(rest.removePrefix("name:"))
                                else -> null
                            }
                            currentProxy = name
                            if (name != null) {
                                val type = if (rest.startsWith("{")) flowField(rest, "type") else null
                                proxyTypes[name] = type ?: proxyTypes[name] ?: ""
                            }
                        } else if (line.startsWith("name:")) {
                            val name = cleanYamlScalar(line.removePrefix("name:"))
                            currentProxy = name
                            if (name !in proxyTypes) proxyTypes[name] = ""
                        } else if (line.startsWith("type:") && currentProxy != null) {
                            proxyTypes[currentProxy!!] =
                                cleanYamlScalar(line.removePrefix("type:"))
                        }
                        // server/port/password/uuid 等字段一律不读不存
                    }

                    "proxy-groups" -> {
                        if (line.startsWith("-") && indent <= 2) {
                            flushGroup()
                            val rest = line.removePrefix("-").trim()
                            when {
                                rest.startsWith("{") -> {
                                    groupName = flowField(rest, "name")
                                    groupType = flowField(rest, "type") ?: ""
                                    val members = Regex("""proxies\s*:\s*\[([^\]]*)]""")
                                        .find(rest)?.groupValues?.get(1)
                                    if (members != null) {
                                        groupMembers.addAll(
                                            members.split(',').map { cleanYamlScalar(it) }
                                                .filter { it.isNotEmpty() }
                                        )
                                    }
                                }
                                rest.startsWith("name:") ->
                                    groupName = cleanYamlScalar(rest.removePrefix("name:"))
                            }
                            inGroupMembers = false
                        } else if (line.startsWith("-") && inGroupMembers) {
                            val member = cleanYamlScalar(line.removePrefix("-"))
                            if (member.isNotEmpty()) groupMembers.add(member)
                        } else if (line.startsWith("name:") && groupName == null) {
                            groupName = cleanYamlScalar(line.removePrefix("name:"))
                            inGroupMembers = false
                        } else if (line.startsWith("type:")) {
                            groupType = cleanYamlScalar(line.removePrefix("type:"))
                            inGroupMembers = false
                        } else if (line.startsWith("proxies:")) {
                            val rest = line.removePrefix("proxies:").trim()
                            if (rest.startsWith("[")) {
                                groupMembers.addAll(
                                    rest.trim('[', ']').split(',')
                                        .map { cleanYamlScalar(it) }
                                        .filter { it.isNotEmpty() }
                                )
                                inGroupMembers = false
                            } else {
                                inGroupMembers = true
                            }
                        } else if (line.contains(':')) {
                            inGroupMembers = false
                        }
                    }
                }
            }
        }
        flushGroup()
    } catch (e: Exception) {
        return null
    }

    if (groups.isEmpty() && proxyTypes.isEmpty()) return null

    // 没有分组时把全部节点放进一个只读组，至少能看
    val finalGroups = if (groups.isEmpty()) {
        listOf(OfflineGroup("全部节点", "select", proxyTypes.keys.toList()))
    } else {
        groups
    }

    return OfflineProxies(finalGroups, proxyTypes, proxyTypes.size)
}
