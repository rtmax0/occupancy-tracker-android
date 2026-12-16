package cn.vvip.occupancytracker.app

import android.app.Application

class OccupancyApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
