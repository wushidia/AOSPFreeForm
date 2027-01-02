package io.github.freeform

import android.app.Application
import android.content.Intent
import android.service.quicksettings.TileService
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import kotlinx.coroutines.flow.MutableStateFlow

class FreeformApp : Application(), XposedServiceHelper.OnServiceListener {
    val service = MutableStateFlow<XposedService?>(null)
    private var localCatalog: LauncherCatalog? = null
    internal fun pickerCatalog() = localCatalog ?: LauncherCatalog(this).also { localCatalog = it }

    internal val pickerIcons by lazy {
        val icons = FlymePickerIcons(this)
        observeLaunchers {
            icons.clear()
            localCatalog = localCatalog?.replacement()?.also { it.preload() }
        }
        icons
    }

    override fun onCreate() {
        super.onCreate()
        XposedServiceHelper.registerListener(this)
    }

    override fun onServiceBind(service: XposedService) {
        mainExecutor.execute { this.service.value = service }
    }

    override fun onServiceDied(service: XposedService) {
        mainExecutor.execute { this.service.value = null }
    }
}

class MiniTile : TileService() {
    override fun onClick() {
        val intent = Intent(this, MainActivity::class.java)
        startActivityAndCollapse(
            android.app.PendingIntent.getActivity(
                this,
                0,
                intent,
                android.app.PendingIntent.FLAG_IMMUTABLE,
            )
        )
    }
}
