package com.github.kr328.clash

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import com.github.kr328.clash.service.util.importedDir
import com.github.kr328.clash.util.ChainConfig
import com.github.kr328.clash.util.SubInfo
import com.github.kr328.clash.util.V2Store
import com.github.kr328.clash.util.fetchExitInfo
import com.github.kr328.clash.util.formatSubInfo
import com.github.kr328.clash.util.httpGetText
import com.github.kr328.clash.util.isRemoteNewer
import com.github.kr328.clash.util.lanPortOf
import com.github.kr328.clash.util.parseOfflineProxies
import com.github.kr328.clash.util.reapplyV2Injections
import com.github.kr328.clash.util.redactLog
import com.github.kr328.clash.util.validateChain
import com.github.kr328.clash.util.withProfile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface

/** V2 高级功能页：链式/体检/订阅信息/广告拦截/局域网/自动换/更新/脱敏日志。 */
class V2Activity : AppCompatActivity(), CoroutineScope by MainScope() {
    private val store by lazy { V2Store(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "高级功能"
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 32, 48, 32)
        }
        fun label(text: String) = TextView(this).apply {
            this.text = text
            textSize = 15f
            setPadding(0, 24, 0, 8)
        }
        fun button(text: String, action: () -> Unit) = Button(this).apply {
            this.text = text
            setOnClickListener { action() }
        }

        root.addView(label("链式节点（本地生成，不经第三方）"))
        root.addView(button("设置落地 SOCKS5 链式节点") { showChainDialog() })
        root.addView(label("出口与订阅"))
        root.addView(button("出口 IP 体检（点了才联网查）") { checkExit() })
        root.addView(button("订阅到期与剩余流量") { showSubInfo() })
        root.addView(label("开关（改完断开重连生效）"))
        root.addView(button(adBlockText()) { toggleAdBlock() })
        root.addView(button(lanText()) { toggleLan() })
        root.addView(button(autoSwitchText()) { toggleAutoSwitch() })
        root.addView(label("节点"))
        root.addView(button("检测节点干净度（去代理页点）") {
            startActivity(Intent(this, ProxyActivity::class.java))
            toast("在代理页顶部点「检测干净度」，结果缓存在本地，列表打开不联网")
        })
        root.addView(button("收藏与最近用过") { showFavRecent() })
        root.addView(label("维护"))
        root.addView(button("检查更新") { checkUpdate() })
        root.addView(button("导出脱敏日志（打码后分享）") { exportRedactedLog() })

        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onDestroy() {
        cancel()
        super.onDestroy()
    }

    private fun toast(msg: String) =
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    private fun adBlockText() =
        "广告域名拦截：${if (store.adBlock) "开" else "关"}（点一下切换）"

    private fun lanText() =
        "局域网共享：${if (store.lanShare) "开" else "关"}（点一下切换）"

    private fun autoSwitchText() =
        "后台自动换节点：${if (store.autoSwitch) "开" else "关"}（点一下切换）"

    /** 把链式/广告/局域网注入写回当前配置。返回大白话结果。 */
    private suspend fun applyInjections(): String {
        val active = try {
            withProfile { queryActive() }
        } catch (e: Exception) {
            null
        } ?: return "还没导入订阅，先去配置页导入，设置已保存、导入后自动生效"
        if (!active.imported) return "当前配置还没导入完成，设置已保存、导入后自动生效"
        return withContext(Dispatchers.IO) {
            try {
                reapplyV2Injections(
                    importedDir.resolve(active.uuid.toString()).resolve("config.yaml"),
                    store
                )
                "已写入当前配置「${active.name}」，断开重连后生效"
            } catch (e: Exception) {
                "写入配置失败，原配置未改动，稍后再试"
            }
        }
    }

    private fun refreshButtons() {
        recreate()
    }

    // ---------- 1. 链式节点 ----------
    private fun showChainDialog() {
        val existing = store.chain()
        fun field(hint: String, value: String, password: Boolean = false) =
            EditText(this).apply {
                this.hint = hint
                setText(value)
                setSingleLine(true)
                if (password) inputType =
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            }
        val nameF = field("节点名（可改）", existing?.name ?: "链式·落地")
        val serverF = field("落地 SOCKS5 地址（IP 或域名）", existing?.server ?: "")
        val portF = field("端口", existing?.port?.takeIf { it > 0 }?.toString() ?: "")
            .apply { inputType = InputType.TYPE_CLASS_NUMBER }
        val userF = field("账号（没有就空着）", existing?.username ?: "")
        val passF = field("密码（没有就空着）", existing?.password ?: "", true)
        val frontF = field("前置节点组名（空着=直连落地）", existing?.frontGroup ?: "")
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 16, 48, 0)
            addView(TextView(this@V2Activity).apply {
                text = "在你手机本地生成链式节点，不经任何第三方网站。账号密码只存手机本地；" +
                    "导出备份会包含它，备份文件别外发。前置组填现有分组名（如节点选择），" +
                    "流量先走前置节点再到落地出口。"
                textSize = 13f
            })
            listOf(nameF, serverF, portF, userF, passF, frontF).forEach { addView(it) }
        }
        AlertDialog.Builder(this)
            .setTitle("链式节点")
            .setView(box)
            .setPositiveButton("保存并注入") { _, _ ->
                val chain = ChainConfig(
                    name = nameF.text.toString().trim().ifBlank { "链式·落地" },
                    server = serverF.text.toString().trim(),
                    port = portF.text.toString().trim().toIntOrNull() ?: 0,
                    username = userF.text.toString(),
                    password = passF.text.toString(),
                    frontGroup = frontF.text.toString().trim(),
                )
                val error = validateChain(chain)
                if (error != null) {
                    toast(error)
                    return@setPositiveButton
                }
                store.saveChain(chain)
                launch { toast(applyInjections() + "。去代理页「链式出口」组选它") }
            }
            .setNeutralButton("选前置组") { _, _ -> pickFrontGroup(frontF) }
            .setNegativeButton(if (existing != null) "删除链式" else "取消") { _, _ ->
                if (existing != null) {
                    store.saveChain(null)
                    launch { toast("链式节点已删除。" + applyInjections()) }
                }
            }
            .show()
    }

    private fun pickFrontGroup(target: EditText) {
        launch {
            val groups = withContext(Dispatchers.IO) {
                try {
                    val active = withProfile { queryActive() } ?: return@withContext emptyList()
                    parseOfflineProxies(
                        importedDir.resolve(active.uuid.toString()).resolve("config.yaml")
                    )?.groups?.map { it.name } ?: emptyList()
                } catch (e: Exception) {
                    emptyList()
                }
            }
            if (groups.isEmpty()) {
                toast("没读到分组，先导入订阅；也可以手动填组名")
                return@launch
            }
            AlertDialog.Builder(this@V2Activity)
                .setTitle("选前置节点组")
                .setItems(groups.toTypedArray()) { _, which ->
                    target.setText(groups[which])
                    toast("已填前置组「${groups[which]}」，回到上一页点保存")
                    showChainDialogWithFront(groups[which])
                }
                .show()
        }
    }

    private fun showChainDialogWithFront(front: String) {
        val c = store.chain()
        store.saveChain(
            (c ?: ChainConfig(server = "", port = 0)).copy(frontGroup = front)
                .takeIf { it.server.isNotBlank() } ?: c
        )
        toast("前置组已记下：$front。点「设置落地 SOCKS5」继续填地址保存")
    }

    // ---------- 4. 出口体检 ----------
    private fun checkExit() {
        toast("正在查出口，稍等…")
        launch {
            try {
                val info = withContext(Dispatchers.IO) { fetchExitInfo() }
                AlertDialog.Builder(this@V2Activity)
                    .setTitle("出口 IP 体检")
                    .setMessage(
                        "出口 IP：${info.ip}\n地区：${info.country.ifBlank { "未知" }}\n" +
                            "运营商：${info.isp.ifBlank { "未知" }}\n" +
                            "类型：${info.kind}\n检测时间：${info.checkedAt}\n\n" +
                            "没连代理时查到的是你当前网络的出口；连上节点后再查才是节点出口。"
                    )
                    .setPositiveButton("知道了", null)
                    .show()
            } catch (e: Exception) {
                toast("出口体检失败：网络不通或接口忙。先确认能上网，连着代理时换个节点再试")
            }
        }
    }

    // ---------- 5. 订阅到期流量 ----------
    private fun showSubInfo() {
        launch {
            val text = try {
                val profiles = withProfile { queryAll() }.filter { it.imported }
                if (profiles.isEmpty()) "还没有已导入的订阅"
                else profiles.joinToString("\n\n") { p ->
                    val info = if (p.total > 0 || p.expire > 0)
                        SubInfo(p.upload, p.download, p.total, p.expire) else null
                    "「${p.name}」\n" + formatSubInfo(
                        info, System.currentTimeMillis() / 1000
                    )
                }
            } catch (e: Exception) {
                "读取失败，稍后再试"
            }
            AlertDialog.Builder(this@V2Activity)
                .setTitle("订阅到期与剩余流量")
                .setMessage(text + "\n\n数据来自订阅更新时机场返回的信息，更新订阅后刷新。")
                .setPositiveButton("知道了", null)
                .show()
        }
    }

    // ---------- 8/9/2 开关 ----------
    private fun toggleAdBlock() {
        store.adBlock = !store.adBlock
        launch {
            toast(
                (if (store.adBlock) "广告拦截已开（内置精简规则，误拦网站就关掉）。"
                else "广告拦截已关。") + applyInjections()
            )
            refreshButtons()
        }
    }

    private fun toggleLan() {
        store.lanShare = !store.lanShare
        launch {
            val msg = applyInjections()
            if (store.lanShare) {
                val ip = withContext(Dispatchers.IO) { localLanIp() }
                val port = withContext(Dispatchers.IO) {
                    try {
                        val active = withProfile { queryActive() }
                        if (active != null) lanPortOf(
                            importedDir.resolve(active.uuid.toString())
                                .resolve("config.yaml").readText()
                        ) else 7890
                    } catch (e: Exception) {
                        7890
                    }
                }
                AlertDialog.Builder(this@V2Activity)
                    .setTitle("局域网共享已开")
                    .setMessage(
                        "$msg\n\n同一 WiFi 下的电脑/电视填代理：\n" +
                            "地址 ${ip ?: "（连上 WiFi 后在设置里看手机 IP）"}，端口 $port，类型 HTTP/SOCKS5\n\n" +
                            "风险：同一网络里任何设备都能用你的节点上网，公共 WiFi 不要开，用完记得关。"
                    )
                    .setPositiveButton("知道了", null)
                    .show()
            } else {
                toast("局域网共享已关。$msg")
            }
            refreshButtons()
        }
    }

    private fun localLanIp(): String? {
        return try {
            NetworkInterface.getNetworkInterfaces().toList()
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<Inet4Address>()
                .firstOrNull { !it.isLoopbackAddress && it.isSiteLocalAddress }
                ?.hostAddress
        } catch (e: Exception) {
            null
        }
    }

    private fun toggleAutoSwitch() {
        store.autoSwitch = !store.autoSwitch
        toast(
            if (store.autoSwitch)
                "后台自动换已开：VPN 运行期间监控当前节点，连不上自动换同地区最快的，换了发通知"
            else "后台自动换已关：节点挂了要手动换"
        )
        refreshButtons()
    }

    // ---------- 6. 收藏最近 ----------
    private fun showFavRecent() {
        val fav = store.favorites()
        val recent = store.recents()
        val text = buildString {
            appendLine("收藏（代理页长按节点收藏，收藏的置顶显示）：")
            appendLine(if (fav.isEmpty()) "还没有收藏" else fav.joinToString("\n") { "★ $it" })
            appendLine()
            appendLine("最近用过：")
            appendLine(if (recent.isEmpty()) "还没有记录" else recent.joinToString("\n"))
        }
        AlertDialog.Builder(this)
            .setTitle("收藏与最近用过")
            .setMessage(text)
            .setPositiveButton("知道了", null)
            .show()
    }

    // ---------- 10. 检查更新 ----------
    private fun checkUpdate() {
        toast("正在查新版…")
        launch {
            try {
                val json = withContext(Dispatchers.IO) {
                    JSONObject(
                        httpGetText(
                            "https://api.github.com/repos/Mz806744264/ClashMetaForAndroid/commits/main"
                        )
                    )
                }
                val dateText = json.optJSONObject("commit")
                    ?.optJSONObject("committer")?.optString("date") ?: ""
                val remoteMs = try {
                    java.time.Instant.parse(dateText).toEpochMilli()
                } catch (e: Exception) {
                    0L
                }
                val localMs = packageManager.getPackageInfo(packageName, 0).lastUpdateTime
                val newer = remoteMs > 0 && isRemoteNewer(remoteMs, localMs)
                AlertDialog.Builder(this@V2Activity)
                    .setTitle("检查更新")
                    .setMessage(
                        if (newer)
                            "仓库里有比你手机上更新的版本。让小吉发你新包覆盖安装即可（签名固定，不丢配置）。"
                        else "你手机上已是最新版，没有更新的构建。"
                    )
                    .setPositiveButton("打开仓库") { _, _ ->
                        startActivity(
                            Intent(
                                Intent.ACTION_VIEW,
                                Uri.parse("https://github.com/Mz806744264/ClashMetaForAndroid/actions")
                            )
                        )
                    }
                    .setNegativeButton("关闭", null)
                    .show()
            } catch (e: Exception) {
                toast("检查更新失败：网络不通或接口忙，稍后再试")
            }
        }
    }

    // ---------- 11. 脱敏日志 ----------
    private fun exportRedactedLog() {
        launch {
            try {
                val file = withContext(Dispatchers.IO) {
                    val raw = try {
                        val process = Runtime.getRuntime()
                            .exec(arrayOf("logcat", "-d", "-t", "800"))
                        process.inputStream.bufferedReader().readText()
                    } catch (e: Exception) {
                        ""
                    }
                    val text = if (raw.isBlank())
                        "日志为空（系统未保留）。应用版本 ${packageManager.getPackageInfo(packageName, 0).versionName}"
                    else redactLog(raw)
                    File(cacheDir, "xiaoji-log-redacted.txt").apply {
                        writeText("小吉加速脱敏日志（订阅链接/密码/UUID/服务器地址已打码）\n\n$text")
                    }
                }
                val uri = FileProvider.getUriForFile(
                    this@V2Activity, "$packageName.fileprovider", file
                )
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(intent, "分享脱敏日志"))
            } catch (e: Exception) {
                toast("导出日志失败，稍后再试")
            }
        }
    }
}
