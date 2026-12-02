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
import org.megarecharge.myime.habit.MegaContextCollocations
import org.megarecharge.myime.habit.MegaHabitEngine

class MegaApp : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    lateinit var prefs: MegaPrefs
        private set
    lateinit var rimeEngine: MegaRimeEngine
        private set
    lateinit var habitEngine: MegaHabitEngine
        private set
    lateinit var collocations: MegaContextCollocations
        private set
    lateinit var clipboard: MegaClipboardManager
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = MegaPrefs(this)
        rimeEngine = MegaRimeEngine(this)
        habitEngine = MegaHabitEngine(this)
        collocations = MegaContextCollocations(this)
        clipboard = MegaClipboardManager(this)

        appScope.launch {
            runCatching { collocations.ensureLoaded() }
        }
        appScope.launch {
            runCatching {
                rimeEngine.ensureBuiltinExtracted(prefs.deviceId)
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
