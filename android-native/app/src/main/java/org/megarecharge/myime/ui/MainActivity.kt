package org.megarecharge.myime.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import org.megarecharge.myime.BuildConfig
import org.megarecharge.myime.MegaApp
import org.megarecharge.myime.data.KeyboardLayoutMode
import org.megarecharge.myime.data.KeyboardThemeId
import org.megarecharge.myime.data.MegaAppUpdater
import org.megarecharge.myime.data.MegaPackUpdater
import org.megarecharge.myime.data.MegaSyncManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MegaTheme {
                MegaMainScreen()
            }
        }
    }
}

@Composable
private fun MegaTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val scheme = if (dark) {
        darkColorScheme(
            primary = Color(0xFF4F8CFF),
            background = Color(0xFF0B0F17),
            surface = Color(0xFF131A29),
            surfaceVariant = Color(0xFF1C2436),
        )
    } else {
        lightColorScheme(
            primary = Color(0xFF2563EB),
            background = Color(0xFFF5F7FC),
            surface = Color(0xFFFFFFFF),
            surfaceVariant = Color(0xFFEFF3FA),
        )
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

private enum class MainTab(val title: String, val icon: ImageVector) {
    HOME("首页", Icons.Rounded.Home),
    KEYBOARD("手感", Icons.Rounded.Keyboard),
    HABIT("习惯", Icons.Rounded.AutoAwesome),
    SYNC("互通", Icons.Rounded.Sync),
}

@Composable
private fun MegaMainScreen() {
    var activeTab by remember { mutableStateOf(MainTab.HOME) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                MainTab.entries.forEach { tab ->
                    NavigationBarItem(
                        selected = activeTab == tab,
                        onClick = { activeTab = tab },
                        icon = { Icon(tab.icon, contentDescription = tab.title) },
                        label = { Text(tab.title, fontWeight = if (activeTab == tab) FontWeight.SemiBold else FontWeight.Normal) },
                    )
                }
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            when (activeTab) {
                MainTab.HOME -> HomeTab()
                MainTab.KEYBOARD -> KeyboardTab()
                MainTab.HABIT -> HabitTab()
                MainTab.SYNC -> SyncTab()
            }
        }
    }
}

@Composable
private fun HomeTab() {
    val ctx = LocalContext.current
    val app = MegaApp.instance
    val prefs = app.prefs
    val scope = rememberCoroutineScope()

    var imeEnabled by remember { mutableStateOf(isImeEnabled(ctx)) }
    var dictReady by remember { mutableStateOf(app.rimeEngine.hasDictReady()) }
    var dictVersion by remember { mutableStateOf(prefs.installedDictVersion) }
    var dictStatus by remember { mutableStateOf(if (dictReady) "词库已就绪（简体中文 + 373M 模型）" else "首次使用请先下载词库与语法模型") }
    var dictProgress by remember { mutableIntStateOf(0) }
    var dictBusy by remember { mutableStateOf(false) }

    var appCheck by remember { mutableStateOf<MegaAppUpdater.CheckResult?>(null) }
    var appStatus by remember { mutableStateOf("当前版本 v${BuildConfig.VERSION_NAME}") }
    var appProgress by remember { mutableIntStateOf(0) }
    var appBusy by remember { mutableStateOf(false) }

    var testInput by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        imeEnabled = isImeEnabled(ctx)
        dictReady = app.rimeEngine.hasDictReady()
        runCatching {
            val res = MegaAppUpdater(prefs).checkUpdate()
            appCheck = res
            appStatus = res.message
        }
    }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // 品牌渐变头卡
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(Brush.linearGradient(listOf(Color(0xFF2563EB), Color(0xFF4F46E5))))
                    .padding(20.dp),
            ) {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Surface(
                            color = Color.White.copy(alpha = 0.2f),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.size(42.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text("M", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold)
                            }
                        }
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text("megaMyIME", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                            Text(
                                "v${BuildConfig.VERSION_NAME} · 离线简体 · 越用越懂你",
                                color = Color.White.copy(alpha = 0.85f),
                                fontSize = 13.sp,
                            )
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StatusPill(if (imeEnabled) "输入法已启用" else "待启用输入法")
                        StatusPill(if (dictReady) "词库 ${dictVersion.ifBlank { "已就绪" }}" else "待下载词库")
                    }
                }
            }
        }

        // 1. 启用与快速切换卡片
        item {
            SectionCard("1. 启用与切换输入法") {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = {
                            ctx.startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(if (imeEnabled) "系统设置" else "去启用输入法")
                    }
                    Button(
                        onClick = {
                            val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                            imm.showInputMethodPicker()
                            imeEnabled = isImeEnabled(ctx)
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("切换为 megaMyIME")
                    }
                }
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = testInput,
                    onValueChange = { testInput = it },
                    label = { Text("在这里直接试打测试（如 weihuquanli）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                )
            }
        }

        // 2. 词库与热词更新卡片
        item {
            SectionCard("2. 词库与每日热词") {
                Text(dictStatus, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (dictBusy || dictProgress in 1..99) {
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = { dictProgress / 100f },
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)),
                    )
                }
                Spacer(Modifier.height(12.dp))
                Button(
                    enabled = !dictBusy,
                    onClick = {
                        dictBusy = true
                        scope.launch {
                            try {
                                val res = MegaPackUpdater(prefs, app.rimeEngine).checkAndUpdate { stage, pct ->
                                    dictStatus = stage
                                    dictProgress = pct
                                }
                                dictReady = app.rimeEngine.hasDictReady()
                                dictVersion = res.version
                                dictStatus = res.message
                                Toast.makeText(ctx, res.message, Toast.LENGTH_LONG).show()
                            } catch (e: Exception) {
                                dictStatus = "更新失败：${e.message}"
                            } finally {
                                dictBusy = false
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text(if (dictReady) "一键更新最新热词与词库" else "首次下载简体词库与 373M 模型")
                }
            }
        }

        // 3. App 内检查软件更新与一键覆盖安装
        item {
            SectionCard("3. 软件版本与自动升级") {
                Text(appStatus, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (appBusy || appProgress in 1..99) {
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = { appProgress / 100f },
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)),
                    )
                }
                Spacer(Modifier.height(12.dp))
                val check = appCheck
                val hasNew = check?.hasUpdate == true
                Button(
                    enabled = !appBusy,
                    colors = if (hasNew) ButtonDefaults.buttonColors() else ButtonDefaults.filledTonalButtonColors(),
                    onClick = {
                        appBusy = true
                        scope.launch {
                            val updater = MegaAppUpdater(prefs)
                            try {
                                if (hasNew && check != null) {
                                    appStatus = "正在下载新版安装包..."
                                    val file = updater.downloadApk(ctx, check) { pct ->
                                        appProgress = pct
                                        appStatus = "正在下载 v${check.remoteVersionName} ($pct%)..."
                                    }
                                    val started = updater.launchInstall(ctx, file)
                                    appStatus = if (started) "校验通过，已拉起系统安装器" else "请允许安装未知应用后返回再点一次"
                                } else {
                                    appStatus = "正在检查服务器版本..."
                                    val res = updater.checkUpdate()
                                    appCheck = res
                                    appStatus = res.message
                                }
                            } catch (e: Exception) {
                                appStatus = "更新失败：${e.message}"
                            } finally {
                                appBusy = false
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text(if (hasNew && check != null) "立即下载并安装 v${check.remoteVersionName}" else "检查软件新版本")
                }
            }
        }
    }
}

@Composable
private fun KeyboardTab() {
    val prefs = MegaApp.instance.prefs
    var layout by remember { mutableStateOf(prefs.layoutMode) }
    var theme by remember { mutableStateOf(prefs.themeId) }
    var heightPct by remember { mutableFloatStateOf(prefs.keyboardHeightPercent.toFloat()) }
    var vibMs by remember { mutableIntStateOf(prefs.vibrationMs) }
    var popup by remember { mutableStateOf(prefs.keyPopupPreview) }
    var spaceCursor by remember { mutableStateOf(prefs.swipeSpaceCursor) }
    var backSwipe by remember { mutableStateOf(prefs.swipeBackspaceDelete) }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            SectionCard("默认键盘布局（键盘工具栏也可一键秒切）") {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    KeyboardLayoutMode.entries.forEach { mode ->
                        FilterChip(
                            selected = layout == mode,
                            onClick = {
                                layout = mode
                                prefs.layoutMode = mode
                            },
                            label = { Text(mode.label) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }

        item {
            SectionCard("外观主题配色") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    KeyboardThemeId.entries.forEach { t ->
                        FilterChip(
                            selected = theme == t,
                            onClick = {
                                theme = t
                                prefs.themeId = t
                            },
                            label = { Text(t.label, fontSize = 12.sp) },
                        )
                    }
                }
            }
        }

        item {
            SectionCard("键盘高度与震动反馈") {
                Text("键盘高度：${heightPct.toInt()}%", fontWeight = FontWeight.Medium)
                Slider(
                    value = heightPct,
                    onValueChange = {
                        heightPct = it
                        prefs.keyboardHeightPercent = it.toInt()
                    },
                    valueRange = 85f..125f,
                )
                Spacer(Modifier.height(6.dp))
                Text("按键震动强度", fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0 to "关", 8 to "轻脆", 16 to "适中", 28 to "强劲").forEach { (ms, label) ->
                        FilterChip(
                            selected = vibMs == ms,
                            onClick = {
                                vibMs = ms
                                prefs.vibrationMs = ms
                            },
                            label = { Text(label) },
                        )
                    }
                }
            }
        }

        item {
            SectionCard("手势与反馈") {
                SettingSwitch("按键放大悬浮预览", "按字母时上方显示放大气泡", popup) {
                    popup = it; prefs.keyPopupPreview = it
                }
                HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
                SettingSwitch("空格左右滑动移光标", "在空格键上左右拖动精细定位光标", spaceCursor) {
                    spaceCursor = it; prefs.swipeSpaceCursor = it
                }
                HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
                SettingSwitch("退格左滑整词删除", "退格键向左一划直接删词或清空编码", backSwipe) {
                    backSwipe = it; prefs.swipeBackspaceDelete = it
                }
            }
        }
    }
}

@Composable
private fun HabitTab() {
    val ctx = LocalContext.current
    val app = MegaApp.instance
    val prefs = app.prefs
    val habit = app.habitEngine

    var learnOn by remember { mutableStateOf(prefs.habitLearningEnabled) }
    var ctxOn by remember { mutableStateOf(prefs.contextRerankEnabled) }
    var touchOn by remember { mutableStateOf(prefs.adaptiveTouchEnabled) }
    var stats by remember { mutableStateOf(habit.getStats()) }
    var topPhrases by remember { mutableStateOf(habit.getTopLearnedPhrases(25)) }

    fun refresh() {
        stats = habit.getStats()
        topPhrases = habit.getTopLearnedPhrases(25)
    }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            SectionCard("本地习惯大脑状态（100% 存手机本地）") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    StatTile("个人习惯词", stats.phraseCount.toString(), Modifier.weight(1f))
                    StatTile("上下文搭配", stats.contextCount.toString(), Modifier.weight(1f))
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    StatTile("专属简拼", stats.abbrevCount.toString(), Modifier.weight(1f))
                    StatTile("触控校准采样", stats.touchSamples.toString(), Modifier.weight(1f))
                }
            }
        }

        item {
            SectionCard("越磨合越准 · 核心能力开关") {
                SettingSwitch("个人打字习惯学习", "记录高频词、专属缩写与退格纠错（密码框自动停学）", learnOn) {
                    learnOn = it; prefs.habitLearningEnabled = it
                }
                HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
                SettingSwitch("跨词上下文智能纠歧", "读取光标前文（如「保证合法」+「quanli」优先出「权利」）", ctxOn) {
                    ctxOn = it; prefs.contextRerankEnabled = it
                }
                HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
                SettingSwitch("拇指触控热区自适应校准", "随打字微调 26 键隐形命中中心，越打越少按偏", touchOn) {
                    touchOn = it; prefs.adaptiveTouchEnabled = it
                }
            }
        }

        item {
            SectionCard("已学到的高频习惯词（可置顶或遗忘）") {
                if (topPhrases.isEmpty()) {
                    Text(
                        "刚开始使用，多打几句后你常用的词组、简拼和上下文搭配就会出现在这里。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    topPhrases.forEach { item ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    (if (item.pinned) "📌 " else "") + item.word,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    "${item.code} · 使用 ${item.freq} 次",
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            IconButton(onClick = {
                                habit.pinWord(item.code, item.word)
                                refresh()
                            }) {
                                Icon(Icons.Rounded.PushPin, contentDescription = "置顶", tint = MaterialTheme.colorScheme.primary)
                            }
                            IconButton(onClick = {
                                habit.forgetWord(item.word)
                                refresh()
                            }) {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = "遗忘")
                            }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    TextButton(onClick = {
                        habit.clearAllHabits()
                        refresh()
                        Toast.makeText(ctx, "已清空本地习惯库", Toast.LENGTH_SHORT).show()
                    }) {
                        Text("清空全部已学习习惯", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}

@Composable
private fun SyncTab() {
    val ctx = LocalContext.current
    val app = MegaApp.instance
    val prefs = app.prefs
    val scope = rememberCoroutineScope()

    var syncOn by remember { mutableStateOf(prefs.syncEnabled) }
    var token by remember { mutableStateOf(prefs.syncToken) }
    var packUrl by remember { mutableStateOf(prefs.packBaseUrl) }
    var syncUrl by remember { mutableStateOf(prefs.syncBaseUrl) }
    var deviceId by remember { mutableStateOf(prefs.deviceId) }
    var syncMsg by remember {
        mutableStateOf(
            if (prefs.lastSyncTimeMs > 0L) {
                "上次同步：" + SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(prefs.lastSyncTimeMs))
            } else {
                "仅同步个人词频与习惯快照，绝不上传按键日志"
            },
        )
    }
    var busy by remember { mutableStateOf(false) }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            SectionCard("电脑 ↔ 手机私有互通") {
                SettingSwitch("开启双端词库与习惯互通", "关闭后本应用完全零联网请求", syncOn) {
                    syncOn = it
                    prefs.syncEnabled = it
                }
                Spacer(Modifier.height(8.dp))
                Text(syncMsg, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(12.dp))
                Button(
                    enabled = !busy,
                    onClick = {
                        busy = true
                        syncMsg = "正在合并双端词库与习惯快照..."
                        scope.launch {
                            try {
                                val res = MegaSyncManager(prefs, app.rimeEngine, app.habitEngine).syncNow(force = true)
                                syncMsg = res.message
                                Toast.makeText(ctx, res.message, Toast.LENGTH_LONG).show()
                            } catch (e: Exception) {
                                syncMsg = "同步失败：${e.message}"
                            } finally {
                                busy = false
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text("立即同步个人词库与习惯")
                }
            }
        }

        item {
            SectionCard("私有服务器配置") {
                OutlinedTextField(
                    value = token,
                    onValueChange = { token = it },
                    label = { Text("双端同步 Token") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = packUrl,
                    onValueChange = { packUrl = it },
                    label = { Text("词库与更新服务器地址") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = syncUrl,
                    onValueChange = { syncUrl = it },
                    label = { Text("双端同步 API 地址") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = deviceId,
                    onValueChange = { deviceId = it },
                    label = { Text("本机设备 ID") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                )
                Spacer(Modifier.height(12.dp))
                OutlinedButton(
                    onClick = {
                        prefs.syncToken = token
                        prefs.packBaseUrl = packUrl
                        prefs.syncBaseUrl = syncUrl
                        prefs.deviceId = deviceId
                        Toast.makeText(ctx, "服务器配置已保存", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text("保存服务器配置")
                }
            }
        }
    }
}

@Composable
private fun SectionCard(title: String, content: @Composable () -> Unit) {
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(10.dp))
            content()
        }
    }
}

@Composable
private fun StatusPill(text: String) {
    Surface(color = Color.White.copy(alpha = 0.18f), shape = RoundedCornerShape(99.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        ) {
            Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(5.dp))
            Text(text, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
private fun StatTile(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(14.dp),
        modifier = modifier,
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(value, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
            Text(label, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SettingSwitch(title: String, subtitle: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, fontWeight = FontWeight.Medium, fontSize = 14.5.sp)
            Text(subtitle, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

private fun isImeEnabled(context: Context): Boolean {
    val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager ?: return false
    return imm.enabledInputMethodList.any { it.packageName == context.packageName }
}
