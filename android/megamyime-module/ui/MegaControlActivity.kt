package com.osfans.trime.mega.ui

import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.osfans.trime.BuildConfig
import com.osfans.trime.core.data.DataManager
import com.osfans.trime.daemon.RimeDaemon
import com.osfans.trime.mega.cloud.MegaAppUpdater
import com.osfans.trime.mega.cloud.MegaPackUpdater
import com.osfans.trime.mega.cloud.MegaServerConfig
import com.osfans.trime.mega.cloud.MegaSyncManager
import kotlinx.coroutines.launch

/**
 * megaMyIME 现代卡片式一体化控制中心（v2.0）。
 *
 * 聚合全部核心能力：
 * 1. 应用内软件版本检查与一键下载安装（无需再去网页手动下包）
 * 2. 分层词库与每日热词一键更新 + 自动锁定万象简体中文
 * 3. 电脑 ↔ 手机双端个人词库互通开关与手动同步
 * 4. 可折叠私有服务器设置区
 */
class MegaControlActivity : AppCompatActivity() {

    private lateinit var config: MegaServerConfig
    private val rimeSession by lazy { RimeDaemon.createSession(SESSION_NAME) }
    private var latestAppCheck: MegaAppUpdater.CheckResult? = null

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun isDark(): Boolean =
        (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    private fun roundedBg(color: Int, radiusDp: Int, strokeColor: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setColor(color)
            if (strokeColor != null) setStroke(dp(1), strokeColor)
        }

    private fun gradientBg(startColor: Int, endColor: Int, radiusDp: Int): GradientDrawable =
        GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(startColor, endColor)).apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()
        config = MegaServerConfig(this)

        val dark = isDark()
        val pageBg = if (dark) Color.parseColor("#0B0F17") else Color.parseColor("#F5F7FC")
        val cardBg = if (dark) Color.parseColor("#131A29") else Color.WHITE
        val cardStroke = if (dark) Color.parseColor("#1F2937") else Color.parseColor("#E6ECF5")
        val fgColor = if (dark) Color.parseColor("#F1F5F9") else Color.parseColor("#0F172A")
        val mutedColor = if (dark) Color.parseColor("#94A3B8") else Color.parseColor("#64748B")
        val accent = if (dark) Color.parseColor("#3B82F6") else Color.parseColor("#2563EB")
        val softBtnBg = if (dark) Color.parseColor("#1E293B") else Color.parseColor("#EFF6FF")
        val inputBg = if (dark) Color.parseColor("#0F172A") else Color.parseColor("#F1F5F9")

        val scroll = ScrollView(this).apply {
            setBackgroundColor(pageBg)
            isFillViewport = true
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(20), dp(16), dp(36))
        }
        scroll.addView(root)

        fun makeCard(): LinearLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(cardBg, 18, cardStroke)
            setPadding(dp(18), dp(16), dp(18), dp(16))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(14) }
            root.addView(this)
        }

        fun makeButton(text: String, primary: Boolean): TextView = TextView(this).apply {
            this.text = text
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(if (primary) Color.WHITE else accent)
            background = roundedBg(if (primary) accent else softBtnBg, 12)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) }
            isClickable = true
            isFocusable = true
        }

        fun makeCardHeader(parent: LinearLayout, title: String, subtitle: String): TextView {
            parent.addView(
                TextView(this).apply {
                    text = title
                    textSize = 16.5f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(fgColor)
                },
            )
            return TextView(this).apply {
                text = subtitle
                textSize = 13f
                setTextColor(mutedColor)
                setPadding(0, dp(3), 0, dp(6))
                parent.addView(this)
            }
        }

        // ===== 顶部品牌 Hero 卡 =====
        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = gradientBg(Color.parseColor("#2563EB"), Color.parseColor("#4F46E5"), 20)
            setPadding(dp(20), dp(18), dp(20), dp(18))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(16) }
        }
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topRow.addView(
            TextView(this).apply {
                text = "← 返回"
                textSize = 14f
                setTextColor(Color.parseColor("#DBEAFE"))
                setPadding(0, 0, dp(12), 0)
                setOnClickListener { finish() }
            },
        )
        topRow.addView(
            TextView(this).apply {
                text = "megaMyIME 控制中心"
                textSize = 19f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE)
            },
        )
        hero.addView(topRow)
        val heroMeta = TextView(this).apply {
            text = "软件 v${BuildConfig.VERSION_NAME} · 词库 ${config.installedVersion.ifBlank { "待初始化" }}"
            textSize = 13f
            setTextColor(Color.parseColor("#E0E7FF"))
            setPadding(0, dp(8), 0, 0)
        }
        hero.addView(heroMeta)
        root.addView(hero)

        // ===== 卡 1：词库与每日热词 =====
        val dictCard = makeCard()
        val dictSub = makeCardHeader(
            dictCard,
            "词库与每日热词",
            "373M 语法模型仅首次下载，日常热词增量秒更 · 自动锁定简体中文",
        )
        val dictProgress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(6) }
        }
        dictCard.addView(dictProgress)

        val dictBtn = makeButton("一键更新词库 / 热词并部署", primary = true)
        dictBtn.setOnClickListener {
            dictBtn.isEnabled = false
            dictBtn.alpha = 0.6f
            dictProgress.visibility = View.VISIBLE
            lifecycleScope.launch {
                try {
                    val updater = MegaPackUpdater(
                        config = config,
                        rimeUserDir = DataManager.userDataDir,
                        onDeployRequested = {
                            rimeSession.runOnReady {
                                deploy()
                                setEnabledSchemata(arrayOf("wanxiang", "wanxiang_t9"))
                                selectSchema("wanxiang")
                                setRuntimeOption("s2s", true)
                                setRuntimeOption("s2t", false)
                                setRuntimeOption("ascii_mode", false)
                                setRuntimeOption("context_reorder", true)
                            }
                        },
                    )
                    val res = updater.checkAndUpdate { stage, pct ->
                        runOnUiThread {
                            dictSub.text = stage
                            dictProgress.progress = pct
                        }
                    }
                    dictSub.text = res.message
                    heroMeta.text = "软件 v${BuildConfig.VERSION_NAME} · 词库 ${res.version}"
                    Toast.makeText(this@MegaControlActivity, res.message, Toast.LENGTH_LONG).show()
                } catch (e: Exception) {
                    val msg = "更新失败：${e.message}"
                    dictSub.text = msg
                    Toast.makeText(this@MegaControlActivity, msg, Toast.LENGTH_LONG).show()
                } finally {
                    dictBtn.isEnabled = true
                    dictBtn.alpha = 1f
                }
            }
        }
        dictCard.addView(dictBtn)

        // ===== 卡 2：App 内检查软件更新与一键安装 =====
        val appCard = makeCard()
        val appSub = makeCardHeader(
            appCard,
            "软件版本更新",
            "当前版本 v${BuildConfig.VERSION_NAME}（点击下方检查并直接下载安装）",
        )
        val appProgress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(6) }
        }
        appCard.addView(appProgress)

        val appUpdater = MegaAppUpdater(config)
        val appBtn = makeButton("检查软件更新", primary = false)

        fun runAppCheck() {
            appBtn.isEnabled = false
            appBtn.alpha = 0.6f
            appSub.text = "正在检查服务器新版本..."
            lifecycleScope.launch {
                try {
                    val res = appUpdater.checkUpdate()
                    latestAppCheck = res
                    appSub.text = res.message
                    if (res.hasUpdate) {
                        val mb = String.format("%.1f MB", res.apkBytes / 1048576.0)
                        appBtn.text = "立即下载并安装 v${res.remoteVersionName} ($mb)"
                        appBtn.background = roundedBg(accent, 12)
                        appBtn.setTextColor(Color.WHITE)
                    } else {
                        appBtn.text = "重新检查更新"
                    }
                } catch (e: Exception) {
                    appSub.text = "检查更新失败：${e.message}"
                } finally {
                    appBtn.isEnabled = true
                    appBtn.alpha = 1f
                }
            }
        }

        appBtn.setOnClickListener {
            val check = latestAppCheck
            if (check != null && check.hasUpdate) {
                appBtn.isEnabled = false
                appBtn.alpha = 0.6f
                appProgress.visibility = View.VISIBLE
                appSub.text = "正在下载新版安装包..."
                lifecycleScope.launch {
                    try {
                        val apkFile = appUpdater.downloadApk(this@MegaControlActivity, check) { pct ->
                            runOnUiThread {
                                appProgress.progress = pct
                                appSub.text = "正在下载新版安装包 ($pct%)..."
                            }
                        }
                        appSub.text = "校验通过，正在拉起系统安装器..."
                        val started = appUpdater.launchInstall(this@MegaControlActivity, apkFile)
                        if (!started) {
                            appSub.text = "请先在系统页开启「允许安装应用」，返回后再点一次即可安装"
                            Toast.makeText(
                                this@MegaControlActivity,
                                "请先允许 megaMyIME 安装应用，返回后再点一次",
                                Toast.LENGTH_LONG,
                            ).show()
                        }
                    } catch (e: Exception) {
                        appSub.text = "下载安装失败：${e.message}"
                        Toast.makeText(this@MegaControlActivity, "下载失败：${e.message}", Toast.LENGTH_LONG).show()
                    } finally {
                        appBtn.isEnabled = true
                        appBtn.alpha = 1f
                    }
                }
            } else {
                runAppCheck()
            }
        }
        appCard.addView(appBtn)

        // ===== 卡 3：电脑 ↔ 手机双端词库互通 =====
        val syncCard = makeCard()
        val syncSub = makeCardHeader(
            syncCard,
            "电脑 ↔ 手机词库互通",
            "仅同步你学到的词频与固定短语，绝不上传按键；关掉后零联网",
        )
        val syncSwitch = Switch(this).apply {
            text = "开启双端词库互通"
            isChecked = config.syncEnabled
            textSize = 15f
            setTextColor(fgColor)
            setPadding(0, dp(6), 0, dp(6))
            setOnCheckedChangeListener { _, checked ->
                config.syncEnabled = checked
                Toast.makeText(
                    this@MegaControlActivity,
                    if (checked) "已开启双端词库互通" else "已关闭双端互通（纯离线）",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
        syncCard.addView(syncSwitch)

        val syncBtn = makeButton("立即同步一次个人词库", primary = false)
        syncBtn.setOnClickListener {
            syncBtn.isEnabled = false
            syncBtn.alpha = 0.6f
            syncSub.text = "正在与私有服务器合并个人词库..."
            lifecycleScope.launch {
                try {
                    val mgr = MegaSyncManager(
                        config = config,
                        rimeUserDir = DataManager.userDataDir,
                        onRimeSyncRequested = { rimeSession.runOnReady { syncUserData() } },
                    )
                    val res = mgr.syncNow(force = true)
                    syncSub.text = res.message
                    Toast.makeText(this@MegaControlActivity, res.message, Toast.LENGTH_LONG).show()
                } catch (e: Exception) {
                    val msg = "同步失败：${e.message}"
                    syncSub.text = msg
                    Toast.makeText(this@MegaControlActivity, msg, Toast.LENGTH_LONG).show()
                } finally {
                    syncBtn.isEnabled = true
                    syncBtn.alpha = 1f
                }
            }
        }
        syncCard.addView(syncBtn)

        // ===== 卡 4：私有服务器设置（默认折叠，保持界面极简） =====
        val cfgCard = makeCard()
        val cfgToggle = TextView(this).apply {
            text = "私有服务器与同步 Token 设置  ▾"
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(fgColor)
            setPadding(0, dp(2), 0, dp(2))
        }
        cfgCard.addView(cfgToggle)

        val cfgBody = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (config.syncToken.isBlank()) View.VISIBLE else View.GONE
            setPadding(0, dp(10), 0, 0)
        }

        fun makeInput(label: String, value: String, inputTypeFlag: Int): EditText {
            cfgBody.addView(
                TextView(this).apply {
                    text = label
                    textSize = 12.5f
                    setTextColor(mutedColor)
                    setPadding(0, dp(8), 0, dp(4))
                },
            )
            return EditText(this).apply {
                setText(value)
                setTextColor(fgColor)
                setHintTextColor(mutedColor)
                textSize = 14f
                inputType = inputTypeFlag
                background = roundedBg(inputBg, 10)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                cfgBody.addView(this)
            }
        }

        val tokenInput = makeInput(
            "双端同步 Token（填入后即可开启互通）",
            config.syncToken,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
        )
        val packInput = makeInput("词库与更新服务器地址", config.packBaseUrl, InputType.TYPE_TEXT_VARIATION_URI)
        val syncInput = makeInput("双端同步 API 地址", config.syncBaseUrl, InputType.TYPE_TEXT_VARIATION_URI)
        val deviceInput = makeInput("本机设备 ID", config.deviceId, InputType.TYPE_CLASS_TEXT)

        val saveBtn = makeButton("保存服务器配置", primary = true)
        saveBtn.setOnClickListener {
            config.syncToken = tokenInput.text.toString()
            config.packBaseUrl = packInput.text.toString()
            config.syncBaseUrl = syncInput.text.toString()
            config.deviceId = deviceInput.text.toString().ifBlank { MegaServerConfig.DEFAULT_DEVICE_ID }
            Toast.makeText(this@MegaControlActivity, "配置已保存", Toast.LENGTH_SHORT).show()
            cfgBody.visibility = View.GONE
        }
        cfgBody.addView(saveBtn)
        cfgCard.addView(cfgBody)

        cfgToggle.setOnClickListener {
            cfgBody.visibility = if (cfgBody.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }

        setContentView(scroll)

        // 打开页面时自动静默检查一次软件更新
        runAppCheck()
    }

    override fun onDestroy() {
        RimeDaemon.destroySession(SESSION_NAME)
        super.onDestroy()
    }

    companion object {
        private const val SESSION_NAME = "MegaControlActivity"
    }
}
