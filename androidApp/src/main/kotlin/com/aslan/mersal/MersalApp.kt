package com.aslan.mersal

import android.app.Application
import android.os.Build
import android.os.Environment
import com.aslan.mersal.discovery.NsdDiscovery
import com.aslan.mersal.node.MersalNode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

/**
 * Holds the single [MersalNode]. Choice for this phase: the node is started once and lives as long as
 * the process; it is not stopped when activities are destroyed.
 */
class MersalApp : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val node: MersalNode by lazy {
        val saveDir = File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: filesDir, "Mersal")
        MersalNode(filesDir, saveDir, "android", Build.MODEL, NsdDiscovery(this), appScope)
    }

    override fun onCreate() {
        super.onCreate()
        appScope.launch {
            runCatching { node.start() }.onFailure { android.util.Log.e("Mersal", "node start failed", it) }
        }
    }
}
