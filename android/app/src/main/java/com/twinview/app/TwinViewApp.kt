package com.twinview.app

import android.app.Application
import com.twinview.app.core.di.AppContainer

class TwinViewApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        if (!container.config.isConfigured) {
            container.logger.w("App", "Supabase is not configured: set SUPABASE_URL and SUPABASE_ANON_KEY in android/local.properties")
        }
    }
}
