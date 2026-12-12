package com.medsnap.app

import android.app.Application
import com.medsnap.app.data.seed.SeedImporter
import com.medsnap.app.data.seed.TrainedStockSetup
import com.medsnap.app.device.work.LowStockWorker
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltAndroidApp
class MedSnapApp : Application() {
    @Inject lateinit var seedImporter: SeedImporter
    @Inject lateinit var trainedStock: TrainedStockSetup

    private val startupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        // Imports the bundled medicine CSV into Room in the background; billing works meanwhile.
        startupScope.launch {
            seedImporter.importIfNeeded()
            runCatching { trainedStock.runIfNeeded() }
        }
        LowStockWorker.schedule(this)
    }
}
