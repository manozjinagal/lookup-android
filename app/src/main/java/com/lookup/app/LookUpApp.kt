package com.lookup.app

import android.app.Application

class LookUpApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Dictionary.init(cacheDir)
    }
}
