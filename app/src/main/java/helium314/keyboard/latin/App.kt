// SPDX-License-Identifier: Apache-2.0 AND GPL-3.0-only
package helium314.keyboard.latin

import android.app.Application
import android.content.Context
import android.os.Build
import helium314.keyboard.keyboard.emoji.SupportedEmojis
import helium314.keyboard.latin.define.DebugFlags
import helium314.keyboard.latin.dictionary.ExpandableDictionaryUtils
import helium314.keyboard.latin.neural.NeuralImeBridge
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.FoldableUtils
import helium314.keyboard.latin.utils.LayoutUtilsCustom
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.SubtypeSettings
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.latin.utils.upgradeToolbarPrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        app = this
        val ctx: Context = this
        DebugFlags.init(this) // needed by several other inits, so do it first
        AudioAndHapticFeedbackManager.init(ctx) // must run before Settings.init(ctx) checks hasVibrator()!
        runCatching { NeuralImeBridge.applyModernUiAndHapticsMigration(ctx) }

        // Run < 3 ms core in-memory initializers deterministically on the main thread
        // (avoids multi-thread SharedPreferences races and sibling-job cancellation in Robolectric & cold boot)
        Defaults.initDynamicDefaults(ctx)
        Settings.init(ctx)
        SubtypeSettings.init(ctx)
        RichInputMethodManager.init(ctx)
        runCatching { checkVersionUpgrade(ctx) }
        runCatching { FoldableUtils.init(ctx) }
        runCatching { if (BuildConfig.DEBUG) upgradeToolbarPrefs(prefs()) }
        runCatching { transferOldPinnedClips(ctx) } // todo: remove in a few months, maybe end 2026

        val scope = CoroutineScope(Dispatchers.Default)

        scope.launch { // do some uncritical work in background for faster startup
            runCatching { NeuralImeBridge.initAsync(this@App) }
            runCatching { SupportedEmojis.load(this@App) }
            runCatching { ExpandableDictionaryUtils.initUpToDateDicts(this@App) }
            runCatching { LayoutUtilsCustom.removeMissingLayouts(this@App) }
            runCatching {
                val packageInfo = packageManager.getPackageInfo(packageName, 0)
                @Suppress("DEPRECATION")
                Log.i(
                    "startup", "Starting ${applicationInfo?.processName} version ${packageInfo?.versionName} (${
                        packageInfo?.versionCode
                    }) on Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})"
                )
            }
        }
    }

    companion object {
        // used so JniUtils can access application once
        private var app: App? = null
        fun getApp(): App? {
            val application = app
            app = null
            return application
        }
    }
}
