package com.github.kr328.clash.util

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** V2 本地存储：全部只存手机。链式凭据只存本机 prefs，不进日志/备份。 */
class V2Store(context: Context) {
    private val prefs = context.getSharedPreferences("xiaoji_v2", Context.MODE_PRIVATE)

    var adBlock: Boolean
        get() = prefs.getBoolean("adblock", false)
        set(v) = prefs.edit().putBoolean("adblock", v).apply()
    var lanShare: Boolean
        get() = prefs.getBoolean("lan", false)
        set(v) = prefs.edit().putBoolean("lan", v).apply()
    var autoSwitch: Boolean
        get() = prefs.getBoolean("auto_switch", true)
        set(v) = prefs.edit().putBoolean("auto_switch", v).apply()

    fun chain(): ChainConfig? {
        val server = prefs.getString("chain_server", "") ?: ""
        if (server.isBlank()) return null
        return ChainConfig(
            name = prefs.getString("chain_name", "链式·落地") ?: "链式·落地",
            server = server,
            port = prefs.getInt("chain_port", 0),
            username = prefs.getString("chain_user", "") ?: "",
            password = prefs.getString("chain_pass", "") ?: "",
            frontGroup = prefs.getString("chain_front", "") ?: "",
        )
    }

    fun saveChain(c: ChainConfig?) {
        val e = prefs.edit()
        if (c == null) {
            e.remove("chain_server").remove("chain_port")
                .remove("chain_user").remove("chain_pass").remove("chain_front")
        } else {
            e.putString("chain_name", c.name).putString("chain_server", c.server)
                .putInt("chain_port", c.port).putString("chain_user", c.username)
                .putString("chain_pass", c.password).putString("chain_front", c.frontGroup)
        }
        e.apply()
    }

    fun favorites(): MutableSet<String> =
        (prefs.getString("favorites", "") ?: "").lines()
            .filter { it.isNotBlank() }.toMutableSet()

    fun toggleFavorite(name: String): Boolean {
        val fav = favorites()
        val added = if (name in fav) { fav.remove(name); false } else { fav.add(name); true }
        prefs.edit().putString("favorites", fav.joinToString("\n")).apply()
        return added
    }

    fun recents(): List<String> =
        (prefs.getString("recents", "") ?: "").lines().filter { it.isNotBlank() }

    fun pushRecent(name: String) {
        val list = (listOf(name) + recents().filter { it != name }).take(10)
        prefs.edit().putString("recents", list.joinToString("\n")).apply()
    }

    fun cleanCache(): Map<String, CleanInfo> =
        parseCleanCache(prefs.getString("clean_cache", ""))

    fun saveCleanCache(cache: Map<String, CleanInfo>) {
        prefs.edit().putString("clean_cache", serializeCleanCache(cache)).apply()
    }

    fun history(): MutableMap<String, Pair<Int, Int>> =
        parseHistory(prefs.getString("history", ""))

    fun recordHistory(results: Map<String, Boolean>) {
        val h = history()
        for ((name, ok) in results) {
            val (s, t) = h[name] ?: (0 to 0)
            // 只保留最近约 20 次权重，防旧数据压死新表现
            val ns = if (t >= 20) (s * 19 / 20) else s
            val nt = if (t >= 20) 19 else t
            h[name] = (ns + if (ok) 1 else 0) to (nt + 1)
        }
        prefs.edit().putString("history", serializeHistory(h)).apply()
    }
}

fun todayText(): String =
    SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

fun nowText(): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())

/** 简单 GET，失败抛异常由调用方说人话。 */
fun httpGetText(url: String, timeoutMs: Int = 10000): String {
    val conn = URL(url).openConnection() as HttpURLConnection
    conn.connectTimeout = timeoutMs
    conn.readTimeout = timeoutMs
    conn.setRequestProperty("User-Agent", "xiaoji-jiasu")
    try {
        if (conn.responseCode !in 200..299)
            throw IllegalStateException("接口返回 ${conn.responseCode}")
        return conn.inputStream.bufferedReader().readText()
    } finally {
        conn.disconnect()
    }
}

/**
 * 查单个 IP 干净度（ip-api 免费接口，实测可用，限 45 次/分钟，调用方限速）。
 * 只发节点 IP，不发订阅/密码。查不到返回 null。
 */
fun fetchCleanliness(server: String): CleanInfo? {
    val ip = try {
        InetAddress.getByName(server).hostAddress ?: return null
    } catch (e: Exception) {
        return null
    }
    val text = httpGetText(
        "http://ip-api.com/json/$ip?fields=status,country,proxy,hosting,mobile"
    )
    val json = JSONObject(text)
    if (json.optString("status") != "success") return null
    return cleanlinessOf(
        proxy = json.optBoolean("proxy"),
        hosting = json.optBoolean("hosting"),
        mobile = json.optBoolean("mobile"),
        date = todayText(),
        country = json.optString("country"),
    )
}

data class ExitInfo(
    val ip: String, val country: String, val isp: String,
    val kind: String, val checkedAt: String,
)

/** 出口体检：手动点才调用。先查出口 IP，再查住宅/机房。 */
fun fetchExitInfo(): ExitInfo {
    val geo = JSONObject(httpGetText("https://api.ip.sb/geoip"))
    val ip = geo.optString("ip")
    if (ip.isBlank()) throw IllegalStateException("没查到出口 IP")
    var kind = "未知（干净度接口没返回）"
    try {
        val clean = fetchCleanliness(ip)
        if (clean != null) kind = "${clean.kind}·${clean.score}分"
    } catch (e: Exception) {
        // 干净度查不到不影响出口 IP 显示
    }
    return ExitInfo(
        ip = ip,
        country = geo.optString("country"),
        isp = geo.optString("isp").ifBlank { geo.optString("organization") },
        kind = kind,
        checkedAt = nowText(),
    )
}

/** 把 V2 注入（链式/广告/局域网）重新应用到配置文件，订阅更新覆盖后自愈。 */
fun reapplyV2Injections(file: File, store: V2Store) {
    if (!file.isFile) return
    var yaml = healDuplicateTopKeys(file.readText())
    val before = file.readText()
    yaml = injectChain(yaml, store.chain())
    yaml = injectAdBlock(yaml, store.adBlock)
    yaml = injectAllowLan(yaml, store.lanShare)
    if (yaml != before) file.writeText(yaml)
}
