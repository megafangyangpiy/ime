package org.megarecharge.myime

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.megarecharge.myime.data.KeyboardLayoutMode
import org.megarecharge.myime.data.MegaClipboardManager
import org.megarecharge.myime.data.MegaPrefs
import org.megarecharge.myime.engine.MegaRimeEngine
import org.megarecharge.myime.habit.MegaHabitEngine

class MegaApp : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    lateinit var prefs: MegaPrefs
        private set
    lateinit var rimeEngine: MegaRimeEngine
        private set
    lateinit var habitEngine: MegaHabitEngine
        private set
    lateinit var clipboard: MegaClipboardManager
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = MegaPrefs(this)
        rimeEngine = MegaRimeEngine(this)
        habitEngine = MegaHabitEngine(this)
        clipboard = MegaClipboardManager(this)

        // 进程启动即自动释放内置 11 万词库并后台预热 Rime，确保键盘弹出即可秒打中文（26键 & 九键）
        appScope.launch {
            runCatching {
                rimeEngine.ensureBuiltinExtracted()
                val isT9 = prefs.layoutMode == KeyboardLayoutMode.T9_9
                rimeEngine.ensureStarted(isT9 = isT9, prefs = prefs)
            }
        }
    }

    companion object {
        lateinit var instance: MegaApp
            private set
    }
}
