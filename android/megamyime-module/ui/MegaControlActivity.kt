package com.osfans.trime.mega.ui

import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.osfans.trime.core.data.DataManager
import com.osfans.trime.daemon.RimeDaemon
import com.osfans.trime.mega.cloud.MegaPackUpdater
import com.osfans.trime.mega.cloud.MegaServerConfig
import com.osfans.trime.mega.cloud.MegaSyncManager
import kotlinx.coroutines.launch

/**
 * megaMyIME 原生一体化控制中心（对齐 osfans/trime v3.3.13 API）。
 *
 * 聚合所有高频操作：
 * - 一键从私有服务器拉取最新热词/词库并自动部署（373M 模型仅首次下载）
 * - 原生「电脑 ↔ 手机双端词库互通」总开关 + 立即同步按钮
 * - 私有服务器地址与 Token 配置
 */
class MegaControlActivity : AppCompatActivity() {

    private lateinit var config: MegaServerConfig
    private lateinit var statusView: TextView
    private lateinit var progressBar: ProgressBar
    private val rimeSession by lazy { RimeDaemon.createSession(SESSION_NAME) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "megaMyIME 云词库与双端互通"
        config = MegaServerConfig(this)

        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = ScrollView(this)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad * 2)
        }
        root.addView(container)

        fun addTitle(text: String) {
            container.addView(
                TextView(this).apply {
                    this.text = text
                    textSize = 18f
                    setPadding(0, pad, 0, pad / 2)
                },
            )
        }

        fun addNote(text: String): TextView = TextView(this).apply {
            this.text = text
            textSize = 13f
            alpha = 0.75f
            setPadding(0, 0, 0, pad / 2)
            container.addView(this)
        }

        // ===== 1. 词库与热词更新 =====
        addTitle("词库与每日热词")
        val versionNote = addNote(
            "当前版本：${config.installedVersion.ifBlank { "尚未拉取" }} · 373M 语法模型仅首次下载",
        )

        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        container.addView(progressBar)

        statusView = addNote("就绪")

        val updateBtn = Button(this).apply {
            text = "一键更新词库 / 热词并部署"
            setOnClickListener {
                isEnabled = false
                lifecycleScope.launch {
                    try {
                        val updater = MegaPackUpdater(
                            config = config,
                            rimeUserDir = DataManager.userDataDir,
                            onDeployRequested = {
                                rimeSession.runOnReady {
                                    deploy()
                                    // 自动清理同文旧繁体方案，锁定万象 26 键/九键并强制默认简体中文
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
                                statusView.text = stage
                                progressBar.progress = pct
                            }
                        }
                        versionNote.text = "当前版本：${res.version} · 热词 ${res.hotwordCount} 条"
                        statusView.text = res.message
                        Toast.makeText(this@MegaControlActivity, res.message, Toast.LENGTH_LONG).show()
                    } catch (e: Exception) {
                        val msg = "更新失败：${e.message}"
                        statusView.text = msg
                        Toast.makeText(this@MegaControlActivity, msg, Toast.LENGTH_LONG).show()
                    } finally {
                        isEnabled = true
                    }
                }
            }
        }
        container.addView(updateBtn)

        // ===== 2. 电脑 ↔ 手机双端互通开关 =====
        addTitle("电脑 ↔ 手机词库互通")
        addNote("仅同步你个人学到的词频与固定短语，绝不上传任何按键。关闭后零联网请求。")

        val syncSwitch = Switch(this).apply {
            text = "开启双端词库互通"
            isChecked = config.syncEnabled
            textSize = 15f
            setPadding(0, pad / 2, 0, pad / 2)
            setOnCheckedChangeListener { _, checked ->
                config.syncEnabled = checked
                Toast.makeText(
                    this@MegaControlActivity,
                    if (checked) "已开启双端词库互通" else "已关闭双端互通（纯离线）",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
        container.addView(syncSwitch)

        val syncNowBtn = Button(this).apply {
            text = "立即同步一次个人词库"
            setOnClickListener {
                isEnabled = false
                statusView.text = "正在与私有服务器合并个人词库..."
                lifecycleScope.launch {
                    try {
                        val mgr = MegaSyncManager(
                            config = config,
                            rimeUserDir = DataManager.userDataDir,
                            onRimeSyncRequested = { rimeSession.runOnReady { syncUserData() } },
                        )
                        val res = mgr.syncNow(force = true)
                        statusView.text = res.message
                        Toast.makeText(this@MegaControlActivity, res.message, Toast.LENGTH_LONG).show()
                    } catch (e: Exception) {
                        val msg = "同步失败：${e.message}"
                        statusView.text = msg
                        Toast.makeText(this@MegaControlActivity, msg, Toast.LENGTH_LONG).show()
                    } finally {
                        isEnabled = true
                    }
                }
            }
        }
        container.addView(syncNowBtn)

        // ===== 3. 私有服务器配置 =====
        addTitle("私有服务器设置")
        val packInput = EditText(this).apply {
            hint = "词库包地址"
            setText(config.packBaseUrl)
            inputType = InputType.TYPE_TEXT_VARIATION_URI
        }
        val syncInput = EditText(this).apply {
            hint = "同步 API 地址"
            setText(config.syncBaseUrl)
            inputType = InputType.TYPE_TEXT_VARIATION_URI
        }
        val tokenInput = EditText(this).apply {
            hint = "同步 Token（来自服务器 sync.env）"
            setText(config.syncToken)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val deviceInput = EditText(this).apply {
            hint = "本机设备 ID（默认 android-phone）"
            setText(config.deviceId)
        }
        container.addView(packInput)
        container.addView(syncInput)
        container.addView(tokenInput)
        container.addView(deviceInput)

        val saveBtn = Button(this).apply {
            text = "保存服务器设置"
            gravity = Gravity.CENTER
            setOnClickListener {
                config.packBaseUrl = packInput.text.toString()
                config.syncBaseUrl = syncInput.text.toString()
                config.syncToken = tokenInput.text.toString()
                config.deviceId = deviceInput.text.toString().ifBlank { MegaServerConfig.DEFAULT_DEVICE_ID }
                Toast.makeText(this@MegaControlActivity, "已保存设置", Toast.LENGTH_SHORT).show()
            }
        }
        container.addView(saveBtn)

        setContentView(root)
    }

    override fun onDestroy() {
        RimeDaemon.destroySession(SESSION_NAME)
        super.onDestroy()
    }

    companion object {
        private const val SESSION_NAME = "MegaControlActivity"
    }
}
