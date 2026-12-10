package org.megarecharge.myime.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import org.megarecharge.myime.data.FuzzyRule
import org.megarecharge.myime.data.KeyboardLayoutMode
import org.megarecharge.myime.data.KeyboardThemeId
import org.megarecharge.myime.data.MegaAppUpdater
import org.megarecharge.myime.data.MegaPackUpdater
import org.megarecharge.myime.data.MegaSyncManager
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val WeGreen = Color(0xFF07C160)
private val WeGreenLight = Color(0xFFE7F8EE)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            WeStyleTheme {
                MegaMainScreen()
            }
        }
    }
}

@Composable
private fun WeStyleTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val scheme = if (dark) {
        darkColorScheme(
            primary = WeGreen,
            onPrimary = Color.White,
            background = Color(0xFF111111),
            surface = Color(0xFF1E1E1E),
            surfaceVariant = Color(0xFF2A2A2A),
            onSurface = Color(0xFFF2F2F2),
            onSurfaceVariant = Color(0xFF8E8E93),
            outlineVariant = Color(0xFF2C2C2E),
        )
    } else {
        lightColorScheme(
            primary = WeGreen,
            onPrimary = Color.White,
            background = Color(0xFFF5F5F5),
            surface = Color(0xFFFFFFFF),
            surfaceVariant = Color(0xFFF0F0F0),
            onSurface = Color(0xFF191919),
            onSurfaceVariant = Color(0xFF888888),
            outlineVariant = Color(0xFFEBEBEB),
        )
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

private enum class MainTab(val title: String, val icon: ImageVector) {
    HOME("首页", Icons.Rounded.Home),
    KEYBOARD("键盘", Icons.Rounded.Keyboard),
    MORE("更多", Icons.Rounded.Tune),
}

@Composable
private fun MegaMainScreen() {
    var activeTab by remember { mutableStateOf(MainTab.HOME) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            Surface(color = MaterialTheme.colorScheme.surface) {
                Column {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 14.dp),
                    ) {
                        Text(
                            text = if (activeTab == MainTab.HOME) "megaMyIME" else activeTab.title,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.weight(1f))
                        Text(
                            text = "v${BuildConfig.VERSION_NAME}",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.5.dp)
                }
            }
        },
        bottomBar = {
            Column {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.5.dp)
                NavigationBar(
                    containerColor = MaterialTheme.colorScheme.surface,
                    tonalElevation = 0.dp,
                ) {
                    MainTab.entries.forEach { tab ->
                        NavigationBarItem(
                            selected = activeTab == tab,
                            onClick = { activeTab = tab },
                            icon = { Icon(tab.icon, contentDescription = tab.title) },
                            label = { Text(tab.title, fontSize = 12.sp) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = WeGreen,
                                selectedTextColor = WeGreen,
                                indicatorColor = WeGreen.copy(alpha = 0.12f),
                                unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            ),
                        )
                    }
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
                MainTab.MORE -> MoreTab()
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
    var fullDictDownloaded by remember { mutableStateOf(app.rimeEngine.hasFullDictReady()) }
    var fullDictCompiled by remember { mutableStateOf(app.rimeEngine.hasFullCompiledBuild()) }
    var modelReady by remember { mutableStateOf(app.rimeEngine.hasGramModelReady()) }
    var hasModelPart by remember {
        mutableStateOf(File(app.rimeEngine.userDir, "wanxiang-lts-zh-hans.gram.part").let { it.isFile && it.length() > 0 })
    }

    var dictStatus by remember {
        mutableStateOf(
            when {
                fullDictDownloaded && fullDictCompiled -> "完整词库已就绪"
                fullDictDownloaded -> "已下载完整词库（点击更新热词）"
                else -> "已内置 50 万词库（含游戏/热词）"
            },
        )
    }
    var dictProgress by remember { mutableIntStateOf(0) }
    var dictBusy by remember { mutableStateOf(false) }

    var modelStatus by remember { mutableStateOf(if (modelReady) "已就绪" else if (hasModelPart) "可断点续传" else "未安装") }
    var modelProgress by remember { mutableIntStateOf(0) }
    var modelBusy by remember { mutableStateOf(false) }

    var appCheck by remember { mutableStateOf<MegaAppUpdater.CheckResult?>(null) }
    var appStatus by remember { mutableStateOf("v${BuildConfig.VERSION_NAME}") }
    var appProgress by remember { mutableIntStateOf(0) }
    var appBusy by remember { mutableStateOf(false) }

    var testInput by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        imeEnabled = isImeEnabled(ctx)
        fullDictDownloaded = app.rimeEngine.hasFullDictReady()
        fullDictCompiled = app.rimeEngine.hasFullCompiledBuild()
        modelReady = app.rimeEngine.hasGramModelReady()
        dictStatus = when {
            fullDictDownloaded && fullDictCompiled -> "完整词库已就绪"
            fullDictDownloaded -> "已下载完整词库（点击更新热词）"
            else -> "已内置 50 万词库（含游戏/热词）"
        }
        runCatching {
            val res = MegaAppUpdater(prefs).checkUpdate()
            appCheck = res
            appStatus = if (res.hasUpdate) "发现新版本 v${res.remoteVersionName}" else "已是最新"
        }
    }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 1. 启用与体验
        item {
            GroupCard {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                ) {
                    OutlinedButton(
                        onClick = { ctx.startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(if (imeEnabled) "输入法设置" else "启用输入法")
                    }
                    Button(
                        onClick = {
                            val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                            imm.showInputMethodPicker()
                            imeEnabled = isImeEnabled(ctx)
                        },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("切换输入法")
                    }
                }
                GroupDivider()
                OutlinedTextField(
                    value = testInput,
                    onValueChange = { testInput = it },
                    placeholder = { Text("点击试打", color = MaterialTheme.colorScheme.onSurfaceVariant) },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
        }

        // 2. 词库与语法模型（独立两行，高速镜像 + 断点续传）
        item {
            GroupHeader("词库与模型")
            GroupCard {
                // 扩展词库与热词
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        StatusDot(true)
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text("扩展词库与热词", fontSize = 15.sp, fontWeight = FontWeight.Medium)
                            Text(dictStatus, fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Button(
                            enabled = !dictBusy && !modelBusy,
                            onClick = {
                                dictBusy = true
                                scope.launch {
                                    try {
                                        val res = MegaPackUpdater(prefs, app.rimeEngine).updateDictAndHotwords { stage, pct ->
                                            dictStatus = stage
                                            dictProgress = pct
                                        }
                                        fullDictDownloaded = app.rimeEngine.hasFullDictReady()
                                        fullDictCompiled = app.rimeEngine.hasFullCompiledBuild()
                                        dictStatus = res.message
                                        Toast.makeText(ctx, res.message, Toast.LENGTH_SHORT).show()
                                    } catch (e: Exception) {
                                        dictStatus = "失败：${e.message}"
                                    } finally {
                                        dictBusy = false
                                    }
                                }
                            },
                            shape = RoundedCornerShape(8.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        ) {
                            Text(if (fullDictDownloaded) "更新" else "下载", fontSize = 13.5.sp)
                        }
                    }
                    if (dictBusy || dictProgress in 1..99) {
                        Spacer(Modifier.height(10.dp))
                        LinearProgressIndicator(
                            progress = { dictProgress / 100f },
                            color = WeGreen,
                            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)),
                        )
                    }
                }

                GroupDivider()

                // 373M 长句语法模型
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        StatusDot(modelReady)
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text("长句语法模型 (373MB)", fontSize = 15.sp, fontWeight = FontWeight.Medium)
                            Text(modelStatus, fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        OutlinedButton(
                            enabled = !modelBusy && !dictBusy,
                            onClick = {
                                modelBusy = true
                                scope.launch {
                                    try {
                                        val res = MegaPackUpdater(prefs, app.rimeEngine).updateGramModel { stage, pct ->
                                            modelStatus = stage
                                            modelProgress = pct
                                        }
                                        modelReady = app.rimeEngine.hasGramModelReady()
                                        hasModelPart = false
                                        modelStatus = res.message
                                        Toast.makeText(ctx, res.message, Toast.LENGTH_SHORT).show()
                                    } catch (e: Exception) {
                                        hasModelPart = File(app.rimeEngine.userDir, "wanxiang-lts-zh-hans.gram.part")
                                            .let { it.isFile && it.length() > 0 }
                                        modelStatus = "中断：${e.message}"
                                    } finally {
                                        modelBusy = false
                                    }
                                }
                            },
                            shape = RoundedCornerShape(8.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        ) {
                            Text(
                                when {
                                    modelReady -> "检查"
                                    hasModelPart -> "继续"
                                    else -> "下载"
                                },
                                fontSize = 13.5.sp,
                            )
                        }
                    }
                    if (modelBusy || modelProgress in 1..99) {
                        Spacer(Modifier.height(10.dp))
                        LinearProgressIndicator(
                            progress = { modelProgress / 100f },
                            color = WeGreen,
                            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)),
                        )
                    }
                }
            }
        }

        // 3. 软件更新
        item {
            GroupHeader("版本")
            GroupCard {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("检查更新", fontSize = 15.sp, fontWeight = FontWeight.Medium)
                            Text(appStatus, fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        val check = appCheck
                        val hasNew = check?.hasUpdate == true
                        Button(
                            enabled = !appBusy,
                            colors = if (hasNew) ButtonDefaults.buttonColors() else ButtonDefaults.filledTonalButtonColors(),
                            shape = RoundedCornerShape(8.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            onClick = {
                                appBusy = true
                                scope.launch {
                                    val updater = MegaAppUpdater(prefs)
                                    try {
                                        if (hasNew && check != null) {
                                            val file = updater.downloadApk(ctx, check) { pct ->
                                                appProgress = pct
                                                appStatus = "下载中 $pct%"
                                            }
                                            val ok = updater.launchInstall(ctx, file)
                                            appStatus = if (ok) "正在安装" else "请允许安装未知应用"
                                        } else {
                                            appStatus = "检查中..."
                                            val res = updater.checkUpdate()
                                            appCheck = res
                                            appStatus = if (res.hasUpdate) "发现 v${res.remoteVersionName}" else "已是最新"
                                        }
                                    } catch (e: Exception) {
                                        appStatus = "失败：${e.message}"
                                    } finally {
                                        appBusy = false
                                    }
                                }
                            },
                        ) {
                            Text(if (hasNew) "升级" else "检查", fontSize = 13.5.sp)
                        }
                    }
                    if (appBusy || appProgress in 1..99) {
                        Spacer(Modifier.height(10.dp))
                        LinearProgressIndicator(
                            progress = { appProgress / 100f },
                            color = WeGreen,
                            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)),
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun KeyboardTab() {
    val ctx = LocalContext.current
    val app = MegaApp.instance
    val prefs = app.prefs
    val scope = rememberCoroutineScope()

    var layout by remember { mutableStateOf(prefs.layoutMode) }
    var theme by remember { mutableStateOf(prefs.themeId) }
    var heightPct by remember { mutableFloatStateOf(prefs.keyboardHeightPercent.toFloat()) }
    var vibMs by remember { mutableIntStateOf(prefs.vibrationMs) }
    var popup by remember { mutableStateOf(prefs.keyPopupPreview) }
    var spaceCursor by remember { mutableStateOf(prefs.swipeSpaceCursor) }
    var backSwipe by remember { mutableStateOf(prefs.swipeBackspaceDelete) }

    var fuzzyOn by remember { mutableStateOf(prefs.fuzzyPinyinEnabled) }
    var fuzzySet by remember { mutableStateOf(prefs.fuzzyRules) }
    var fuzzyDirty by remember { mutableStateOf(false) }
    var fuzzyApplying by remember { mutableStateOf(false) }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 1. 键盘布局（微信输入法式可视化卡片选择）
        item {
            GroupHeader("键盘布局")
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                LayoutPreviewCard(
                    title = "26键",
                    selected = layout == KeyboardLayoutMode.QWERTY_26,
                    isT9 = false,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        layout = KeyboardLayoutMode.QWERTY_26
                        prefs.layoutMode = KeyboardLayoutMode.QWERTY_26
                    },
                )
                LayoutPreviewCard(
                    title = "九键",
                    selected = layout == KeyboardLayoutMode.T9_9,
                    isT9 = true,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        layout = KeyboardLayoutMode.T9_9
                        prefs.layoutMode = KeyboardLayoutMode.T9_9
                    },
                )
            }
        }

        // 2. 模糊拼音
        item {
            GroupHeader("模糊拼音")
            GroupCard {
                SwitchRow("模糊拼音", fuzzyOn) {
                    fuzzyOn = it
                    prefs.fuzzyPinyinEnabled = it
                    fuzzyDirty = true
                }
                if (fuzzyOn) {
                    GroupDivider()
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                    ) {
                        FuzzyRule.entries.forEach { rule ->
                            val selected = rule.id in fuzzySet
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    val next = if (selected) fuzzySet - rule.id else fuzzySet + rule.id
                                    fuzzySet = next
                                    prefs.fuzzyRules = next
                                    fuzzyDirty = true
                                },
                                label = { Text(rule.label, fontSize = 13.sp) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = WeGreenLight,
                                    selectedLabelColor = WeGreen,
                                ),
                            )
                        }
                    }
                }
                if (fuzzyDirty) {
                    GroupDivider()
                    Box(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                        Button(
                            enabled = !fuzzyApplying,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                fuzzyApplying = true
                                scope.launch {
                                    runCatching {
                                        val isT9 = prefs.layoutMode == KeyboardLayoutMode.T9_9
                                        app.rimeEngine.deploy(isT9 = isT9, prefs = prefs)
                                    }
                                    fuzzyDirty = false
                                    fuzzyApplying = false
                                    Toast.makeText(ctx, "模糊拼音已生效", Toast.LENGTH_SHORT).show()
                                }
                            },
                        ) {
                            Text(if (fuzzyApplying) "应用中..." else "应用设置")
                        }
                    }
                }
            }
        }

        // 3. 外观与手感
        item {
            GroupHeader("外观与手感")
            GroupCard {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("主题", fontSize = 14.5.sp, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        KeyboardThemeId.entries.forEach { t ->
                            FilterChip(
                                selected = theme == t,
                                onClick = {
                                    theme = t
                                    prefs.themeId = t
                                },
                                label = { Text(t.label, fontSize = 12.5.sp) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = WeGreenLight,
                                    selectedLabelColor = WeGreen,
                                ),
                            )
                        }
                    }
                }
                GroupDivider()
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("键盘高度", fontSize = 14.5.sp, fontWeight = FontWeight.Medium)
                        Spacer(Modifier.weight(1f))
                        Text("${heightPct.toInt()}%", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Slider(
                        value = heightPct,
                        onValueChange = {
                            heightPct = it
                            prefs.keyboardHeightPercent = it.toInt()
                        },
                        valueRange = 85f..125f,
                        colors = SliderDefaults.colors(thumbColor = WeGreen, activeTrackColor = WeGreen),
                    )
                }
                GroupDivider()
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("按键震动", fontSize = 14.5.sp, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(0 to "关", 8 to "轻", 16 to "中", 28 to "强").forEach { (ms, label) ->
                            FilterChip(
                                selected = vibMs == ms,
                                onClick = {
                                    vibMs = ms
                                    prefs.vibrationMs = ms
                                },
                                label = { Text(label, fontSize = 13.sp) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = WeGreenLight,
                                    selectedLabelColor = WeGreen,
                                ),
                            )
                        }
                    }
                }
            }
        }

        // 4. 手势开关（无废话）
        item {
            GroupHeader("按键与手势")
            GroupCard {
                SwitchRow("按键气泡预览", popup) { popup = it; prefs.keyPopupPreview = it }
                GroupDivider()
                SwitchRow("空格滑动移光标", spaceCursor) { spaceCursor = it; prefs.swipeSpaceCursor = it }
                GroupDivider()
                SwitchRow("退格左滑删词", backSwipe) { backSwipe = it; prefs.swipeBackspaceDelete = it }
            }
        }
    }
}

@Composable
private fun MoreTab() {
    val ctx = LocalContext.current
    val app = MegaApp.instance
    val prefs = app.prefs
    val habit = app.habitEngine
    val scope = rememberCoroutineScope()

    var learnOn by remember { mutableStateOf(prefs.habitLearningEnabled) }
    var ctxOn by remember { mutableStateOf(prefs.contextRerankEnabled) }
    var touchOn by remember { mutableStateOf(prefs.adaptiveTouchEnabled) }
    var stats by remember { mutableStateOf(habit.getStats()) }
    var topPhrases by remember { mutableStateOf(habit.getTopLearnedPhrases(20)) }
    var topCtx by remember { mutableStateOf(habit.getTopContextHabits(20)) }
    var dictTab by remember { mutableIntStateOf(0) }
    var showAddDialog by remember { mutableStateOf(false) }
    var newWordText by remember { mutableStateOf("") }
    var newCodeText by remember { mutableStateOf("") }

    var syncOn by remember { mutableStateOf(prefs.syncEnabled) }
    var token by remember { mutableStateOf(prefs.syncToken) }
    var packUrl by remember { mutableStateOf(prefs.packBaseUrl) }
    var syncUrl by remember { mutableStateOf(prefs.syncBaseUrl) }
    var deviceId by remember { mutableStateOf(prefs.deviceId) }
    var syncMsg by remember {
        mutableStateOf(
            if (prefs.lastSyncTimeMs > 0L) {
                "上次同步 " + SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(prefs.lastSyncTimeMs))
            } else if (prefs.syncToken.isBlank()) {
                "填写 Token 后开启云端备份"
            } else {
                "未同步"
            },
        )
    }
    var syncBusy by remember { mutableStateOf(false) }
    var showServerCfg by remember { mutableStateOf(false) }
    var diagText by remember {
        mutableStateOf(
            app.rimeEngine.currentSchemaId.ifBlank { "未启动" } +
                if (app.rimeEngine.lastError.isNotBlank()) " · ${app.rimeEngine.lastError}" else "",
        )
    }
    var diagBusy by remember { mutableStateOf(false) }

    fun refreshHabit() {
        stats = habit.getStats()
        topPhrases = habit.getTopLearnedPhrases(20)
        topCtx = habit.getTopContextHabits(20)
    }

    if (showAddDialog) {
        AlertDialog(
            onDismissRequest = { showAddDialog = false },
            title = { Text("添加个人词条", fontSize = 17.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = newWordText,
                        onValueChange = { newWordText = it },
                        label = { Text("词条") },
                        placeholder = { Text("如：明日方舟") },
                        singleLine = true,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = newCodeText,
                        onValueChange = { newCodeText = it },
                        label = { Text("拼音或简拼") },
                        placeholder = { Text("如：mingrifangzhou 或 mrfz") },
                        singleLine = true,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (habit.addCustomWord(newCodeText, newWordText, pin = true)) {
                            refreshHabit()
                            newWordText = ""
                            newCodeText = ""
                            showAddDialog = false
                            Toast.makeText(ctx, "已添加并置顶", Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(ctx, "请输入有效词条和拼音", Toast.LENGTH_SHORT).show()
                        }
                    },
                ) {
                    Text("保存", color = WeGreen)
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddDialog = false }) {
                    Text("取消")
                }
            },
        )
    }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 1. 智能输入
        item {
            GroupHeader("智能输入")
            GroupCard {
                SwitchRow("个人词频学习", learnOn) { learnOn = it; prefs.habitLearningEnabled = it }
                GroupDivider()
                SwitchRow("上下文纠歧", ctxOn) { ctxOn = it; prefs.contextRerankEnabled = it }
                GroupDivider()
                SwitchRow("触控热区校准", touchOn) { touchOn = it; prefs.adaptiveTouchEnabled = it }
                GroupDivider()
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("引擎状态", fontSize = 15.sp)
                        Text(diagText, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    OutlinedButton(
                        enabled = !diagBusy,
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        onClick = {
                            diagBusy = true
                            diagText = "自检中..."
                            scope.launch {
                                diagText = runCatching { app.rimeEngine.runSelfTest(prefs) }
                                    .getOrElse { "异常: ${it.message}" }
                                diagBusy = false
                            }
                        },
                    ) {
                        Text("自检", fontSize = 13.sp)
                    }
                }
            }
        }

        // 2. 个人词库（展示次数 + 同码概率 + 前文习惯 + 手动添加）
        item {
            GroupHeader("个人词库")
            GroupCard {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    FilterChip(
                        selected = dictTab == 0,
                        onClick = { dictTab = 0 },
                        label = { Text("常用词 (${stats.phraseCount})", fontSize = 12.5.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = WeGreenLight,
                            selectedLabelColor = WeGreen,
                        ),
                    )
                    FilterChip(
                        selected = dictTab == 1,
                        onClick = { dictTab = 1 },
                        label = { Text("前文习惯 (${stats.contextCount})", fontSize = 12.5.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = WeGreenLight,
                            selectedLabelColor = WeGreen,
                        ),
                    )
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { showAddDialog = true }) {
                        Text("+ 添加", color = WeGreen, fontSize = 13.sp)
                    }
                }
                GroupDivider()
                if (dictTab == 0) {
                    if (topPhrases.isEmpty()) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.fillMaxWidth().padding(20.dp),
                        ) {
                            Text("暂无记录", fontSize = 13.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    } else {
                        topPhrases.forEachIndexed { idx, item ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        (if (item.pinned) "📌 " else "") + item.word,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        "${item.code} · ${item.freq}次 · 概率 ${item.probPercent}%",
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                IconButton(onClick = { habit.pinWord(item.code, item.word); refreshHabit() }) {
                                    Icon(Icons.Rounded.PushPin, contentDescription = "置顶", tint = WeGreen)
                                }
                                IconButton(onClick = { habit.forgetWord(item.word); refreshHabit() }) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "删除")
                                }
                            }
                            if (idx < topPhrases.lastIndex) GroupDivider()
                        }
                    }
                } else {
                    if (topCtx.isEmpty()) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.fillMaxWidth().padding(20.dp),
                        ) {
                            Text("暂无前文搭配记录", fontSize = 13.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    } else {
                        topCtx.forEachIndexed { idx, item ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        "${item.prevCtx} → ${item.word}",
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        "${item.code} · ${item.freq}次 · 概率 ${item.probPercent}%",
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        habit.forgetContextHabit(item.prevCtx, item.code, item.word)
                                        refreshHabit()
                                    },
                                ) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "删除")
                                }
                            }
                            if (idx < topCtx.lastIndex) GroupDivider()
                        }
                    }
                }
                if (topPhrases.isNotEmpty() || topCtx.isNotEmpty()) {
                    GroupDivider()
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxWidth()) {
                        TextButton(onClick = {
                            habit.clearAllHabits()
                            refreshHabit()
                            Toast.makeText(ctx, "已清空", Toast.LENGTH_SHORT).show()
                        }) {
                            Text("清空个人词库", color = MaterialTheme.colorScheme.error, fontSize = 13.5.sp)
                        }
                    }
                }
            }
        }

        // 3. 云端备份与双端同步
        item {
            GroupHeader("云端备份与双端同步")
            GroupCard {
                SwitchRow("自动云端同步", syncOn) { syncOn = it; prefs.syncEnabled = it }
                GroupDivider()
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                ) {
                    Text(syncMsg, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                    Button(
                        enabled = !syncBusy,
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        onClick = {
                            syncBusy = true
                            syncMsg = "同步中..."
                            scope.launch {
                                try {
                                    val res = MegaSyncManager(prefs, app.rimeEngine, app.habitEngine).syncNow(force = true)
                                    syncMsg = res.message
                                    refreshHabit()
                                    Toast.makeText(ctx, res.message, Toast.LENGTH_SHORT).show()
                                } catch (e: Exception) {
                                    syncMsg = "失败：${e.message}"
                                } finally {
                                    syncBusy = false
                                }
                            }
                        },
                    ) {
                        Text("立即同步", fontSize = 13.5.sp)
                    }
                }
                GroupDivider()
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showServerCfg = !showServerCfg }
                        .padding(16.dp),
                ) {
                    Text("服务器配置", fontSize = 15.sp, modifier = Modifier.weight(1f))
                    Text(if (showServerCfg) "收起" else "展开", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (showServerCfg) {
                    GroupDivider()
                    Column(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.padding(16.dp),
                    ) {
                        OutlinedTextField(
                            value = token,
                            onValueChange = { token = it },
                            label = { Text("Token") },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = packUrl,
                            onValueChange = { packUrl = it },
                            label = { Text("词库地址") },
                            singleLine = true,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = syncUrl,
                            onValueChange = { syncUrl = it },
                            label = { Text("同步地址") },
                            singleLine = true,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = deviceId,
                            onValueChange = { deviceId = it },
                            label = { Text("设备 ID") },
                            singleLine = true,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedButton(
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                prefs.syncToken = token
                                prefs.packBaseUrl = packUrl
                                prefs.syncBaseUrl = syncUrl
                                prefs.deviceId = deviceId
                                Toast.makeText(ctx, "已保存", Toast.LENGTH_SHORT).show()
                            },
                        ) {
                            Text("保存")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LayoutPreviewCard(
    title: String,
    selected: Boolean,
    isT9: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(if (selected) 1.8.dp else 0.6.dp, if (selected) WeGreen else MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(12.dp),
        ) {
            // 迷你键盘示意图
            Column(
                verticalArrangement = Arrangement.spacedBy(3.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .padding(6.dp),
            ) {
                if (isT9) {
                    repeat(3) {
                        Row(horizontalArrangement = Arrangement.spacedBy(3.dp), modifier = Modifier.fillMaxWidth()) {
                            repeat(3) {
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(12.dp)
                                        .clip(RoundedCornerShape(3.dp))
                                        .background(MaterialTheme.colorScheme.surface),
                                )
                            }
                        }
                    }
                } else {
                    listOf(10, 9, 7).forEach { cols ->
                        Row(horizontalArrangement = Arrangement.spacedBy(2.dp), modifier = Modifier.fillMaxWidth()) {
                            repeat(cols) {
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(12.dp)
                                        .clip(RoundedCornerShape(2.dp))
                                        .background(MaterialTheme.colorScheme.surface),
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = title,
                fontSize = 14.5.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) WeGreen else MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

@Composable
private fun GroupHeader(title: String) {
    Text(
        text = title,
        fontSize = 13.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 6.dp, bottom = 6.dp, top = 2.dp),
    )
}

@Composable
private fun GroupCard(content: @Composable () -> Unit) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            content()
        }
    }
}

@Composable
private fun GroupDivider() {
    HorizontalDivider(
        color = MaterialTheme.colorScheme.outlineVariant,
        thickness = 0.5.dp,
        modifier = Modifier.padding(horizontal = 16.dp),
    )
}

@Composable
private fun StatusDot(ok: Boolean) {
    Box(
        modifier = Modifier
            .size(9.dp)
            .clip(CircleShape)
            .background(if (ok) WeGreen else Color(0xFFD1D5DB)),
    )
}

@Composable
private fun SwitchRow(title: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Text(title, fontSize = 15.sp, modifier = Modifier.weight(1f))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = WeGreen),
        )
    }
}

private fun isImeEnabled(context: Context): Boolean {
    val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager ?: return false
    return imm.enabledInputMethodList.any { it.packageName == context.packageName }
}
