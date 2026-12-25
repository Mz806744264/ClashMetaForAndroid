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
import com.github.kr328.clash.service.util.importedDir
import com.github.kr328.clash.util.parseOfflineProxies
import com.github.kr328.clash.util.withClash
import com.github.kr328.clash.util.withProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

class ProxyActivity : BaseActivity<ProxyDesign>() {
    override suspend fun main() {
        // 未启动代理时走离线模式：解析本地配置列节点，点选写入 Selection 存储，启动时自动生效
        val offline = !clashRunning
        val activeProfile = if (offline) withProfile { queryActive() } else null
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

        val mode = if (offline) null else withClash { queryOverride(Clash.OverrideSlot.Session).mode }
        val names = if (offline) {
            offlineData?.groups?.map { it.name } ?: emptyList()
        } else {
            withClash { queryProxyGroupNames(uiStore.proxyExcludeNotSelectable) }
        }
        val states = List(names.size) { idx ->
            ProxyState(savedSelections[names[idx]] ?: "?")
        }
        val unorderedStates = names.indices.map { names[it] to states[it] }.toMap()
        val reloadLock = Semaphore(10)
        var regionFilter = uiStore.proxyRegionFilter
        val fullProxies = arrayOfNulls<List<Proxy>>(names.size)
        val selectableFlags = BooleanArray(names.size)

        val design = ProxyDesign(
            this,
            mode,
            names,
            uiStore
        )

        setContentDesign(design)

        if (offline && offlineData != null) {
            design.showOfflineBanner(
                "未启动，仅查看和选节点，点选已保存、启动后生效；测速需启动后 · 共 ${offlineData.totalProxies} 个节点"
            )
        }

        if (offline && offlineData != null) {
            val allNames = offlineData.groups.flatMap { it.members }.toSet()
            design.setRegionFilter(Region.counts(allNames), regionFilter)
        }

        design.requests.send(ProxyDesign.Request.ReloadAll)

        // 自动换：仅代理页打开且运行中，每 60 秒健康检查一次，当前节点连续失败 2 次才换同地区最快节点，切换后冷却 5 分钟
        if (!offline) {
            launch {
                val failCounts = mutableMapOf<Int, Int>()
                var lastSwitchAt = 0L
                delay(45_000)
                while (isActive && clashRunning) {
                    try {
                        for (idx in names.indices) {
                            if (!selectableFlags[idx]) continue
                            withClash { healthCheck(names[idx]) }
                            val group = withClash { queryProxyGroup(names[idx], uiStore.proxySort) }
                            fullProxies[idx] = group.proxies
                            states[idx].now = group.now
                            val current = group.proxies.firstOrNull { it.name == group.now }
                            val failed = current == null || current.delay <= 0 || current.delay > 10_000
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
                                    val ok = withClash { patchSelector(names[idx], candidate.name) }
                                    if (ok) {
                                        states[idx].now = candidate.name
                                        lastSwitchAt = nowMs
                                        failCounts[idx] = 0
                                        design.showToast(
                                            "当前节点连不上，已自动切换到 ${candidate.name}（${candidate.delay}ms）",
                                            ToastDuration.Long
                                        )
                                        design.requests.trySend(ProxyDesign.Request.Reload(idx))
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
                            val newNames = withClash {
                                queryProxyGroupNames(uiStore.proxyExcludeNotSelectable)
                            }

                            if (newNames != names) {
                                startActivity(ProxyActivity::class.intent)

                                finish()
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
                            if (offline) {
                                val group = offlineData?.groups?.getOrNull(it.index)
                                if (group != null) {
                                    val state = states[it.index]
                                    if (state.now == "?") {
                                        state.now = group.members.firstOrNull() ?: "?"
                                    }
                                    val all = group.members.map { member ->
                                        val type = offlineData.proxyTypes[member]
                                            ?: if (member in listOf("DIRECT", "REJECT")) "内置" else "分组"
                                        Proxy(member, member, type, type, 0, false)
                                    }
                                    fullProxies[it.index] = all
                                    selectableFlags[it.index] =
                                        group.type.equals("select", ignoreCase = true)
                                    design.updateGroup(
                                        it.index,
                                        all.filter { p -> Region.matches(p.name, regionFilter) },
                                        selectableFlags[it.index],
                                        state,
                                        unorderedStates
                                    )
                                }
                            } else {
                                launch {
                                    val group = reloadLock.withPermit {
                                        withClash {
                                            queryProxyGroup(names[it.index], uiStore.proxySort)
                                        }
                                    }
                                    val state = states[it.index]

                                    state.now = group.now

                                    fullProxies[it.index] = group.proxies
                                    selectableFlags[it.index] = group.type == "Selector"
                                    design.updateGroup(
                                        it.index,
                                        group.proxies.filter { p ->
                                            Region.matches(p.name, regionFilter)
                                        },
                                        selectableFlags[it.index],
                                        state,
                                        unorderedStates
                                    )
                                    val allNames = fullProxies.filterNotNull()
                                        .flatMap { list -> list.map { p -> p.name } }.toSet()
                                    if (allNames.isNotEmpty()) {
                                        design.setRegionFilter(
                                            Region.counts(allNames), regionFilter
                                        )
                                    }
                                }
                            }
                        }
                        is ProxyDesign.Request.Select -> {
                            if (offline) {
                                // 与在线 patchSelector 成功后同一套 Selection 存储，启动时 ConfigurationModule 自动恢复
                                val uuid = activeProfile?.uuid
                                if (uuid != null) {
                                    withContext(Dispatchers.IO) {
                                        SelectionDao().setSelected(
                                            Selection(uuid, names[it.index], it.name)
                                        )
                                    }
                                    states[it.index].now = it.name
                                    design.showToast(
                                        "已保存，启动后生效；测速需启动后",
                                        ToastDuration.Long
                                    )
                                }
                            } else {
                                withClash {
                                    patchSelector(names[it.index], it.name)

                                    states[it.index].now = it.name
                                }
                            }

                            design.requestRedrawVisible()
                        }
                        is ProxyDesign.Request.UrlTest -> {
                            if (offline) {
                                design.showToast("未启动，测速需启动代理后", ToastDuration.Long)
                            } else launch {
                                withClash {
                                    healthCheck(names[it.index])
                                }

                                design.requests.send(ProxyDesign.Request.Reload(it.index))
                            }
                        }
                        is ProxyDesign.Request.RegionFilter -> {
                            regionFilter = it.region
                            uiStore.proxyRegionFilter = it.region
                            val allNames = fullProxies.filterNotNull()
                                .flatMap { list -> list.map { p -> p.name } }.toSet()
                                .ifEmpty {
                                    offlineData?.groups?.flatMap { g -> g.members }?.toSet()
                                        ?: emptySet()
                                }
                            design.setRegionFilter(Region.counts(allNames), regionFilter)
                            names.indices.forEach { idx ->
                                design.requests.trySend(ProxyDesign.Request.Reload(idx))
                            }
                        }
                        is ProxyDesign.Request.PatchMode -> {
                            if (offline) {
                                design.showToast("未启动，启动后可切换模式", ToastDuration.Long)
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