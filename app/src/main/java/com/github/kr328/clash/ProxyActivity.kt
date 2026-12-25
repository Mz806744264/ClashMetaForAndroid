package com.github.kr328.clash

import com.github.kr328.clash.common.util.intent
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.core.model.Proxy
import com.github.kr328.clash.design.ProxyDesign
import com.github.kr328.clash.design.model.ProxyState
import com.github.kr328.clash.design.model.Region
import com.github.kr328.clash.design.ui.ToastDuration
import com.github.kr328.clash.service.data.Selection
import com.github.kr328.clash.service.data.SelectionDao
import com.github.kr328.clash.service.model.Profile
import com.github.kr328.clash.service.util.importedDir
import com.github.kr328.clash.util.V2Store
import com.github.kr328.clash.util.fetchCleanliness
import com.github.kr328.clash.util.parseNodeServersDeep
import com.github.kr328.clash.util.parseOfflineProxies
import com.github.kr328.clash.util.parseOfflineProxiesDetailed
import com.github.kr328.clash.util.smartScore
import com.github.kr328.clash.util.withClash
import com.github.kr328.clash.util.withProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.UUID

class ProxyActivity : BaseActivity<ProxyDesign>() {
    companion object {
        private const val ALL_PROFILES_TAB = "全部订阅"
        private const val ALL_PROFILES_FILTER = "全部配置"
        private const val SEP = "\u0001"
    }

    override suspend fun main() {
        val offline = !clashRunning
        val allProfiles = try {
            withProfile { queryAll() }
        } catch (e: Exception) {
            emptyList()
        }
        val activeProfile = allProfiles.firstOrNull { it.active }
            ?: if (offline) withProfile { queryActive() } else null

        // 聚合所有已保存配置的节点（后台解析，只取名称/类型/分组，坏配置跳过）
        val badProfiles = mutableListOf<String>()
        val aggregate = withContext(Dispatchers.IO) {
            val entries = mutableListOf<Proxy>()
            for (profile in allProfiles.filter { it.imported }) {
                val data = parseOfflineProxies(
                    importedDir.resolve(profile.uuid.toString()).resolve("config.yaml")
                )
                if (data == null) {
                    badProfiles.add(profile.name)
                    continue
                }
                val selectorGroups = data.groups.filter {
                    it.type.equals("select", ignoreCase = true)
                }
                val useGroups = selectorGroups.ifEmpty { data.groups }
                for (group in useGroups) {
                    for (member in group.members) {
                        val type = data.proxyTypes[member]
                            ?: if (member in listOf("DIRECT", "REJECT")) "内置" else "分组"
                        entries.add(
                            Proxy(
                                name = listOf(profile.uuid.toString(), group.name, member)
                                    .joinToString(SEP),
                                title = "${profile.name} · $member",
                                subtitle = "${group.name} · $type",
                                type = type,
                                delay = 0,
                                isGroup = false
                            )
                        )
                    }
                }
            }
            // 同一节点在多个分组出现只留一条（配置+节点名+类型去重）
            entries.distinctBy { entry ->
                val parts = entry.name.split(SEP)
                Triple(parts.getOrElse(0) { "" }, parts.getOrElse(2) { entry.name }, entry.type)
            }
        }
        val profileNameByUuid = allProfiles.associate { it.uuid.toString() to it.name }

        val offlineData = if (offline && activeProfile != null) {
            withContext(Dispatchers.IO) {
                parseOfflineProxies(
                    importedDir.resolve(activeProfile.uuid.toString()).resolve("config.yaml")
                )
            }
        } else null
        val savedSelections = if (offline && activeProfile != null) {
            withContext(Dispatchers.IO) {
                try {
                    SelectionDao().querySelections(activeProfile.uuid)
                        .associate { it.proxy to it.selected }
                } catch (e: Exception) {
                    emptyMap()
                }
            }
        } else emptyMap()

        val mode = if (offline) null
        else withClash { queryOverride(Clash.OverrideSlot.Session).mode }
        val baseNames = if (offline) {
            offlineData?.groups?.map { it.name } ?: emptyList()
        } else {
            val names0 = withClash { queryProxyGroupNames(uiStore.proxyExcludeNotSelectable) }
            // 运行中优先内核接口；排除不可选后为空则放宽再查，不让页面空白
            if (names0.isEmpty() && uiStore.proxyExcludeNotSelectable) {
                withClash { queryProxyGroupNames(false) }
            } else names0
        }
        val names = if (aggregate.isNotEmpty()) listOf(ALL_PROFILES_TAB) + baseNames else baseNames
        val offset = names.size - baseNames.size
        val states = List(names.size) { idx ->
            ProxyState(savedSelections[names[idx]] ?: "?")
        }
        // 聚合页当前选中标记：离线时按已保存选择定位
        if (offset > 0 && activeProfile != null && savedSelections.isNotEmpty()) {
            val current = aggregate.firstOrNull { entry ->
                val parts = entry.name.split(SEP)
                parts.size == 3 && parts[0] == activeProfile.uuid.toString() &&
                    savedSelections[parts[1]] == parts[2]
            }
            if (current != null) states[0].now = current.name
        }
        val unorderedStates = names.indices.map { names[it] to states[it] }.toMap()
        val reloadLock = Semaphore(10)
        var regionFilter = uiStore.proxyRegionFilter
        var profileFilter = ALL_PROFILES_FILTER
        val fullProxies = arrayOfNulls<List<Proxy>>(names.size)
        val selectableFlags = BooleanArray(names.size)

        fun profileOf(proxy: Proxy, index: Int): String {
            return if (offset > 0 && index == 0) {
                profileNameByUuid[proxy.name.substringBefore(SEP)] ?: ""
            } else {
                activeProfile?.name ?: ""
            }
        }

        fun visible(proxy: Proxy, index: Int): Boolean {
            val regionOk = Region.matches(proxy.title, regionFilter) ||
                Region.matches(proxy.name, regionFilter)
            // 配置筛选只作用于聚合页；分组页与地区计数同源，不被配置筛选筛空
            val profileOk = profileFilter == ALL_PROFILES_FILTER ||
                !(offset > 0 && index == 0) ||
                profileOf(proxy, index) == profileFilter
            return regionOk && profileOk
        }


        val v2 = V2Store(this)
        var aggregateDelays: Map<String, Int> = emptyMap()

        // 节点行装饰：收藏星标置顶 + 干净度标签（只读本地缓存，零联网）
        fun decorate(list: List<Proxy>, index: Int): List<Proxy> {
            val fav = v2.favorites()
            val cache = v2.cleanCache()
            fun nodeName(proxy: Proxy): String =
                if (offset > 0 && index == 0)
                    proxy.name.split(SEP).getOrElse(2) { proxy.name }
                else proxy.name
            // 当前节点：运行中取各分组 now（聚合页跨组标记），离线取已保存选择
            val currentNodes = states.map { it.now }
                .filter { it.isNotEmpty() && it != "?" }.toSet()
            fun isCurrent(proxy: Proxy): Boolean {
                val node = nodeName(proxy)
                return if (offset > 0 && index == 0) node in currentNodes
                else proxy.name == states.getOrNull(index)?.now || node in currentNodes
            }
            val decorated = list.map { proxy ->
                val node = nodeName(proxy)
                val clean = cache[node]
                val delay = if (offset > 0 && index == 0)
                    aggregateDelays[node] ?: proxy.delay else proxy.delay
                val current = isCurrent(proxy)
                val marker = when {
                    current && !offline -> "● 使用中 · "
                    current -> "○ 已选 · "
                    else -> ""
                }
                val delayText = when {
                    delay in 1..10_000 -> " · 延迟 ${delay}ms"
                    current && !offline -> " · 延迟未测"
                    else -> ""
                }
                proxy.copy(
                    title = marker + (if (node in fav) "★ " else "") + proxy.title,
                    // 副标题只留类型+干净度+延迟，避免长分组名把标记截掉
                    subtitle = proxy.type + " · " +
                        (clean?.label() ?: "干净度未检测") + delayText,
                    delay = delay
                )
            }
            return decorated.sortedWith(
                compareByDescending<Proxy> { isCurrent(it) }
                    .thenByDescending { nodeName(it) in fav }
                    .thenBy { if (it.delay > 0) it.delay else Int.MAX_VALUE }
            )
        }

        val design = ProxyDesign(this, mode, names, uiStore)
        setContentDesign(design)

        if (offline) {
            val total = aggregate.map { it.title }.toSet().size
            val offlineTotal = offlineData?.proxyTypes?.size ?: 0
            if (total == 0 && offlineTotal == 0) {
                var diagnostic: String? = null
                val reason = withContext(Dispatchers.IO) {
                    val target = activeProfile
                        ?: allProfiles.firstOrNull { it.imported }
                    if (target == null) {
                        "还没有导入订阅，先回首页去配置页导入订阅，再来看节点"
                    } else {
                        val result = parseOfflineProxiesDetailed(
                            importedDir.resolve(target.uuid.toString())
                                .resolve("config.yaml")
                        )
                        diagnostic = result.diagnostic
                        result.reason ?: "节点没读到，先去配置页更新订阅再试"
                    }
                }
                val diag = diagnostic
                design.showOfflineBanner(
                    "没看到节点：$reason" +
                        if (diag != null) "\n点这条横幅复制结构诊断，发给小吉排查（无订阅密码）" else ""
                ) {
                    if (diag != null) {
                        val cm = getSystemService(android.content.ClipboardManager::class.java)
                        cm?.setPrimaryClip(
                            android.content.ClipData.newPlainText("节点诊断", diag)
                        )
                        launch {
                            design.showToast("诊断已复制，粘贴发给小吉", ToastDuration.Long)
                        }
                    }
                }
                design.showToast("没看到节点：$reason", ToastDuration.Long)
            } else {
                design.showOfflineBanner(
                    "未启动，仅查看和选节点，点选已保存、启动后生效；测速需启动后" +
                        if (total > 0) " · 全部配置共 $total 个节点" else ""
                )
            }
        }
        if (badProfiles.isNotEmpty()) {
            design.showToast(
                "这些配置读不到节点，已跳过：${badProfiles.joinToString("、")}",
                ToastDuration.Long
            )
        }

        suspend fun refreshChips() {
            val nodeNames = aggregate.map { it.title.substringAfter(" · ") }.toSet()
                .ifEmpty {
                    fullProxies.filterNotNull()
                        .flatMap { list -> list.map { it.name } }.toSet()
                }
            if (nodeNames.isNotEmpty()) {
                design.setRegionFilter(Region.counts(nodeNames), regionFilter)
            }
            if (allProfiles.isNotEmpty()) {
                val counts = mutableListOf<Pair<String, Int>>()
                counts.add(ALL_PROFILES_FILTER to aggregate.size)
                for (profile in allProfiles.filter { it.imported }) {
                    val count = aggregate.count {
                        it.name.substringBefore(SEP) == profile.uuid.toString()
                    }
                    counts.add(profile.name to count)
                }
                design.setProfileFilter(counts, profileFilter)
            }
        }
        refreshChips()
        design.setActions()

        design.requests.send(ProxyDesign.Request.ReloadAll)

        // 自动换：仅代理页打开且运行中，每 60 秒健康检查，当前节点连续失败 2 次换同地区最快，冷却 5 分钟
        if (!offline) {
            launch {
                val failCounts = mutableMapOf<Int, Int>()
                var lastSwitchAt = 0L
                delay(45_000)
                while (isActive && clashRunning) {
                    try {
                        for (idx in names.indices) {
                            if (offset > 0 && idx == 0) continue
                            if (!selectableFlags[idx]) continue
                            withClash { healthCheck(names[idx]) }
                            val group = withClash {
                                queryProxyGroup(names[idx], uiStore.proxySort)
                            }
                            fullProxies[idx] = group.proxies
                            states[idx].now = group.now
                            val current = group.proxies.firstOrNull { it.name == group.now }
                            val failed = current == null || current.delay <= 0 ||
                                current.delay > 10_000
                            if (!failed) {
                                failCounts[idx] = 0
                                continue
                            }
                            val fails = (failCounts[idx] ?: 0) + 1
                            failCounts[idx] = fails
                            val nowMs = System.currentTimeMillis()
                            if (fails >= 2 && nowMs - lastSwitchAt > 300_000) {
                                val candidate = group.proxies
                                    .filter { it.name != group.now && !it.isGroup }
                                    .filter { Region.matches(it.name, regionFilter) }
                                    .filter { it.delay in 1..10_000 }
                                    .minByOrNull { it.delay }
                                if (candidate != null) {
                                    val ok = withClash {
                                        patchSelector(names[idx], candidate.name)
                                    }
                                    if (ok) {
                                        states[idx].now = candidate.name
                                        lastSwitchAt = nowMs
                                        failCounts[idx] = 0
                                        design.showToast(
                                            "当前节点连不上，已自动切换到 ${candidate.name}（${candidate.delay}ms）",
                                            ToastDuration.Long
                                        )
                                        design.requests.trySend(
                                            ProxyDesign.Request.Reload(idx)
                                        )
                                    }
                                } else {
                                    lastSwitchAt = nowMs
                                    design.showToast(
                                        "当前节点连不上，${if (regionFilter == Region.ALL) "全部" else regionFilter}地区内没有可用节点，未切换到其他地区",
                                        ToastDuration.Long
                                    )
                                }
                            }
                        }
                    } catch (e: Exception) {
                        // 监控失败不打扰用户，下一轮再试
                    }
                    delay(60_000)
                }
            }
        }

        while (isActive) {
            select<Unit> {
                events.onReceive {
                    when (it) {
                        Event.ClashStart -> {
                            if (offline) {
                                startActivity(ProxyActivity::class.intent)
                                finish()
                            }
                        }
                        Event.ProfileLoaded -> {
                            if (!offline) {
                                val newNames = withClash {
                                    queryProxyGroupNames(uiStore.proxyExcludeNotSelectable)
                                }
                                if (newNames != baseNames) {
                                    startActivity(ProxyActivity::class.intent)
                                    finish()
                                }
                            }
                        }
                        else -> Unit
                    }
                }
                design.requests.onReceive {
                    when (it) {
                        ProxyDesign.Request.ReLaunch -> {
                            startActivity(ProxyActivity::class.intent)
                            finish()
                        }
                        ProxyDesign.Request.ReloadAll -> {
                            names.indices.forEach { idx ->
                                design.requests.trySend(ProxyDesign.Request.Reload(idx))
                            }
                        }
                        is ProxyDesign.Request.Reload -> {
                            val idx = it.index
                            when {
                                offset > 0 && idx == 0 -> {
                                    if (aggregate.isNotEmpty() &&
                                        aggregate.none { p -> visible(p, idx) } &&
                                        regionFilter != Region.ALL
                                    ) {
                                        regionFilter = Region.ALL
                                        uiStore.proxyRegionFilter = Region.ALL
                                        design.showToast(
                                            "地区筛选把节点筛空了，已重置为全部地区",
                                            ToastDuration.Long
                                        )
                                    }
                                    fullProxies[idx] = aggregate
                                    selectableFlags[idx] = true
                                    design.updateGroup(
                                        idx,
                                        decorate(aggregate.filter { p -> visible(p, idx) }, idx),
                                        true,
                                        states[idx],
                                        unorderedStates
                                    )
                                }
                                offline -> {
                                    val group = offlineData?.groups?.getOrNull(idx - offset)
                                    // 与地区计数同源：分组名单为空时用聚合节点兜底，不空白
                                    val members = group?.members?.takeIf { it.isNotEmpty() }
                                        ?: aggregate.map {
                                            it.name.split(SEP).getOrElse(2) { "" }
                                        }.filter { it.isNotEmpty() }.distinct()
                                    val state = states[idx]
                                    val all = members.map { member ->
                                        val type = offlineData?.proxyTypes?.get(member)
                                            ?: aggregate.firstOrNull {
                                                it.name.split(SEP).getOrElse(2) { "" } == member
                                            }?.type
                                            ?: if (member in listOf("DIRECT", "REJECT"))
                                                "内置" else "分组"
                                        Proxy(member, member, type, type, 0, false)
                                    }
                                    fullProxies[idx] = all
                                    selectableFlags[idx] =
                                        group?.type?.equals("select", ignoreCase = true) ?: true
                                    var shown = all.filter { p -> visible(p, idx) }
                                    if (shown.isEmpty() && all.isNotEmpty() &&
                                        regionFilter != Region.ALL
                                    ) {
                                        regionFilter = Region.ALL
                                        uiStore.proxyRegionFilter = Region.ALL
                                        refreshChips()
                                        shown = all
                                        design.showToast(
                                            "地区筛选把这个页签筛空了，已重置为全部地区",
                                            ToastDuration.Long
                                        )
                                    }
                                    if (shown.isEmpty()) {
                                        design.showToast(
                                            "这个页签没有节点，点「全部订阅」看全部节点",
                                            ToastDuration.Long
                                        )
                                    }
                                    design.updateGroup(
                                        idx,
                                        decorate(shown, idx),
                                        selectableFlags[idx],
                                        state,
                                        unorderedStates
                                    )
                                }
                                else -> {
                                    launch {
                                        val group = reloadLock.withPermit {
                                            withClash {
                                                queryProxyGroup(names[idx], uiStore.proxySort)
                                            }
                                        }
                                        states[idx].now = group.now
                                        fullProxies[idx] = group.proxies
                                        selectableFlags[idx] = group.type == "Selector"
                                        design.updateGroup(
                                            idx,
                                            decorate(group.proxies.filter { p -> visible(p, idx) }, idx),
                                            selectableFlags[idx],
                                            states[idx],
                                            unorderedStates
                                        )
                                        refreshChips()
                                        // 聚合页同步当前节点标记
                                        if (offset > 0) {
                                            design.requests.trySend(
                                                ProxyDesign.Request.Reload(0)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        is ProxyDesign.Request.Select -> {
                            val idx = it.index
                            val pickedNode = if (offset > 0 && idx == 0)
                                it.name.split(SEP).getOrElse(2) { "" } else it.name
                            if (!pickedNode.contains(SEP)) v2.pushRecent(pickedNode)
                            if (offset > 0 && idx == 0) {
                                // 聚合页点选：解码配置/分组/节点，跨配置先保存选择再切换启用配置
                                val parts = it.name.split(SEP)
                                if (parts.size == 3) {
                                    val (uuidText, groupName, nodeName) = parts
                                    val target = allProfiles.firstOrNull {
                                        it.uuid.toString() == uuidText
                                    }
                                    if (target != null) {
                                        val previous = activeProfile
                                        try {
                                            withContext(Dispatchers.IO) {
                                                SelectionDao().setSelected(
                                                    Selection(target.uuid, groupName, nodeName)
                                                )
                                            }
                                            if (previous?.uuid != target.uuid) {
                                                withProfile { setActive(target) }
                                                design.showToast(
                                                    if (offline)
                                                        "已切换到「${target.name}」配置并选中 $nodeName，启动后生效"
                                                    else
                                                        "已切换到「${target.name}」配置并选中 $nodeName，正在重载生效",
                                                    ToastDuration.Long
                                                )
                                                startActivity(ProxyActivity::class.intent)
                                                finish()
                                            } else if (offline) {
                                                states[idx].now = it.name
                                                design.showToast(
                                                    "已保存，启动后生效；测速需启动后",
                                                    ToastDuration.Long
                                                )
                                            } else {
                                                val ok = withClash {
                                                    patchSelector(groupName, nodeName)
                                                }
                                                if (ok) {
                                                    states[idx].now = it.name
                                                    design.showToast(
                                                        "已选中 $nodeName",
                                                        ToastDuration.Long
                                                    )
                                                } else {
                                                    design.showToast(
                                                        "这个节点现在选不了，换一个试试",
                                                        ToastDuration.Long
                                                    )
                                                }
                                            }
                                        } catch (e: Exception) {
                                            // 回滚启用配置
                                            if (previous != null &&
                                                previous.uuid != target.uuid
                                            ) {
                                                try {
                                                    withProfile { setActive(previous) }
                                                } catch (_: Exception) {
                                                }
                                            }
                                            design.showToast(
                                                "切换配置失败，已恢复原配置。稍后再试，或先在配置页手动切换。",
                                                ToastDuration.Long
                                            )
                                        }
                                    }
                                }
                            } else if (offline) {
                                val uuid = activeProfile?.uuid
                                if (uuid != null) {
                                    withContext(Dispatchers.IO) {
                                        SelectionDao().setSelected(
                                            Selection(uuid, names[idx], it.name)
                                        )
                                    }
                                    states[idx].now = it.name
                                    design.showToast(
                                        "已保存，启动后生效；测速需启动后",
                                        ToastDuration.Long
                                    )
                                }
                            } else {
                                withClash {
                                    patchSelector(names[idx], it.name)
                                    states[idx].now = it.name
                                }
                            }
                            design.requestRedrawVisible()
                        }
                        is ProxyDesign.Request.UrlTest -> {
                            if (offline) {
                                design.showToast(
                                    "未启动，测速需连接代理后",
                                    ToastDuration.Long
                                )
                            } else if (offset > 0 && it.index == 0) {
                                // 聚合页测速：逐组经内核测，延迟回填聚合行并排序
                                launch {
                                    design.showToast("聚合测速中，稍等…", ToastDuration.Long)
                                    val delays = mutableMapOf<String, Int>()
                                    for (g in baseNames) {
                                        try {
                                            withClash { healthCheck(g) }
                                            val group = withClash {
                                                queryProxyGroup(g, uiStore.proxySort)
                                            }
                                            group.proxies.forEach { p ->
                                                if (!p.isGroup) delays[p.name] = p.delay
                                            }
                                        } catch (e: Exception) {
                                            // 单组失败不影响其他组
                                        }
                                    }
                                    aggregateDelays = delays
                                    v2.recordHistory(
                                        delays.mapValues { (_, d) -> d in 1..10_000 }
                                    )
                                    design.requests.send(ProxyDesign.Request.Reload(0))
                                    design.showToast(
                                        "聚合测速完成，已按延迟排序",
                                        ToastDuration.Long
                                    )
                                }
                            } else launch {
                                withClash { healthCheck(names[it.index]) }
                                try {
                                    val group = withClash {
                                        queryProxyGroup(names[it.index], uiStore.proxySort)
                                    }
                                    v2.recordHistory(
                                        group.proxies.filter { p -> !p.isGroup }
                                            .associate { p -> p.name to (p.delay in 1..10_000) }
                                    )
                                } catch (e: Exception) {
                                }
                                design.requests.send(
                                    ProxyDesign.Request.Reload(it.index)
                                )
                            }
                        }
                        is ProxyDesign.Request.LongSelect -> {
                            val node = if (offset > 0 && it.index == 0)
                                it.name.split(SEP).getOrElse(2) { "" } else it.name
                            val added = v2.toggleFavorite(node)
                            design.showToast(
                                if (added) "已收藏 $node，置顶显示" else "已取消收藏 $node",
                                ToastDuration.Long
                            )
                            design.requests.trySend(
                                ProxyDesign.Request.Reload(it.index)
                            )
                        }
                        is ProxyDesign.Request.SmartPick -> {
                            val idx = it.index
                            if (offline) {
                                design.showToast(
                                    "未启动，智能选需连接代理后测速",
                                    ToastDuration.Long
                                )
                            } else if (offset > 0 && idx == 0) {
                                design.showToast(
                                    "聚合页先测速，进具体分组页点智能选最优",
                                    ToastDuration.Long
                                )
                            } else launch {
                                try {
                                    design.showToast("智能选测速中…", ToastDuration.Long)
                                    withClash { healthCheck(names[idx]) }
                                    val group = withClash {
                                        queryProxyGroup(names[idx], uiStore.proxySort)
                                    }
                                    v2.recordHistory(
                                        group.proxies.filter { p -> !p.isGroup }
                                            .associate { p -> p.name to (p.delay in 1..10_000) }
                                    )
                                    val history = v2.history()
                                    val best = group.proxies
                                        .filter { p -> !p.isGroup }
                                        .filter { p -> Region.matches(p.name, regionFilter) }
                                        .map { p ->
                                            val (succ, total) = history[p.name] ?: (0 to 0)
                                            p to smartScore(p.delay, succ, total)
                                        }
                                        .filter { (_, score) -> score >= 0 }
                                        .maxByOrNull { (_, score) -> score }
                                    if (best == null) {
                                        design.showToast(
                                            "这个地区没有测通的节点，换个地区或稍后再试",
                                            ToastDuration.Long
                                        )
                                    } else {
                                        val ok = withClash {
                                            patchSelector(names[idx], best.first.name)
                                        }
                                        if (ok) {
                                            states[idx].now = best.first.name
                                            v2.pushRecent(best.first.name)
                                            design.showToast(
                                                "已智能选 ${best.first.name}（延迟 ${best.first.delay}ms，综合分 ${best.second.toInt()}）",
                                                ToastDuration.Long
                                            )
                                            design.requests.send(
                                                ProxyDesign.Request.Reload(idx)
                                            )
                                        } else {
                                            design.showToast(
                                                "这个分组不能手动选节点",
                                                ToastDuration.Long
                                            )
                                        }
                                    }
                                } catch (e: Exception) {
                                    design.showToast(
                                        "智能选失败，稍后再试",
                                        ToastDuration.Long
                                    )
                                }
                            }
                        }
                        ProxyDesign.Request.DetectClean -> {
                            launch {
                                // 与节点列表共用同一深扫结果（含 provider 缓存/payload/URI）
                                val servers = withContext(Dispatchers.IO) {
                                    val map = linkedMapOf<String, String>()
                                    for (profile in allProfiles.filter { p -> p.imported }) {
                                        try {
                                            parseNodeServersDeep(
                                                importedDir.resolve(profile.uuid.toString())
                                                    .resolve("config.yaml")
                                            ).forEach { (n, srv) ->
                                                if (n !in map) map[n] = srv
                                            }
                                        } catch (e: Exception) {
                                        }
                                    }
                                    map
                                }
                                if (servers.isEmpty()) {
                                    design.showToast(
                                        if (aggregate.isEmpty())
                                            "没读到节点，先导入并更新订阅再检测"
                                        else
                                            "节点在列表里，但服务器地址读不到，干净度没法查；先更新一次订阅再试",
                                        ToastDuration.Long
                                    )
                                    return@launch
                                }
                                // 按列表顺序、未检测优先，单批 60 限速
                                val listOrder = aggregate.map {
                                    it.name.split(SEP).getOrElse(2) { "" }
                                }.filter { it.isNotEmpty() }.distinct()
                                val cache0 = v2.cleanCache()
                                val ordered = (listOrder.filter { it in servers } +
                                    servers.keys.filter { it !in listOrder })
                                    .sortedBy { if (it in cache0) 1 else 0 }
                                val batch = ordered.take(120)
                                    .map { it to servers.getValue(it) }
                                val total = batch.size
                                design.showCleanProgress(
                                    "干净度检测中 0%（0/$total），限速约需 ${total * 3 / 2} 秒，期间可正常用"
                                )
                                val cache = v2.cleanCache().toMutableMap()
                                var okCount = 0
                                var done = 0
                                for ((node, server) in batch) {
                                    try {
                                        val info = withContext(Dispatchers.IO) {
                                            fetchCleanliness(server)
                                        }
                                        if (info != null) {
                                            cache[node] = info
                                            okCount++
                                        }
                                    } catch (e: Exception) {
                                        // 查不到标未检测，不编分
                                    }
                                    done++
                                    val percent = if (total == 0) 100 else done * 100 / total
                                    design.showCleanProgress(
                                        "干净度检测中 $percent%（$done/$total），成功 $okCount 个"
                                    )
                                    if (done < total) delay(1400)
                                }
                                v2.saveCleanCache(cache)
                                design.hideCleanProgress(
                                    if (offline)
                                        "未启动，仅查看和选节点，点选已保存、启动后生效；测速需启动后" +
                                            if (aggregate.isNotEmpty())
                                                " · 全部配置共 ${aggregate.map { it.title }.toSet().size} 个节点"
                                            else ""
                                    else null
                                )
                                design.showToast(
                                    "干净度检测完成 100%：成功 $okCount/$total" +
                                        if (ordered.size > total)
                                            "，还有 ${ordered.size - total} 个再点一次检测"
                                        else "，已缓存本地，列表打开不联网",
                                    ToastDuration.Long
                                )
                                design.requests.trySend(ProxyDesign.Request.ReloadAll)
                            }
                        }
                        is ProxyDesign.Request.RegionFilter -> {
                            regionFilter = it.region
                            uiStore.proxyRegionFilter = it.region
                            refreshChips()
                            names.indices.forEach { idx ->
                                design.requests.trySend(ProxyDesign.Request.Reload(idx))
                            }
                        }
                        is ProxyDesign.Request.ProfileFilter -> {
                            profileFilter = it.profile
                            refreshChips()
                            names.indices.forEach { idx ->
                                design.requests.trySend(ProxyDesign.Request.Reload(idx))
                            }
                        }
                        is ProxyDesign.Request.PatchMode -> {
                            if (offline) {
                                design.showToast(
                                    "未启动，启动后可切换模式",
                                    ToastDuration.Long
                                )
                            } else {
                                design.showModeSwitchTips()
                                withClash {
                                    val o = queryOverride(Clash.OverrideSlot.Session)
                                    o.mode = it.mode
                                    patchOverride(Clash.OverrideSlot.Session, o)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
