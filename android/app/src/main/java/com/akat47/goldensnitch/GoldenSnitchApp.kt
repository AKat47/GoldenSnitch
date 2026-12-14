package com.akat47.goldensnitch

import android.app.Application
import com.akat47.goldensnitch.data.Store
import com.akat47.goldensnitch.live.LiveScheduler
import com.akat47.goldensnitch.notify.Notifier
import com.akat47.goldensnitch.work.ScanWorker

class GoldenSnitchApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Notifier.createChannels(this)
        ScanWorker.schedule(this, Store.get(this).settings.value.background)
        LiveScheduler.scheduleNext(this)
    }
}
