package com.gideon.vault

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.SystemClock

class VaultApp : Application() {
    private var started = 0

    override fun onCreate() {
        super.onCreate()
        Vault.init(this)
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityPreCreated(a: Activity, b: Bundle?) {
                if (started == 0) Vault.checkAutoLock()
            }
            override fun onActivityPreStarted(a: Activity) {
                if (started == 0) Vault.checkAutoLock()
                started++
            }
            override fun onActivityStopped(a: Activity) {
                started--
                if (started == 0 && !a.isChangingConfigurations) Vault.backgroundSince = SystemClock.elapsedRealtime()
            }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityResumed(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
    }
}
