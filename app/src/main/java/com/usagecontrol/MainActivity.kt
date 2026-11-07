package com.usagecontrol

import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.navigation
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.usagecontrol.core.common.ArchiveLink
import com.usagecontrol.core.common.BatchLink
import com.usagecontrol.core.common.ScreenerLink
import com.usagecontrol.core.ui.theme.DoormanTheme
import com.usagecontrol.feature.learning.LearningScreen
import com.usagecontrol.feature.lockcontrol.LockControlScreen
import com.usagecontrol.feature.lockcontrol.modes.ModesScreen
import com.usagecontrol.feature.notifications.NowScreen
import com.usagecontrol.feature.notifications.apps.AppProfileScreen
import com.usagecontrol.feature.notifications.archive.ArchiveScreen
import com.usagecontrol.feature.notifications.archive.KeywordScreen
import com.usagecontrol.feature.notifications.held.HeldScreen
import com.usagecontrol.feature.notifications.stats.StatsScreen
import com.usagecontrol.feature.notifications.apps.AppsScreen
import com.usagecontrol.feature.notifications.lanes.LaneEditorScreen
import com.usagecontrol.feature.notifications.screener.ScreenerSheet
import com.usagecontrol.feature.onboarding.FeatureTourScreen
import com.usagecontrol.feature.onboarding.PermissionWalkthroughScreen
import com.usagecontrol.feature.onboarding.PermissionWalkthroughViewModel
import com.usagecontrol.feature.onboarding.QuickSetupScreen
import com.usagecontrol.feature.onboarding.WelcomeScreen
import com.usagecontrol.feature.rules.RuleEditorScreen
import com.usagecontrol.feature.rules.RuleListScreen
import com.usagecontrol.feature.screentime.ScreenTimeScreen
import com.usagecontrol.feature.settings.SettingsScreen
import com.usagecontrol.navigation.AppRoutes
import com.usagecontrol.navigation.AppScreen
import com.usagecontrol.service.context.ContextMonitorService
import com.usagecontrol.service.usage.UsageMonitorService
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    /** Open Screener request from a `doorman://screener` link; null when the sheet is closed. */
    private var screenerRequest by mutableStateOf<ScreenerRequest?>(null)

    /** Open Archive request (nonce) from a `doorman://archive` link (daily digest); null when handled. */
    private var archiveRequest by mutableStateOf<Long?>(null)

    /** Open held items for a lane from a `doorman://batch/<laneId>` link (batch summary Open); null when handled. */
    private var heldRequest by mutableStateOf<HeldRequest?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        startMonitoringServices()
        // Only a fresh launch reads the link; a recreate must not reopen a sheet the user closed.
        if (savedInstanceState == null) handleLink(intent)
        setContent {
            DoormanTheme {
                UsageControlAppContent(
                    screenerRequest = screenerRequest,
                    onScreenerDismissed = { screenerRequest = null },
                    archiveRequest = archiveRequest,
                    onArchiveOpened = { archiveRequest = null },
                    heldRequest = heldRequest,
                    onHeldOpened = { heldRequest = null },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleLink(intent)
    }

    private fun handleLink(intent: Intent?) {
        if (intent?.action == Intent.ACTION_VIEW && ArchiveLink.matches(intent.data)) {
            Log.i("Digest", "archive link opened")
            archiveRequest = System.nanoTime()
            return
        }
        if (intent?.action == Intent.ACTION_VIEW && BatchLink.matches(intent.data)) {
            val laneId = BatchLink.laneId(intent.data)
            Log.i("Batch", "batch link opened lane=$laneId")
            if (laneId != null) heldRequest = HeldRequest(laneId, System.nanoTime())
            return
        }
        handleScreenerLink(intent)
    }

    private fun handleScreenerLink(intent: Intent?) {
        val uri = intent?.data
        if (intent?.action != Intent.ACTION_VIEW || !ScreenerLink.matches(uri)) return
        val pkg = uri?.getQueryParameter(ScreenerLink.PARAM_PACKAGE)?.takeIf { it.isNotBlank() }
        Log.i("Lanes", "screener link opened pkg=$pkg")
        screenerRequest = ScreenerRequest(pkg, System.nanoTime())
    }

    private fun startMonitoringServices() {
        try {
            startForegroundService(Intent(this, UsageMonitorService::class.java))
            startForegroundService(Intent(this, ContextMonitorService::class.java))
        } catch (_: Exception) {
            // Services may fail to start if permissions not yet granted
        }
    }
}

/** Open a Batched lane's held items; [nonce] makes a repeat Open for the same lane a new request. */
data class HeldRequest(val laneId: Long, val nonce: Long)

/** A Screener sheet open request; [nonce] makes a repeat tap for the same app a new request. */
data class ScreenerRequest(val packageName: String?, val nonce: Long)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UsageControlAppContent(
    screenerRequest: ScreenerRequest? = null,
    onScreenerDismissed: () -> Unit = {},
    archiveRequest: Long? = null,
    onArchiveOpened: () -> Unit = {},
    heldRequest: HeldRequest? = null,
    onHeldOpened: () -> Unit = {},
    viewModel: MainViewModel = hiltViewModel(),
) {
    val startDestination by viewModel.startDestination.collectAsStateWithLifecycle()

    // While DataStore read is in flight, render empty box to prevent NavHost flicker
    if (startDestination == null) {
        Box(modifier = Modifier.fillMaxSize())
        return
    }

    val navController = rememberNavController()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route
    // Deep links wait until the main graph is showing (after onboarding completes or is skipped).
    val inMainGraph = navBackStackEntry?.destination?.parent?.route == "main"

    // Bottom bar + top bar only on the three tab routes; settings/rules/tour/etc. are pushed screens
    val currentTab = AppScreen.entries.firstOrNull { it.route == currentRoute }
    val showBottomBar = currentTab != null

    Scaffold(
        topBar = {
            if (currentTab != null) {
                TopAppBar(
                    title = { Text(stringResource(currentTab.labelRes)) },
                    actions = {
                        if (currentTab == AppScreen.NOW) {
                            IconButton(
                                modifier = Modifier.testTag("now_stats"),
                                onClick = { navController.navigate(AppRoutes.STATS) { launchSingleTop = true } },
                            ) {
                                Icon(Icons.Default.BarChart, contentDescription = "Stats")
                            }
                        }
                        IconButton(
                            modifier = Modifier.testTag("settings_gear"),
                            onClick = {
                                navController.navigate(AppRoutes.SETTINGS) { launchSingleTop = true }
                            },
                        ) {
                            Icon(Icons.Default.Settings, contentDescription = stringResource(R.string.settings))
                        }
                    },
                )
            }
        },
        bottomBar = {
            if (showBottomBar) {
                NavigationBar {
                    AppScreen.entries.forEach { screen ->
                        val label = stringResource(screen.labelRes)
                        NavigationBarItem(
                            modifier = Modifier.testTag("nav_tab_${screen.route}"),
                            selected = currentRoute == screen.route,
                            onClick = {
                                navController.navigate(screen.route) {
                                    popUpTo(navController.graph.findStartDestination().id) {
                                        saveState = true
                                    }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            icon = { Icon(screen.icon, contentDescription = label) },
                            label = { Text(label) },
                        )
                    }
                }
            }
        },
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = startDestination!!,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            // Onboarding nested graph -- removed from back stack on completion/skip
            navigation(startDestination = "onboarding/welcome", route = "onboarding") {
                composable("onboarding/welcome") {
                    // D007: onboarding_complete is written only by PermissionWalkthroughViewModel, so Skip goes through it.
                    val onboarding: PermissionWalkthroughViewModel = hiltViewModel()
                    WelcomeScreen(
                        onGetStarted = { navController.navigate("onboarding/tour") },
                        onSkip = {
                            onboarding.skipOnboarding {
                                navController.navigate("main") {
                                    popUpTo("onboarding") { inclusive = true }
                                }
                            }
                        },
                    )
                }
                composable("onboarding/tour") {
                    val onboarding: PermissionWalkthroughViewModel = hiltViewModel()
                    FeatureTourScreen(
                        onNext = { navController.navigate("onboarding/permissions") },
                        onSkip = {
                            onboarding.skipOnboarding {
                                navController.navigate("main") {
                                    popUpTo("onboarding") { inclusive = true }
                                }
                            }
                        },
                    )
                }
                composable("onboarding/permissions") {
                    PermissionWalkthroughScreen(
                        onComplete = {
                            navController.navigate("onboarding/quicksetup") {
                                popUpTo("onboarding/permissions") { inclusive = true }
                            }
                        }
                    )
                }
                composable("onboarding/quicksetup") {
                    QuickSetupScreen(
                        onComplete = {
                            navController.navigate("main") {
                                popUpTo("onboarding") { inclusive = true }
                            }
                        }
                    )
                }
            }

            // Main app nested graph -- startDestination is the Now tab
            navigation(startDestination = AppScreen.NOW.route, route = "main") {
                composable(AppScreen.NOW.route) {
                    NowScreen(
                        onOpenArchive = { navController.navigate(AppRoutes.ARCHIVE) { launchSingleTop = true } },
                        onOpenStats = { navController.navigate(AppRoutes.STATS) { launchSingleTop = true } },
                    )
                }
                composable(AppRoutes.STATS) {
                    StatsScreen(onNavigateBack = { navController.popBackStack() })
                }
                composable(
                    route = AppRoutes.HELD,
                    arguments = listOf(navArgument("laneId") { type = NavType.LongType }),
                ) {
                    HeldScreen(onNavigateBack = { navController.popBackStack() })
                }
                composable(AppRoutes.ARCHIVE) {
                    ArchiveScreen(
                        onNavigateBack = { navController.popBackStack() },
                        onOpenKeyword = { keyword -> navController.navigate(AppRoutes.keyword(keyword)) },
                    )
                }
                composable(
                    route = AppRoutes.KEYWORD,
                    arguments = listOf(navArgument("keyword") { type = NavType.StringType }),
                ) {
                    KeywordScreen(onNavigateBack = { navController.popBackStack() })
                }
                composable(AppScreen.APPS.route) {
                    AppsScreen(
                        onOpenApp = { pkg -> navController.navigate(AppRoutes.appProfile(pkg)) },
                    )
                }
                composable(AppScreen.MODES.route) { ModesScreen() }

                // Off-bar routes: still reachable by navigation, never shown in the bottom bar
                composable(AppRoutes.SCREEN_TIME) {
                    ScreenTimeScreen(
                        onNavigateToRules = { navController.navigate("rules/SCREEN_TIME") },
                    )
                }
                composable(AppRoutes.CONTROLS) {
                    LockControlScreen(
                        onNavigateToRules = { navController.navigate("rules/LOCK_SOUND") },
                    )
                }
                composable(AppRoutes.INSIGHTS) { LearningScreen() }
                composable(AppRoutes.SETTINGS) {
                    SettingsScreen(
                        onBack = { navController.popBackStack() },
                        onRevisitTour = { navController.navigate(AppRoutes.TOUR) },
                    )
                }

                composable(
                    route = AppRoutes.APP_PROFILE,
                    arguments = listOf(navArgument("packageName") { type = NavType.StringType }),
                ) {
                    AppProfileScreen(
                        onNavigateBack = { navController.popBackStack() },
                        onEditLane = { laneId -> navController.navigate(AppRoutes.laneEditor(laneId)) },
                    )
                }

                composable(
                    route = AppRoutes.LANE_EDITOR,
                    arguments = listOf(navArgument("laneId") { type = NavType.LongType; defaultValue = 0L }),
                ) {
                    LaneEditorScreen(onNavigateBack = { navController.popBackStack() })
                }

                composable(AppRoutes.TOUR) {
                    FeatureTourScreen(
                        onNext = { navController.popBackStack() },
                        onSkip = { navController.popBackStack() },
                    )
                }

                // Rule list (per-pillar or all)
                composable(
                    route = "rules/{pillar}",
                    arguments = listOf(navArgument("pillar") { type = NavType.StringType }),
                ) {
                    RuleListScreen(
                        onNavigateBack = { navController.popBackStack() },
                        onCreateRule = { pillar ->
                            val route = if (pillar != null) "rule-editor/0/$pillar" else "rule-editor/0/NOTIFICATION"
                            navController.navigate(route)
                        },
                        onEditRule = { ruleId ->
                            navController.navigate("rule-editor/$ruleId/NOTIFICATION")
                        },
                    )
                }

                // Rule editor (create or edit)
                composable(
                    route = "rule-editor/{ruleId}/{pillar}",
                    arguments = listOf(
                        navArgument("ruleId") { type = NavType.LongType; defaultValue = 0L },
                        navArgument("pillar") { type = NavType.StringType; defaultValue = "NOTIFICATION" },
                    ),
                ) {
                    RuleEditorScreen(
                        onNavigateBack = { navController.popBackStack() },
                    )
                }
            }
        }
    }

    // Digest tap: open the Archive once the main graph is showing; onboarding is not interrupted.
    LaunchedEffect(archiveRequest, inMainGraph) {
        if (archiveRequest == null || !inMainGraph) return@LaunchedEffect
        navController.navigate(AppRoutes.ARCHIVE) { launchSingleTop = true }
        onArchiveOpened()
    }

    // Batch summary Open: the lane's held items, once the main graph is showing.
    LaunchedEffect(heldRequest, inMainGraph) {
        val request = heldRequest ?: return@LaunchedEffect
        if (!inMainGraph) return@LaunchedEffect
        navController.navigate(AppRoutes.held(request.laneId)) { launchSingleTop = true }
        onHeldOpened()
    }

    // The Screener floats over whatever screen is showing (R014).
    screenerRequest?.let { request ->
        key(request.nonce) {
            ScreenerSheet(focusPackage = request.packageName, onDismiss = onScreenerDismissed)
        }
    }
}
