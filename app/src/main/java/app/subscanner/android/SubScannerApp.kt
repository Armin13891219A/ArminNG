package app.subscanner.android

import android.app.Application
import app.subscanner.android.scan.ScanForegroundService
import app.subscanner.android.scan.ScanManager

class SubScannerApp : Application() {
    override fun onCreate() {
        super.onCreate()
        ScanForegroundService.ensureChannel(this)
        ScanManager.init(this)
    }
}
