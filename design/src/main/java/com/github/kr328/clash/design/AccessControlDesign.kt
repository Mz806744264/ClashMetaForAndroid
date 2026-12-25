package com.github.kr328.clash.design

import android.content.Context
import android.view.View
import androidx.core.widget.addTextChangedListener
import com.github.kr328.clash.design.adapter.AppAdapter
import com.github.kr328.clash.design.component.AccessControlMenu
import com.github.kr328.clash.design.databinding.DesignAccessControlBinding
import com.github.kr328.clash.design.databinding.DialogSearchBinding
import com.github.kr328.clash.design.dialog.FullScreenDialog
import com.github.kr328.clash.design.model.AppInfo
import com.github.kr328.clash.design.store.UiStore
import com.github.kr328.clash.design.util.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

class AccessControlDesign(
    context: Context,
    uiStore: UiStore,
    private val selected: MutableSet<String>,
) : Design<AccessControlDesign.Request>(context) {
    enum class Request {
        ReloadApps,
        SelectAll,
        SelectNone,
        SelectInvert,
        Import,
        Export,
        ModeAcceptAll,
        ModeAcceptSelected,
        ModeDenySelected,
        AppChecked,
    }

    private val binding = DesignAccessControlBinding
        .inflate(context.layoutInflater, context.root, false)

    private val adapter = AppAdapter(context, selected) {
        requests.trySend(Request.AppChecked)
    }

    private val menu: AccessControlMenu by lazy {
        AccessControlMenu(context, binding.menuView, uiStore, requests)
    }

    val apps: List<AppInfo>
        get() = adapter.apps

    override val root: View
        get() = binding.root

    suspend fun patchApps(apps: List<AppInfo>) {
        adapter.swapDataSet(adapter::apps, apps, false)
        withContext(Dispatchers.Main) {
            binding.appCount = context.getString(R.string.format_app_count, apps.size)
        }
    }

    /** modeIndex: 0=全部走代理，1=仅勾选走，2=勾选不走。 */
    suspend fun setModeHint(text: String, modeIndex: Int = -1) {
        withContext(Dispatchers.Main) {
            binding.modeHintView.text = text
            val buttons = listOf(
                binding.modeAllButton,
                binding.modeSelectedButton,
                binding.modeDenyButton,
            )
            val labels = listOf("全部走代理", "仅勾选走", "勾选不走")
            buttons.forEachIndexed { index, button ->
                val active = index == modeIndex
                button.text = if (active) "✓ ${labels[index]}" else labels[index]
                button.alpha = if (active || modeIndex < 0) 1f else 0.55f
            }
        }
    }

    suspend fun rebindAll() {
        withContext(Dispatchers.Main) {
            adapter.rebindAll()
        }
    }

    init {
        binding.self = this

        binding.activityBarLayout.applyFrom(context)

        binding.mainList.recyclerList.also {
            it.bindAppBarElevation(binding.activityBarLayout)
            it.applyLinearAdapter(context, adapter)
        }

        // 模式横幅实际高度下发列表顶部留白，第一排应用不被遮
        binding.modeBanner.addOnLayoutChangeListener { _, _, _, _, bottom, _, _, _, _ ->
            if (bottom > 0) {
                binding.mainList.recyclerList.setPaddingRelative(
                    0, bottom, 0, surface.insets.bottom
                )
            }
        }

        binding.modeAllButton.setOnClickListener {
            requests.trySend(Request.ModeAcceptAll)
        }
        binding.modeSelectedButton.setOnClickListener {
            requests.trySend(Request.ModeAcceptSelected)
        }
        binding.modeDenyButton.setOnClickListener {
            requests.trySend(Request.ModeDenySelected)
        }

        binding.menuView.setOnClickListener {
            menu.show()
        }

        binding.searchView.setOnClickListener {
            launch {
                try {
                    requestSearch()
                } finally {
                    withContext(NonCancellable) {
                        rebindAll()
                    }
                }
            }
        }
    }

    private suspend fun requestSearch() {
        coroutineScope {
            val binding = DialogSearchBinding
                .inflate(context.layoutInflater, context.root, false)
            val adapter = AppAdapter(context, selected) {
                requests.trySend(Request.AppChecked)
            }
            val dialog = FullScreenDialog(context)
            val filter = Channel<Unit>(Channel.CONFLATED)

            dialog.setContentView(binding.root)

            binding.surface = dialog.surface
            binding.mainList.applyLinearAdapter(context, adapter)
            binding.keywordView.addTextChangedListener {
                filter.trySend(Unit)
            }
            binding.closeView.setOnClickListener {
                dialog.dismiss()
            }

            dialog.setOnDismissListener {
                cancel()
            }

            dialog.setOnShowListener {
                binding.keywordView.requestTextInput()
            }

            dialog.show()

            while (isActive) {
                filter.receive()

                val keyword = binding.keywordView.text?.toString()?.trim() ?: ""

                val apps: List<AppInfo> = if (keyword.isEmpty()) {
                    this@AccessControlDesign.apps
                } else {
                    withContext(Dispatchers.Default) {
                        apps.filter {
                            it.label.contains(keyword, ignoreCase = true) ||
                                    it.packageName.contains(keyword, ignoreCase = true)
                        }
                    }
                }

                adapter.patchDataSet(adapter::apps, apps, false, AppInfo::packageName)

                delay(200)
            }
        }
    }
}