package com.localside.ai

import android.app.Application
import com.localside.ai.data.LocalSideDatabase
import com.localside.ai.data.ModelRepository
import com.localside.ai.data.SettingsStore
import com.localside.ai.engine.DeviceHardwareProfile
import com.localside.ai.engine.LocalInferenceEngine
import com.localside.ai.mcp.McpManager
import com.localside.ai.search.WebSearchClient
import com.localside.ai.util.AudioAttachmentHelper
import com.localside.ai.util.DocumentAttachmentHelper
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader

class AppContainer(application: Application) {
    val hardwareProfile: DeviceHardwareProfile = DeviceHardwareProfile.detect(application)
    val database: LocalSideDatabase = LocalSideDatabase(application)
    val settingsStore: SettingsStore = SettingsStore(application)
    val webSearchClient: WebSearchClient = WebSearchClient(application)
    val mcpManager: McpManager = McpManager(application, hardwareProfile, webSearchClient, settingsStore)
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

    override fun onTerminate() {
        super.onTerminate()
        container.inferenceEngine.shutdown()
    }
}
