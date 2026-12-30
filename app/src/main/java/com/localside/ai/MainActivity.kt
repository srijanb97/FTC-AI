package com.localside.ai

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.CompareArrows
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.localside.ai.ui.components.OnboardingModal
import com.localside.ai.ui.components.findActivity
import com.localside.ai.ui.screens.ChatScreen
import com.localside.ai.ui.screens.CompareScreen
import com.localside.ai.ui.screens.ModelsScreen
import com.localside.ai.ui.screens.SettingsScreen
import com.localside.ai.ui.screens.ToolsScreen
import com.localside.ai.ui.theme.LocalSideTheme
import com.localside.ai.ui.viewmodel.AppTab
import com.localside.ai.ui.viewmodel.LocalSideViewModel
import com.localside.ai.util.FeedbackHelper

class MainActivity : ComponentActivity() {
    private val viewModel: LocalSideViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        consumeShareIntent(intent)

        setContent {
            LocalSideTheme {
                LocalSideAppShell(viewModel = viewModel)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        consumeShareIntent(intent)
    }

    private fun consumeShareIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
            if (!sharedText.isNullOrBlank()) {
                viewModel.handleIncomingSharedText(sharedText)
                return
            }
        }
        val openSessionId = intent.getLongExtra(
            com.localside.ai.scheduler.ScheduledTaskWorker.EXTRA_OPEN_SESSION_ID,
            -1L
        )
        val scheduledPrompt = intent.getStringExtra(
            com.localside.ai.scheduler.ScheduledTaskWorker.EXTRA_RUN_SCHEDULED_PROMPT
        )
        if (openSessionId > 0L || !scheduledPrompt.isNullOrBlank()) {
            viewModel.handleScheduledNotificationTap(
                sessionId = openSessionId.takeIf { it > 0L },
                promptToRun = scheduledPrompt
            )
            intent.removeExtra(com.localside.ai.scheduler.ScheduledTaskWorker.EXTRA_OPEN_SESSION_ID)
            intent.removeExtra(com.localside.ai.scheduler.ScheduledTaskWorker.EXTRA_RUN_SCHEDULED_PROMPT)
        }
    }
}

private fun AppTab.icon(): ImageVector = when (this) {
    AppTab.CHAT -> Icons.AutoMirrored.Filled.Chat
    AppTab.COMPARE -> Icons.AutoMirrored.Filled.CompareArrows
    AppTab.TOOLS -> Icons.Default.Build
    AppTab.MODELS -> Icons.Default.Download
    AppTab.SETTINGS -> Icons.Default.Settings
}

@Composable
private fun LocalSideAppShell(viewModel: LocalSideViewModel) {
    val selectedTab by viewModel.selectedTab.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val snackbarMsg by viewModel.snackbarMessage.collectAsStateWithLifecycle()
    val pendingReviewPrompt by viewModel.pendingReviewPrompt.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val density = LocalDensity.current
    val isImeVisible = WindowInsets.ime.getBottom(density) > 0

    LaunchedEffect(snackbarMsg) {
        val msg = snackbarMsg
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearSnackbar()
        }
    }

    LaunchedEffect(pendingReviewPrompt) {
        if (pendingReviewPrompt) {
            viewModel.consumeReviewPrompt()
            FeedbackHelper.launchInAppReview(
                activity = activity,
                openStoreFallbackOnFailure = false
            )
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 640.dp

        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            snackbarHost = {
                SnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier.imePadding()
                )
            },
            bottomBar = {
                if (!useRail && !isImeVisible) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.background)
                            .navigationBarsPadding()
                    ) {
                        HorizontalDivider(thickness = 0.6.dp, color = MaterialTheme.colorScheme.outlineVariant)
                        NavigationBar(
                            containerColor = MaterialTheme.colorScheme.background,
                            tonalElevation = 0.dp,
                            windowInsets = WindowInsets(0, 0, 0, 0),
                            modifier = Modifier.height(56.dp)
                        ) {
                            AppTab.entries.forEach { tab ->
                                NavigationBarItem(
                                    selected = selectedTab == tab,
                                    onClick = { viewModel.selectTab(tab) },
                                    icon = {
                                        Icon(
                                            tab.icon(),
                                            contentDescription = tab.label,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    },
                                    label = null,
                                    alwaysShowLabel = false,
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = MaterialTheme.colorScheme.primary,
                                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        indicatorColor = MaterialTheme.colorScheme.surfaceVariant
                                    )
                                )
                            }
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding)
                    .imePadding()
            ) {
                if (useRail) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.background,
                        modifier = Modifier.fillMaxHeight()
                    ) {
                        AppTab.entries.forEach { tab ->
                            NavigationRailItem(
                                selected = selectedTab == tab,
                                onClick = { viewModel.selectTab(tab) },
                                icon = {
                                    Icon(
                                        tab.icon(),
                                        contentDescription = tab.label,
                                        modifier = Modifier.size(20.dp)
                                    )
                                },
                                label = { Text(tab.label, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }
                    VerticalDivider(thickness = 0.6.dp, color = MaterialTheme.colorScheme.outlineVariant)
                }

                Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    when (selectedTab) {
                        AppTab.CHAT -> ChatScreen(viewModel)
                        AppTab.COMPARE -> CompareScreen(viewModel)
                        AppTab.TOOLS -> ToolsScreen(viewModel)
                        AppTab.MODELS -> ModelsScreen(viewModel)
                        AppTab.SETTINGS -> SettingsScreen(viewModel)
                    }
                }
            }
        }

        if (!settings.hasCompletedOnboarding) {
            OnboardingModal(onFinish = { viewModel.completeOnboarding() })
        }
    }
}
