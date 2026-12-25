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

/**
 * 订阅导入/更新失败说人话：分类给出中文大白话和下一步动作，
 * 不在提示里显示订阅链接全文，原始错误在「详情」里看（链接已脱敏）。
 */
suspend fun Design<*>.showProfileErrorToast(exception: Exception) {
    showProfileErrorToast(exception.message)
}

suspend fun Design<*>.showProfileErrorToast(reason: String?, profileName: String? = null) {
    val raw = reason.orEmpty()
    val zh = java.util.Locale.getDefault().language == "zh"
    val friendly = classifyProfileError(raw, context.isVpnActive(), zh)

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
