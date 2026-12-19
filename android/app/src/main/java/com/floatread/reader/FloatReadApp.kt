package com.floatread.reader

import android.app.Application
import android.webkit.WebView

class FloatReadApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Store.init(this)
        SyncManager.prepare(this)
        try {
            WebView.setWebContentsDebuggingEnabled(true)
        } catch (_: Exception) {
        }
    }
}
