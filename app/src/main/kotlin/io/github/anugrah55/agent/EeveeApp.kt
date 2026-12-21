package io.github.anugrah55.agent

import android.app.Application

class EeveeApp : Application() {
    lateinit var store: Store
        private set

    override fun onCreate() {
        super.onCreate()
        store = Store(this)
    }
}

val android.content.Context.store: Store get() = (applicationContext as EeveeApp).store
