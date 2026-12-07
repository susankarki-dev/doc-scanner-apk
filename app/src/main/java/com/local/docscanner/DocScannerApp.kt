package com.local.docscanner

import android.app.Application
import android.util.Log
import com.local.docscanner.data.AppDatabase
import com.local.docscanner.data.ScanStorage
import org.opencv.android.OpenCVLoader

class DocScannerApp : Application() {

    val database: AppDatabase by lazy { AppDatabase.getInstance(this) }
    val storage: ScanStorage by lazy { ScanStorage(this) }

    override fun onCreate() {
        super.onCreate()
        val ok = OpenCVLoader.initLocal()
        if (!ok) {
            Log.e("DocScannerApp", "OpenCVLoader.initLocal() failed")
        }
    }
}
