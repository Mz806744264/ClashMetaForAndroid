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
import com.github.kr328.clash.core.bridge.*
import kotlinx.coroutines.isActive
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

        val text = buildString {
            appendLine("订阅导入：" + if (active?.imported == true) "正常" else "异常，还没导入订阅，先去配置页导入")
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
    }

    private suspend fun MainDesign.fetchTraffic() {
        withClash {
            setForwarded(queryTrafficTotal())
        }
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
