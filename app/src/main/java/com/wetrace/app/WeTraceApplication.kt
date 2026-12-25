package com.wetrace.app

import android.app.Application
import com.wetrace.app.di.AppContainer

class WeTraceApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        // SQLCipher for Android 的原生库需要显式加载。
        System.loadLibrary("sqlcipher")
        container = AppContainer(this)
    }
}
