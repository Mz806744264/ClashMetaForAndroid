package com.github.kr328.clash

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.github.kr328.clash.common.constants.Intents
import com.github.kr328.clash.common.util.intent
import com.github.kr328.clash.common.util.ticker
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.appcompat.app.AlertDialog
import com.github.kr328.clash.design.MainDesign
import com.github.kr328.clash.service.data.SelectionDao
import com.github.kr328.clash.service.model.AccessControlMode
import com.github.kr328.clash.service.store.ServiceStore
import kotlinx.coroutines.Dispatchers
import com.github.kr328.clash.design.ui.ToastDuration
import com.github.kr328.clash.util.startClashService
import com.github.kr328.clash.util.stopClashService
import com.github.kr328.clash.util.withClash
import com.github.kr328.clash.util.withProfile
import com.github.kr328.clash.core.model.ProxySort
import com.github.kr328.clash.service.util.importedDir
import com.github.kr328.clash.util.parseOfflineProxies
import com.github.kr328.clash.util.*
import android.widget.EditText
import android.widget.Toast
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.github.kr328.clash.core.bridge.*
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import com.github.kr328.clash.design.R as DesignR

class MainActivity : BaseActivity<MainDesign>() {
    override suspend fun main() {
        val design = MainDesign(this)

        setContentDesign(design)

        design.fetch()

        val ticker = ticker(TimeUnit.SECONDS.toMillis(1))

        while (isActive) {
            select<Unit> {
                events.onReceive {
                    when (it) {
                        Event.ActivityStart,
                        Event.ServiceRecreated,
                        Event.ClashStop, Event.ClashStart,
                        Event.ProfileLoaded, Event.ProfileChanged -> design.fetch()
                        else -> Unit
                    }
                }
                design.requests.onReceive {
                    when (it) {
                        MainDesign.Request.ToggleStatus -> {
                            if (clashRunning)
                                stopClashService()
                            else
                                design.startClash()
                        }
                        MainDesign.Request.OpenProxy ->
                            startActivity(ProxyActivity::class.intent)
                        MainDesign.Request.OpenProfiles ->
                            startActivity(ProfilesActivity::class.intent)
                        MainDesign.Request.OpenProviders ->
                            startActivity(ProvidersActivity::class.intent)
                        MainDesign.Request.OpenLogs -> {
                            if (LogcatService.running) {
                                startActivity(LogcatActivity::class.intent)
                            } else {
                                startActivity(LogsActivity::class.intent)
                            }
                        }
                        MainDesign.Request.OpenSettings ->
                            startActivity(SettingsActivity::class.intent)
                        MainDesign.Request.OpenHelp ->
                            startActivity(HelpActivity::class.intent)
                        MainDesign.Request.OpenAbout ->
                            design.showAbout(queryAppVersionName())
                        MainDesign.Request.OpenDiagnostics ->
                            showDiagnostics()
                        MainDesign.Request.OpenAccessControl ->
                            startActivity(AccessControlActivity::class.intent)
                        MainDesign.Request.OpenRules -> showCustomRules()
                        MainDesign.Request.OpenTraffic -> showTrafficStats()
                        MainDesign.Request.OpenDisplay -> showDisplayOptions()
                    }
                }
                if (clashRunning) {
                    ticker.onReceive {
                        design.fetchTraffic()
                    }
                }
            }
        }
    }


    private suspend fun showDiagnostics() {
        val active = withProfile { queryActive() }
        val store = ServiceStore(this)
        val cm = getSystemService(ConnectivityManager::class.java)
        val caps = cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        val networkOk = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        val vpnOn = cm?.allNetworks?.any { network ->
            cm.getNetworkCapabilities(network)
                ?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        } == true
        val selectedNode = if (active != null) {
            withContext(Dispatchers.IO) {
                try {
                    SelectionDao().querySelections(active.uuid)
                        .firstOrNull()?.selected
                } catch (e: Exception) {
                    null
                }
            }
        } else null
        val modeText = if (clashRunning) {
            try {
                when (withClash { queryTunnelState() }.mode.name) {
                    "Rule" -> "规则模式（国内直连，国外走节点）"
                    "Global" -> "全局模式（全部走节点）"
                    "Direct" -> "直连模式（不走节点）"
                    else -> "未知"
                }
            } catch (e: Exception) {
                "读取失败"
            }
        } else "未启动"
        val accessText = when (store.accessControlMode) {
            AccessControlMode.AcceptAll -> "未开启（全部应用走代理）"
            AccessControlMode.AcceptSelected ->
                "仅勾选应用走代理（已勾 ${store.accessControlPackages.size} 个）"
            AccessControlMode.DenySelected ->
                "勾选应用不走代理（已勾 ${store.accessControlPackages.size} 个）"
        }

        val subscriptionDiag = if (active != null && active.imported) {
            withContext(Dispatchers.IO) {
                try {
                    val all = withProfile { queryAll() }.filter { it.imported }
                    var total = 0
                    val pairs = mutableListOf<Pair<String, String>>()
                    for (profile in all) {
                        val data = parseOfflineProxies(
                            importedDir.resolve(profile.uuid.toString()).resolve("config.yaml")
                        )
                        if (data != null) {
                            total += data.proxyTypes.size
                            data.proxyTypes.forEach { (n, t) -> pairs.add(n to t) }
                        }
                    }
                    val dup = duplicateNodeCount(pairs)
                    "订阅文件：可读，共 " + all.size + " 个配置、" + total + " 个节点" +
                        if (dup > 0) "，其中同名同类型重复 " + dup + " 个（聚合页已标注配置，不影响使用）" else "，无重复节点"
                } catch (e: Exception) {
                    "订阅文件：读取失败，先去配置页更新订阅"
                }
            }
        } else "订阅文件：无"
        val text = buildString {
            appendLine("订阅导入：" + if (active?.imported == true) "正常" else "异常，还没导入订阅，先去配置页导入")
            appendLine(subscriptionDiag)
            appendLine("规则命中：内核未提供实时命中查询，无法核实；自定义规则在首页「自定义规则」查看")
            appendLine("当前配置：" + (active?.name ?: "无"))
            appendLine("选中节点：" + (selectedNode ?: "未保存选择（启动后按配置默认节点）") + "，测速结果未测（进代理页点测速）")
            appendLine("VPN 运行：" + if (clashRunning) "正常，正在运行" else "未启动，点首页连接按钮启动")
            appendLine("系统 VPN 状态：" + if (vpnOn) "检测到 VPN 通道" else "未检测到 VPN 通道")
            appendLine("模式：$modeText")
            appendLine("分应用：$accessText")
            appendLine("网络：" + if (networkOk) "正常，设备已联网" else "异常，设备没联网，先检查 WiFi/流量")
            appendLine("DNS 劫持设置：" + if (store.dnsHijacking) "开" else "关" + "（仅当前设置，实际防泄漏未核实）")
            appendLine("IPv6 设置：" + if (store.allowIpv6) "允许" else "不允许" + "（仅当前设置，实际防泄漏未核实）")
            appendLine()
            appendLine("防断线泄漏（Kill Switch）：系统设置 → 更多连接/ VPN → 小吉加速 → 打开「始终开启的 VPN」和「无 VPN 时阻断连接」。Mate 70 路径名称可能略有不同，找不到就在设置里搜 VPN。")
        }

        withContext(Dispatchers.Main) {
            AlertDialog.Builder(this@MainActivity)
                .setTitle("一键诊断")
                .setMessage(text)
                .setPositiveButton("知道了", null)
                .show()
        }
    }

    private suspend fun MainDesign.fetch() {
        setClashRunning(clashRunning)

        val state = withClash {
            queryTunnelState()
        }
        val providers = withClash {
            queryProviders()
        }

        setMode(state.mode)
        setHasProviders(providers.isNotEmpty())

        val active = withProfile { queryActive() }
        setProfileName(active?.name)

        // 代理卡副标题：已连接显示当前节点+延迟（拿不到标未测），未连接显示离线节点总数
        val info = try {
            if (clashRunning) {
                val names = withClash { queryProxyGroupNames(true) }
                var found: String? = null
                for (name in names) {
                    val group = withClash { queryProxyGroup(name, ProxySort.Default) }
                    if (group.type.equals("Selector", true) && group.now.isNotEmpty()) {
                        val delay = group.proxies.firstOrNull { it.name == group.now }?.delay ?: 0
                        found = "当前节点：" + group.now +
                            if (delay > 0) " · 延迟 ${delay}ms" else " · 延迟未测（进代理页测速）"
                        break
                    }
                }
                found
            } else if (active != null && active.imported) {
                val data = withContext(Dispatchers.IO) {
                    parseOfflineProxies(
                        importedDir.resolve(active.uuid.toString()).resolve("config.yaml")
                    )
                }
                val count = data?.proxyTypes?.size ?: 0
                if (count > 0) "未启动也可看节点选节点 · 共 $count 个节点"
                else "未启动也可看节点选节点 · 全部订阅"
            } else {
                "未启动也可看节点选节点 · 全部订阅"
            }
        } catch (e: Exception) {
            null
        }
        setNodeInfo(info)

        // 订阅更新可能覆盖自定义规则标记，缺失时自动重新注入
        if (active != null && active.imported && storedRules().isNotEmpty()) {
            withContext(Dispatchers.IO) {
                try {
                    val file = importedDir.resolve(active.uuid.toString()).resolve("config.yaml")
                    val yaml = file.readText()
                    if (!yaml.contains(RULE_MARKER_BEGIN)) {
                        file.writeText(injectCustomRules(yaml, storedRules()))
                    }
                } catch (e: Exception) {
                    // 注入失败不影响主流程，规则页可手动重新应用
                }
            }
        }
    }

    private suspend fun MainDesign.fetchTraffic() {
        val total = withClash { queryTrafficTotal() }
        setForwarded(total)
        recordTraffic(total)
    }

    private fun v1Prefs() = getSharedPreferences("xiaoji_v1", MODE_PRIVATE)

    private fun recordTraffic(sessionTotal: Long) {
        val prefs = v1Prefs()
        val book = TrafficBook(
            prefs.getString("t_day_key", "") ?: "",
            prefs.getLong("t_day", 0),
            prefs.getString("t_month_key", "") ?: "",
            prefs.getLong("t_month", 0),
            prefs.getLong("t_last", 0),
        )
        val now = Date()
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(now)
        val month = SimpleDateFormat("yyyy-MM", Locale.US).format(now)
        val next = accumulateTraffic(book, sessionTotal, today, month)
        prefs.edit()
            .putString("t_day_key", next.dayKey).putLong("t_day", next.dayBytes)
            .putString("t_month_key", next.monthKey).putLong("t_month", next.monthBytes)
            .putLong("t_last", next.lastSessionTotal)
            .apply()
    }

    private fun showTrafficStats() {
        val prefs = v1Prefs()
        val now = Date()
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(now)
        val month = SimpleDateFormat("yyyy-MM", Locale.US).format(now)
        val day = if (prefs.getString("t_day_key", "") == today) prefs.getLong("t_day", 0) else 0
        val mon = if (prefs.getString("t_month_key", "") == month) prefs.getLong("t_month", 0) else 0
        val max = maxOf(day, mon, 1)
        val subscriptionDiag = if (active != null && active.imported) {
            withContext(Dispatchers.IO) {
                try {
                    val all = withProfile { queryAll() }.filter { it.imported }
                    var total = 0
                    val pairs = mutableListOf<Pair<String, String>>()
                    for (profile in all) {
                        val data = parseOfflineProxies(
                            importedDir.resolve(profile.uuid.toString()).resolve("config.yaml")
                        )
                        if (data != null) {
                            total += data.proxyTypes.size
                            data.proxyTypes.forEach { (n, t) -> pairs.add(n to t) }
                        }
                    }
                    val dup = duplicateNodeCount(pairs)
                    "订阅文件：可读，共 " + all.size + " 个配置、" + total + " 个节点" +
                        if (dup > 0) "，其中同名同类型重复 " + dup + " 个（聚合页已标注配置，不影响使用）" else "，无重复节点"
                } catch (e: Exception) {
                    "订阅文件：读取失败，先去配置页更新订阅"
                }
            }
        } else "订阅文件：无"
        val text = buildString {
            appendLine("今日用量：" + formatBytesHuman(day))
            appendLine(trafficBar(day, max))
            appendLine("本月用量：" + formatBytesHuman(mon))
            appendLine(trafficBar(mon, max))
            appendLine()
            appendLine("说明：本机累计统计，只算小吉加速转发流量；按 App 排行内核拿不到数据，不编造。清数据会清零。")
        }
        AlertDialog.Builder(this)
            .setTitle("流量统计")
            .setMessage(text)
            .setPositiveButton("知道了", null)
            .show()
    }

    private fun storedRules(): MutableList<String> =
        (v1Prefs().getString("custom_rules", "") ?: "")
            .lines().filter { it.isNotBlank() }.toMutableList()

    private fun saveRules(rules: List<String>) {
        v1Prefs().edit().putString("custom_rules", rules.joinToString("\n")).apply()
    }

    private suspend fun applyCustomRules(): String {
        val active = withProfile { queryActive() }
            ?: return "还没导入订阅，先去配置页导入，再回来加规则"
        if (!active.imported) return "当前配置还没导入完成，先去配置页导入"
        val file = importedDir.resolve(active.uuid.toString()).resolve("config.yaml")
        return withContext(Dispatchers.IO) {
            try {
                val yaml = file.readText()
                file.writeText(injectCustomRules(yaml, storedRules()))
                "已写入当前配置「" + active.name + "」规则最前面，断开重连后生效。订阅更新后若被覆盖，回来点一次重新应用即可。"
            } catch (e: Exception) {
                "写入失败：" + (e.message ?: "未知错误") + "，原配置未改动"
            }
        }
    }

    private suspend fun showCustomRules() {
        val rules = storedRules()
        val items = if (rules.isEmpty()) arrayOf("还没有自定义规则，点下方添加")
            else rules.toTypedArray()
        withContext(Dispatchers.Main) {
            AlertDialog.Builder(this@MainActivity)
                .setTitle("自定义规则（点一条可删除）")
                .setItems(items) { _, which ->
                    if (rules.isNotEmpty()) {
                        val removed = rules.removeAt(which)
                        saveRules(rules)
                        launch {
                            val msg = applyCustomRules()
                            withContext(Dispatchers.Main) {
                                Toast.makeText(this@MainActivity, "已删除 $removed\n$msg", Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                }
                .setPositiveButton("添加规则") { _, _ -> addCustomRule() }
                .setNeutralButton("重新应用") { _, _ ->
                    launch {
                        val msg = applyCustomRules()
                        withContext(Dispatchers.Main) {
                            Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
                        }
                    }
                }
                .setNegativeButton("关闭", null)
                .show()
        }
    }

    private fun addCustomRule() {
        val input = EditText(this).apply {
            hint = "域名或 IP，例如 example.com"
            setSingleLine(true)
        }
        AlertDialog.Builder(this)
            .setTitle("添加规则：填域名或 IP")
            .setView(input)
            .setPositiveButton("下一步") { _, _ ->
                val raw = input.text.toString()
                val error = validateRuleInput(raw)
                if (error != null) {
                    Toast.makeText(this, error, Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                val labels = RuleAction.values().map { it.label }.toTypedArray()
                AlertDialog.Builder(this)
                    .setTitle(raw.trim() + " 怎么走？")
                    .setItems(labels) { _, which ->
                        val rule = buildRule(raw, RuleAction.values()[which])
                        val rules = storedRules()
                        if (rule !in rules) rules.add(rule)
                        saveRules(rules)
                        launch {
                            val msg = applyCustomRules()
                            withContext(Dispatchers.Main) {
                                Toast.makeText(this@MainActivity, "已添加 $rule\n$msg", Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                    .show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showDisplayOptions() {
        val scales = listOf("跟随系统" to 0f, "大一号" to 1.15f, "特大" to 1.3f)
        val current = v1Prefs().getFloat("font_scale", 0f)
        val items = scales.map {
            (if (it.second == current) "● " else "○ ") + it.first
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("显示与小部件")
            .setMessage("深色模式：设置 → 应用设置 → 深色模式（跟随系统/常开/常关）。\n快捷磁贴：下拉通知栏编辑磁贴，添加「小吉加速」。\n桌面小部件：长按桌面空白处 → 小部件 → 小吉加速，一键开关。\n大字体在下方选，选完自动刷新界面。")
            .setItems(items) { _, which ->
                v1Prefs().edit().putFloat("font_scale", scales[which].second).apply()
                recreate()
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    private suspend fun MainDesign.startClash() {
        val active = withProfile { queryActive() }

        if (active == null || !active.imported) {
            showToast(DesignR.string.no_profile_selected, ToastDuration.Long) {
                setAction(DesignR.string.profiles) {
                    startActivity(ProfilesActivity::class.intent)
                }
            }

            return
        }

        val vpnRequest = startClashService()

        try {
            if (vpnRequest != null) {
                val result = startActivityForResult(
                    ActivityResultContracts.StartActivityForResult(),
                    vpnRequest
                )

                if (result.resultCode == RESULT_OK)
                    startClashService()
            }
        } catch (e: Exception) {
            design?.showToast(DesignR.string.unable_to_start_vpn, ToastDuration.Long)
        }
    }

    private suspend fun queryAppVersionName(): String {
        return withContext(Dispatchers.IO) {
            packageManager.getPackageInfo(packageName, 0).versionName + "\n" + Bridge.nativeCoreVersion().replace("_", "-")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val requestPermissionLauncher =
                registerForActivityResult(RequestPermission()
                ) { isGranted: Boolean ->
                }
            if (ContextCompat.checkSelfPermission(
                    this,
                    android.Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED) {
                requestPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        setupShortcuts()
        registerNetworkToast()
    }

    private var lastNetwork: android.net.Network? = null

    private fun registerNetworkToast() {
        try {
            val cm = getSystemService(ConnectivityManager::class.java) ?: return
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: android.net.Network) {
                    val previous = lastNetwork
                    lastNetwork = network
                    if (previous != null && previous != network && clashRunning) {
                        runOnUiThread {
                            Toast.makeText(
                                this@MainActivity,
                                "网络已切换，小吉加速自动恢复连接中",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
            })
        } catch (e: Exception) {
            // 注册失败不影响使用，内核自身有网络监听恢复
        }
    }

    private fun setupShortcuts() {
        // Skip dynamic shortcut setup when the app icon is hidden.
        if (uiStore.hideAppIcon) return

        val flags = Intent.FLAG_ACTIVITY_NEW_TASK or
            Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS or
            Intent.FLAG_ACTIVITY_NO_ANIMATION

        val toggle = ShortcutInfoCompat.Builder(this, "toggle_clash")
            .setShortLabel(getString(DesignR.string.shortcut_toggle_short))
            .setLongLabel(getString(DesignR.string.shortcut_toggle_long))
            .setIcon(IconCompat.createWithResource(this, R.drawable.ic_toggle_all))
            .setIntent(
                Intent(Intents.ACTION_TOGGLE_CLASH)
                    .setClassName(this, ExternalControlActivity::class.java.name)
                    .addFlags(flags)
            )
            .setRank(0)
            .build()

        val start = ShortcutInfoCompat.Builder(this, "start_clash")
            .setShortLabel(getString(DesignR.string.shortcut_start_short))
            .setLongLabel(getString(DesignR.string.shortcut_start_long))
            .setIcon(IconCompat.createWithResource(this, R.drawable.ic_toggle_on))
            .setIntent(
                Intent(Intents.ACTION_START_CLASH)
                    .setClassName(this, ExternalControlActivity::class.java.name)
                    .addFlags(flags)
            )
            .setRank(1)
            .build()

        val stop = ShortcutInfoCompat.Builder(this, "stop_clash")
            .setShortLabel(getString(DesignR.string.shortcut_stop_short))
            .setLongLabel(getString(DesignR.string.shortcut_stop_long))
            .setIcon(IconCompat.createWithResource(this, R.drawable.ic_toggle_off))
            .setIntent(
                Intent(Intents.ACTION_STOP_CLASH)
                    .setClassName(this, ExternalControlActivity::class.java.name)
                    .addFlags(flags)
            )
            .setRank(2)
            .build()

        ShortcutManagerCompat.setDynamicShortcuts(this, listOf(toggle, start, stop))
    }
}
