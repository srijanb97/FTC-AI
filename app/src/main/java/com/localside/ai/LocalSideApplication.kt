package com.localside.ai

import android.app.Application
import android.content.ComponentCallbacks2
import com.localside.ai.data.LocalSideDatabase
import com.localside.ai.data.ModelRepository
import com.localside.ai.data.SettingsStore
import com.localside.ai.engine.DeviceHardwareProfile
import com.localside.ai.engine.LocalInferenceEngine
import com.localside.ai.mcp.McpManager
import com.localside.ai.scheduler.ScheduledTaskManager
import com.localside.ai.search.WebSearchClient
import com.localside.ai.util.AudioAttachmentHelper
import com.localside.ai.util.DocumentAttachmentHelper
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader

class AppContainer(application: Application) {
    val hardwareProfile: DeviceHardwareProfile = DeviceHardwareProfile.detect(application)
    val database: LocalSideDatabase = LocalSideDatabase(application)
    val settingsStore: SettingsStore = SettingsStore(application)
    val webSearchClient: WebSearchClient = WebSearchClient(application)
    val scheduledTaskManager: ScheduledTaskManager = ScheduledTaskManager(application)
    val mcpManager: McpManager = McpManager(
        context = application,
        hardwareProfile = hardwareProfile,
        webSearchClient = webSearchClient,
        settingsStore = settingsStore,
        scheduledTaskManager = scheduledTaskManager
    )
    val modelRepository: ModelRepository = ModelRepository(
        context = application,
        hardwareProfile = hardwareProfile,
        database = database,
        settingsStore = settingsStore
    )
    val inferenceEngine: LocalInferenceEngine = LocalInferenceEngine(
        context = application,
        hardwareProfile = hardwareProfile
    )
}

class LocalSideApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        runCatching { PDFBoxResourceLoader.init(this) }
        AudioAttachmentHelper.cleanupOldClips(this)
        DocumentAttachmentHelper.cleanupOldTempDocs(this)
        container = AppContainer(this)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (!::container.isInitialized) return
        val lowRamActive = container.settingsStore.settings.value.isLowRamActive(container.hardwareProfile)
        when {
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW &&
                level < ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> {
                container.inferenceEngine.unloadIfIdle("Freed RAM under memory pressure")
            }
            level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN && lowRamActive -> {
                container.inferenceEngine.unloadIfIdle("Paused model while in background")
            }
            level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE -> {
                container.inferenceEngine.unloadIfIdle("Freed RAM while backgrounded")
            }
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        if (!::container.isInitialized) return
        container.inferenceEngine.unloadIfIdle("Freed RAM under low memory")
    }

    override fun onTerminate() {
        super.onTerminate()
        if (::container.isInitialized) {
            container.inferenceEngine.shutdown()
        }
    }
}
