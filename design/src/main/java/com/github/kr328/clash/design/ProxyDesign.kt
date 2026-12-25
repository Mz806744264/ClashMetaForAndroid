package com.github.kr328.clash.design

import android.content.Context
import android.content.res.ColorStateList
import android.view.View
import android.graphics.Typeface
import android.widget.TextView
import android.widget.Toast
import androidx.viewpager2.widget.ViewPager2
import com.github.kr328.clash.core.model.Proxy
import com.github.kr328.clash.core.model.TunnelState
import com.github.kr328.clash.design.adapter.ProxyAdapter
import com.github.kr328.clash.design.adapter.ProxyPageAdapter
import com.github.kr328.clash.design.component.ProxyMenu
import com.github.kr328.clash.design.component.ProxyViewConfig
import com.github.kr328.clash.design.databinding.DesignProxyBinding
import com.github.kr328.clash.design.model.ProxyState
import com.github.kr328.clash.design.store.UiStore
import com.github.kr328.clash.design.util.applyFrom
import com.github.kr328.clash.design.util.layoutInflater
import com.github.kr328.clash.design.util.resolveThemedColor
import com.github.kr328.clash.design.util.root
import com.google.android.material.tabs.TabLayoutMediator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class ProxyDesign(
    context: Context,
    overrideMode: TunnelState.Mode?,
    groupNames: List<String>,
    uiStore: UiStore,
) : Design<ProxyDesign.Request>(context) {
    sealed class Request {
        object ReloadAll : Request()
        object ReLaunch : Request()

        data class PatchMode(val mode: TunnelState.Mode?) : Request()
        data class RegionFilter(val region: String) : Request()
        data class ProfileFilter(val profile: String) : Request()
        data class Reload(val index: Int) : Request()
        data class Select(val index: Int, val name: String) : Request()
        data class UrlTest(val index: Int) : Request()
        data class SmartPick(val index: Int) : Request()
        object DetectClean : Request()
        data class LongSelect(val index: Int, val name: String) : Request()
    }

    private val binding = DesignProxyBinding
        .inflate(context.layoutInflater, context.root, false)

    private var config = ProxyViewConfig(context, uiStore.proxyLine)

    private val menu: ProxyMenu by lazy {
        ProxyMenu(context, binding.menuView, overrideMode, uiStore, requests) {
            config.proxyLine = uiStore.proxyLine
        }
    }

    private val adapter: ProxyPageAdapter
        get() = binding.pagesView.adapter!! as ProxyPageAdapter

    private var horizontalScrolling = false
    private val verticalBottomScrolled: Boolean
        get() = adapter.states[binding.pagesView.currentItem].bottom
    private var urlTesting: Boolean
        get() = adapter.states[binding.pagesView.currentItem].urlTesting
        set(value) {
            adapter.states[binding.pagesView.currentItem].urlTesting = value
        }

    override val root: View = binding.root

    suspend fun updateGroup(
        position: Int,
        proxies: List<Proxy>,
        selectable: Boolean,
        parent: ProxyState,
        links: Map<String, ProxyState>
    ) {
        adapter.updateAdapter(position, proxies, selectable, parent, links)

        adapter.states[position].urlTesting = false

        updateUrlTestButtonStatus()
    }

    suspend fun requestRedrawVisible() {
        withContext(Dispatchers.Main) {
            adapter.requestRedrawVisible()
        }
    }

    suspend fun setRegionFilter(regions: List<Pair<String, Int>>, selected: String) {
        withContext(Dispatchers.Main) {
            val container = binding.regionFilterView
            container.removeAllViews()
            val density = context.resources.displayMetrics.density
            fun dp(v: Int) = (v * density).toInt()
            regions.forEach { (region, count) ->
                val chip = TextView(context).apply {
                    text = "$region $count"
                    textSize = 13f
                    setPadding(dp(12), dp(6), dp(12), dp(6))
                    isClickable = true
                    isFocusable = true
                    if (region == selected) {
                        typeface = Typeface.DEFAULT_BOLD
                        setTextColor(context.resolveThemedColor(com.google.android.material.R.attr.colorPrimary))
                    }
                    setOnClickListener {
                        requests.trySend(Request.RegionFilter(region))
                    }
                }
                val params = android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                )
                params.marginEnd = dp(4)
                container.addView(chip, params)
            }
        }
    }

    suspend fun setProfileFilter(profiles: List<Pair<String, Int>>, selected: String) {
        withContext(Dispatchers.Main) {
            val container = binding.profileFilterView
            container.removeAllViews()
            val density = context.resources.displayMetrics.density
            fun dp(v: Int) = (v * density).toInt()
            profiles.forEach { (profile, count) ->
                val chip = TextView(context).apply {
                    text = "$profile $count"
                    textSize = 13f
                    setPadding(dp(12), dp(6), dp(12), dp(6))
                    isClickable = true
                    isFocusable = true
                    if (profile == selected) {
                        typeface = Typeface.DEFAULT_BOLD
                        setTextColor(context.resolveThemedColor(com.google.android.material.R.attr.colorPrimary))
                    }
                    setOnClickListener {
                        requests.trySend(Request.ProfileFilter(profile))
                    }
                }
                val params = android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                )
                params.marginEnd = dp(4)
                container.addView(chip, params)
            }
        }
    }

    suspend fun setActions() {
        withContext(Dispatchers.Main) {
            val container = binding.actionView
            container.removeAllViews()
            val density = context.resources.displayMetrics.density
            fun dp(v: Int) = (v * density).toInt()
            val actions = listOf(
                "智能选最优" to {
                    requests.trySend(Request.SmartPick(binding.pagesView.currentItem))
                },
                "检测干净度" to { requests.trySend(Request.DetectClean) },
                "长按节点=收藏" to {
                    Toast.makeText(context, "长按任意节点收藏/取消，收藏的置顶显示", Toast.LENGTH_SHORT).show()
                },
            )
            actions.forEach { (label, action) ->
                val chip = TextView(context).apply {
                    text = label
                    textSize = 13f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(context.resolveThemedColor(com.google.android.material.R.attr.colorPrimary))
                    setPadding(dp(12), dp(6), dp(12), dp(6))
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { action() }
                }
                val params = android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                )
                params.marginEnd = dp(4)
                container.addView(chip, params)
            }
        }
    }

    suspend fun showOfflineBanner(message: String, onClick: (() -> Unit)? = null) {
        withContext(Dispatchers.Main) {
            binding.offlineBannerView.text = message
            binding.offlineBannerView.visibility = View.VISIBLE
            binding.urlTestFloatView.visibility = View.GONE
            if (onClick != null) {
                binding.offlineBannerView.isClickable = true
                binding.offlineBannerView.setOnClickListener { onClick() }
            }
        }
    }

    /** 干净度检测进度条（百分比实时更新），复用横幅区，不遮列表第一排（头部高度动态留白）。 */
    suspend fun showCleanProgress(text: String) {
        withContext(Dispatchers.Main) {
            binding.offlineBannerView.text = text
            binding.offlineBannerView.visibility = View.VISIBLE
            binding.offlineBannerView.isClickable = false
            binding.offlineBannerView.setOnClickListener(null)
        }
    }

    suspend fun hideCleanProgress(restoreText: String?) {
        withContext(Dispatchers.Main) {
            if (restoreText == null) {
                binding.offlineBannerView.visibility = View.GONE
            } else {
                binding.offlineBannerView.text = restoreText
                binding.offlineBannerView.visibility = View.VISIBLE
            }
        }
    }

    suspend fun showModeSwitchTips() {
        withContext(Dispatchers.Main) {
            Toast.makeText(context, R.string.mode_switch_tips, Toast.LENGTH_LONG).show()
        }
    }

    init {
        binding.self = this

        binding.activityBarLayout.applyFrom(context)

        binding.menuView.setOnClickListener {
            menu.show()
        }

        if (groupNames.isEmpty()) {
            binding.emptyView.visibility = View.VISIBLE

            binding.urlTestView.visibility = View.GONE
            binding.tabLayoutView.visibility = View.GONE
            binding.elevationView.visibility = View.GONE
            binding.pagesView.visibility = View.GONE
            binding.urlTestFloatView.visibility = View.GONE
        } else {
            binding.urlTestFloatView.supportImageTintList = ColorStateList.valueOf(
                context.resolveThemedColor(com.google.android.material.R.attr.colorOnPrimary)
            )

            binding.pagesView.apply {
                adapter = ProxyPageAdapter(
                    surface,
                    config,
                    List(groupNames.size) { index ->
                        ProxyAdapter(
                            config,
                            { name -> requests.trySend(Request.Select(index, name)) },
                            { name -> requests.trySend(Request.LongSelect(index, name)) }
                        )
                    }
                ) {
                    if (it == currentItem)
                        updateUrlTestButtonStatus()
                }

                registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
                    override fun onPageScrollStateChanged(state: Int) {
                        horizontalScrolling = state != ViewPager2.SCROLL_STATE_IDLE

                        updateUrlTestButtonStatus()
                    }

                    override fun onPageSelected(position: Int) {
                        uiStore.proxyLastGroup = groupNames[position]
                    }
                })
            }

            TabLayoutMediator(binding.tabLayoutView, binding.pagesView) { tab, index ->
                tab.text = groupNames[index]
            }.attach()

            // 头部（标题+页签+横幅+筛选条）实际高度下发给列表顶部留白，第一排不被遮
            binding.headerContainer.addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
                val headerHeight = bottom - top
                if (headerHeight > 0) {
                    adapter.setTopInset(
                        (headerHeight - surface.insets.top).coerceAtLeast(0)
                    )
                }
            }

            val initialPosition = groupNames.indexOf(uiStore.proxyLastGroup)

            binding.pagesView.post {
                if (initialPosition > 0)
                    binding.pagesView.setCurrentItem(initialPosition, false)
            }
        }
    }

    fun requestUrlTesting() {
        urlTesting = true

        requests.trySend(Request.UrlTest(binding.pagesView.currentItem))

        updateUrlTestButtonStatus()
    }

    private fun updateUrlTestButtonStatus() {
        if (verticalBottomScrolled || horizontalScrolling || urlTesting) {
            binding.urlTestFloatView.hide()
        } else {
            binding.urlTestFloatView.show()
        }

        if (urlTesting) {
            binding.urlTestView.visibility = View.GONE
            binding.urlTestProgressView.visibility = View.VISIBLE
        } else {
            binding.urlTestView.visibility = View.VISIBLE
            binding.urlTestProgressView.visibility = View.GONE
        }
    }
}