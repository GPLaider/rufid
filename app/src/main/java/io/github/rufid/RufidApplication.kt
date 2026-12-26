package io.github.rufid

import android.app.Application
import io.github.gplaider.libusboid.ReadbackComparator

class RufidApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        AppLanguages.migrateLegacySelection(this)
        if (BuildConfig.NATIVE_READBACK) ReadbackComparator.enableNativeComparison()
    }
}
