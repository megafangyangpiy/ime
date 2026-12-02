package org.megarecharge.myime

import android.app.Application
import org.megarecharge.myime.data.MegaClipboardManager
import org.megarecharge.myime.data.MegaPrefs
import org.megarecharge.myime.engine.MegaRimeEngine
import org.megarecharge.myime.habit.MegaHabitEngine

class MegaApp : Application() {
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
    }

    companion object {
        lateinit var instance: MegaApp
            private set
    }
}
