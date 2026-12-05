package dev.hawl.routewidget

import android.app.Application
import android.os.Build
import androidx.core.content.edit
import androidx.glance.appwidget.GlanceAppWidgetManager
import dev.hawl.routewidget.widget.RouteWidgetReceiver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class App : Application() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        publishPreviewOnce()
    }

    /**
     * Android 15+ shows a generated preview in the widget picker. The system
     * rate-limits publishing it, so do it once per app version.
     */
    private fun publishPreviewOnce() {
        if (Build.VERSION.SDK_INT < 35) return
        val prefs = getSharedPreferences("app", MODE_PRIVATE)
        val version = BuildConfigCompat.versionCode(this)
        if (prefs.getLong("preview_version", -1) == version) return
        scope.launch {
            runCatching {
                GlanceAppWidgetManager(this@App).setWidgetPreviews(RouteWidgetReceiver::class)
            }.onSuccess { prefs.edit { putLong("preview_version", version) } }
        }
    }
}

private object BuildConfigCompat {
    fun versionCode(app: Application): Long =
        androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(
            app.packageManager.getPackageInfo(app.packageName, 0),
        )
}
