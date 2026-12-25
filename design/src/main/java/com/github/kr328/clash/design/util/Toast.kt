package com.github.kr328.clash.design.util

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.github.kr328.clash.design.Design
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.ui.ToastDuration
import com.google.android.material.dialog.MaterialAlertDialogBuilder

suspend fun Design<*>.showExceptionToast(message: CharSequence) {
    showToast(message, ToastDuration.Long) {
        setAction(R.string.detail) {
            MaterialAlertDialogBuilder(it.context)
                .setTitle(R.string.error)
                .setMessage(message)
                .setCancelable(true)
                .setPositiveButton(R.string.ok) { _, _ -> }
                .show()
        }
    }
}

suspend fun Design<*>.showExceptionToast(exception: Exception) {
    showExceptionToast(exception.message ?: "Unknown")
}

private fun Context.isVpnActive(): Boolean {
    return try {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        cm.allNetworks.any { network ->
            cm.getNetworkCapabilities(network)
                ?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        }
    } catch (e: Exception) {
        false
    }
}

private fun sanitizeErrorDetail(raw: String): String {
    return raw.replace(Regex("https?://\\S+"), "[订阅链接已隐藏]")
}

/**
 * 订阅导入/更新失败说人话：分类给出中文大白话和下一步动作，
 * 不在提示里显示订阅链接全文，原始错误在「详情」里看（链接已脱敏）。
 */
suspend fun Design<*>.showProfileErrorToast(exception: Exception) {
    showProfileErrorToast(exception.message)
}

suspend fun Design<*>.showProfileErrorToast(reason: String?, profileName: String? = null) {
    val raw = reason.orEmpty()
    val lower = raw.lowercase()
    val zh = java.util.Locale.getDefault().language == "zh"

    val friendly = when {
        context.isVpnActive() -> if (zh)
            "更新失败：检测到 VPN 正在运行，可能拦住了订阅更新。先关掉正在用的 VPN，再点更新试一次。"
        else
            "Update failed: a VPN is running and may block the subscription update. Turn it off and retry."
        listOf("401", "403", "404", "410", "unauthorized", "forbidden", "not found").any { it in lower } -> if (zh)
            "更新失败：订阅链接可能已失效或过期。去服务商后台重新复制最新订阅链接，再粘贴更新。"
        else
            "Update failed: the subscription link may be invalid or expired. Copy a fresh link and retry."
        listOf("timeout", "timed out", "unknown host", "unreachable", "connect", "network", "eof", "reset").any { it in lower } -> if (zh)
            "更新失败：网络连不上订阅服务器。换个网络（WiFi 和流量互换）再试，或稍后再更新。"
        else
            "Update failed: cannot reach the subscription server. Try another network or retry later."
        listOf("ssl", "certificate", "tls", "handshake").any { it in lower } -> if (zh)
            "更新失败：安全连接校验没通过，可能是订阅服务器证书有问题。稍后再试，持续失败就联系服务商。"
        else
            "Update failed: secure connection check failed. Retry later or contact your provider."
        listOf("parse", "yaml", "invalid", "syntax", "decode", "format").any { it in lower } -> if (zh)
            "更新失败：订阅内容格式不对，可能不是 Clash 配置。确认复制的是 Clash 订阅链接，再重新导入。"
        else
            "Update failed: the subscription content is not a valid Clash config. Check the link type and re-import."
        else -> if (zh)
            "更新失败：先关掉正在用的 VPN、换个网络再试；还不行点「详情」看原因。"
        else
            "Update failed: turn off any running VPN, try another network, or tap Detail."
    }

    val message = if (profileName.isNullOrBlank()) friendly else "「$profileName」$friendly"
    val detail = sanitizeErrorDetail(raw.ifBlank { "Unknown" })

    showToast(message, ToastDuration.Long) {
        setAction(R.string.detail) {
            MaterialAlertDialogBuilder(it.context)
                .setTitle(R.string.error)
                .setMessage(detail)
                .setCancelable(true)
                .setPositiveButton(R.string.ok) { _, _ -> }
                .show()
        }
    }
}
