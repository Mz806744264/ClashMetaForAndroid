package com.github.kr328.clash

import android.Manifest.permission.INTERNET
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import androidx.core.content.getSystemService
import com.github.kr328.clash.design.AccessControlDesign
import com.github.kr328.clash.design.model.AppInfo
import com.github.kr328.clash.design.util.toAppInfo
import com.github.kr328.clash.service.model.AccessControlMode
import com.github.kr328.clash.service.store.ServiceStore
import com.github.kr328.clash.util.AccessControlLogic
import com.github.kr328.clash.util.startClashService
import com.github.kr328.clash.util.stopClashService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext

class AccessControlActivity : BaseActivity<AccessControlDesign>() {
    override suspend fun main() {
        val service = ServiceStore(this)

        val selected = withContext(Dispatchers.IO) {
            service.accessControlPackages.toMutableSet()
        }
        val initialPackages = selected.toSet()
        val initialMode = service.accessControlMode
        var mode = initialMode

        defer {
            withContext(Dispatchers.IO) {
                val changed = AccessControlLogic.hasChanged(
                    initialMode, mode, initialPackages, selected
                )
                service.accessControlPackages = selected
                service.accessControlMode = mode
                if (clashRunning && changed) {
                    stopClashService()
                    while (clashRunning) {
                        delay(200)
                    }
                    startClashService()
                }
            }
        }

        // 默认显示系统应用，避免 Gemini 等预装应用在列表里找不到；菜单里仍可临时隐藏
        uiStore.accessControlSystemApp = true

        val design = AccessControlDesign(this, uiStore, selected)

        setContentDesign(design)

        // 顶部明示当前模式与勾选含义；三按钮可直接切模式，
        // 在“全部走代理”下勾选任一应用会自动切到“仅勾选走”。
        // 退出本页保存，连接中会自动重启连接生效。
        suspend fun updateModeHint() {
            design.setModeHint(
                when (mode) {
                    AccessControlMode.AcceptAll ->
                        "当前模式：全部应用走代理，没勾选的也会走。" +
                            "勾选任一应用会自动切到“仅勾选走”；也可点下面按钮切模式。" +
                            "卸载重装后会重置回全部走代理。"
                    AccessControlMode.AcceptSelected ->
                        if (selected.isEmpty())
                            "当前模式：仅勾选的应用走代理，但已勾 0 个，" +
                                "这样没有应用走代理，先勾选要走代理的应用。退出本页保存生效。"
                        else
                            "当前模式：仅勾选的应用走代理（已勾 ${selected.size} 个），" +
                                "没勾的不走。退出本页保存，连接中会自动重启生效。"
                    AccessControlMode.DenySelected ->
                        "当前模式：勾选的应用不走代理（已勾 ${selected.size} 个），" +
                            "其余应用走代理。退出本页保存，连接中会自动重启生效。"
                },
                modeIndex = when (mode) {
                    AccessControlMode.AcceptAll -> 0
                    AccessControlMode.AcceptSelected -> 1
                    AccessControlMode.DenySelected -> 2
                }
            )
        }

        updateModeHint()

        design.requests.send(AccessControlDesign.Request.ReloadApps)

        while (isActive) {
            select<Unit> {
                events.onReceive {

                }
                design.requests.onReceive {
                    when (it) {
                        AccessControlDesign.Request.ReloadApps -> {
                            design.patchApps(loadApps(selected))
                        }

                        AccessControlDesign.Request.SelectAll -> {
                            val all = withContext(Dispatchers.Default) {
                                design.apps.map(AppInfo::packageName)
                            }

                            selected.clear()
                            selected.addAll(all)

                            design.rebindAll()
                            updateModeHint()
                        }

                        AccessControlDesign.Request.SelectNone -> {
                            selected.clear()

                            design.rebindAll()
                            updateModeHint()
                        }

                        AccessControlDesign.Request.SelectInvert -> {
                            val all = withContext(Dispatchers.Default) {
                                design.apps.map(AppInfo::packageName).toSet() - selected
                            }

                            selected.clear()
                            selected.addAll(all)

                            design.rebindAll()
                            updateModeHint()
                        }

                        AccessControlDesign.Request.Import -> {
                            val clipboard = getSystemService<ClipboardManager>()
                            val data = clipboard?.primaryClip

                            if (data != null && data.itemCount > 0) {
                                val packages = data.getItemAt(0).text.split("\n").toSet()
                                val all = design.apps.map(AppInfo::packageName).intersect(packages)

                                selected.clear()
                                selected.addAll(all)
                            }

                            design.rebindAll()
                            updateModeHint()
                        }

                        AccessControlDesign.Request.Export -> {
                            val clipboard = getSystemService<ClipboardManager>()

                            val data = ClipData.newPlainText(
                                "packages",
                                selected.joinToString("\n")
                            )

                            clipboard?.setPrimaryClip(data)
                        }

                        AccessControlDesign.Request.ModeAcceptAll -> {
                            mode = AccessControlMode.AcceptAll
                            updateModeHint()
                        }

                        AccessControlDesign.Request.ModeAcceptSelected -> {
                            mode = AccessControlMode.AcceptSelected
                            updateModeHint()
                        }

                        AccessControlDesign.Request.ModeDenySelected -> {
                            mode = AccessControlMode.DenySelected
                            updateModeHint()
                        }

                        AccessControlDesign.Request.AppChecked -> {
                            val next = AccessControlLogic.modeAfterCheck(mode)
                            if (next != mode) {
                                mode = next
                            }
                            updateModeHint()
                        }
                    }
                }
            }
        }
    }

    private suspend fun loadApps(selected: Set<String>): List<AppInfo> =
        withContext(Dispatchers.IO) {
            val reverse = uiStore.accessControlReverse
            val sort = uiStore.accessControlSort
            val systemApp = uiStore.accessControlSystemApp

            val base = compareByDescending<AppInfo> { it.packageName in selected }
            val comparator = if (reverse) base.thenDescending(sort) else base.then(sort)

            val pm = packageManager
            val packages = pm.getInstalledPackages(PackageManager.GET_PERMISSIONS)

            packages.asSequence()
                .filter {
                    it.packageName != packageName
                }
                .filter {
                    it.applicationInfo != null
                }
                .filter {
                    it.requestedPermissions?.contains(INTERNET) == true || it.applicationInfo!!.uid < android.os.Process.FIRST_APPLICATION_UID
                }
                .filter {
                    systemApp || !it.isSystemApp
                }
                .map {
                    it.toAppInfo(pm)
                }
                .sortedWith(comparator)
                .toList()
        }

    private val PackageInfo.isSystemApp: Boolean
        get() {
            return applicationInfo?.flags?.and(ApplicationInfo.FLAG_SYSTEM) != 0
        }
}