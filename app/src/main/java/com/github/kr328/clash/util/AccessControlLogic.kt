package com.github.kr328.clash.util

import com.github.kr328.clash.service.model.AccessControlMode

/**
 * 分应用代理纯逻辑（可单测）。
 *
 * 背景：默认模式 AcceptAll 表示全部应用走代理，此时在分应用页勾选
 * 只是存名单、不改变实际走代理的应用，用户会以为“没勾的也走代理
 * = 分应用失效”。所以只要用户主动勾选某个应用，就自动切到
 * AcceptSelected（仅勾选走代理），让勾选动作真正生效。
 */
object AccessControlLogic {
    /** 用户勾选一个应用后的模式：全部走 -> 仅勾选走；其余模式不变。 */
    fun modeAfterCheck(current: AccessControlMode): AccessControlMode =
        if (current == AccessControlMode.AcceptAll) AccessControlMode.AcceptSelected else current

    /** 退出分应用页时，模式或名单任一变化都需要保存并重启连接才生效。 */
    fun hasChanged(
        initialMode: AccessControlMode,
        mode: AccessControlMode,
        initialPackages: Set<String>,
        packages: Set<String>,
    ): Boolean = initialMode != mode || initialPackages != packages
}
