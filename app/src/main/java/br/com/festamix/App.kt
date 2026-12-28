package br.com.festamix

import android.app.Application

class App : Application() {
    lateinit var engine: MixEngine
        private set

    override fun onCreate() {
        super.onCreate()
        YouTube.init()
        engine = MixEngine(AndroidPlatform(this) { engine })
    }
}
