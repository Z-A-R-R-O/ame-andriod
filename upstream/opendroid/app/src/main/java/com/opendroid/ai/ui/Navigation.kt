package com.opendroid.ai.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.ui.draw.scale
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.opendroid.ai.ui.lovq.InAppEdgeOverlay
import com.opendroid.ai.ui.screens.*
import com.opendroid.ai.ui.theme.*
import com.opendroid.ai.ui.viewmodel.*

/**
 * Route names of the top-level navigation graph.
 *
 * Kept next to [navigateAfterSplash] and [navigateAfterOnboarding] so the back-stack
 * rules of the entry flow can be exercised without composing the screens themselves.
 */
object OpenDroidRoutes {
    const val SPLASH = "splash"
    const val ONBOARDING = "onboarding"
    const val MAIN = "main"
    const val BENCHMARK = "benchmark"
    const val VOICE_AUDITION = "voice_audition"
    const val MODEL_HUB = "model_hub"
    const val PRIVACY_POLICY = "privacy_policy"
    const val TERMS_OF_USE = "terms_of_use"
    const val HELP_CENTER = "help_center"
    const val LICENSE = "license"
    const val ABOUT = "about"
    const val AUTO_REPLY_SETTINGS = "auto_reply_settings"
    const val NOTIFICATION_HISTORY = "notification_history"
    const val PERMISSIONS = "permissions"
    const val CRASH_LOG = "crash_log"
    const val ROUTINES = "routines"
    const val SOCIAL = "social"
}

/**
 * Leaves the splash screen for onboarding or the main dashboard, dropping splash from the
 * back stack so system back from the first real screen exits the app instead of replaying it.
 */
fun NavHostController.navigateAfterSplash(isOnboardingCompleted: Boolean) {
    val destination = if (isOnboardingCompleted) OpenDroidRoutes.MAIN else OpenDroidRoutes.ONBOARDING
    navigate(destination) {
        popUpTo(OpenDroidRoutes.SPLASH) { inclusive = true }
    }
}

/** Enters the dashboard after onboarding, so back never returns to the completed flow. */
fun NavHostController.navigateAfterOnboarding() {
    navigate(OpenDroidRoutes.MAIN) {
        popUpTo(OpenDroidRoutes.ONBOARDING) { inclusive = true }
    }
}

@Composable
fun OpenDroidNavigation(
    navController: NavHostController = rememberNavController()
) {
    NavHost(
        navController = navController,
        startDestination = OpenDroidRoutes.SPLASH,
        modifier = Modifier.fillMaxSize().background(AppTheme.colors.background),
        enterTransition = {
            fadeIn(animationSpec = tween(300)) + slideIntoContainer(
                AnimatedContentTransitionScope.SlideDirection.Start,
                animationSpec = tween(300, easing = FastOutSlowInEasing)
            )
        },
        exitTransition = {
            fadeOut(animationSpec = tween(250)) + slideOutOfContainer(
                AnimatedContentTransitionScope.SlideDirection.Start,
                targetOffset = { it / 4 },
                animationSpec = tween(250, easing = FastOutSlowInEasing)
            )
        },
        popEnterTransition = {
            fadeIn(animationSpec = tween(300)) + slideIntoContainer(
                AnimatedContentTransitionScope.SlideDirection.End,
                initialOffset = { it / 4 },
                animationSpec = tween(300, easing = FastOutSlowInEasing)
            )
        },
        popExitTransition = {
            fadeOut(animationSpec = tween(250)) + slideOutOfContainer(
                AnimatedContentTransitionScope.SlideDirection.End,
                animationSpec = tween(250, easing = FastOutSlowInEasing)
            )
        }
    ) {
        composable(OpenDroidRoutes.SPLASH) {
            val startupViewModel: StartupViewModel = hiltViewModel()
            val startDestination by startupViewModel.startDestination.collectAsState()
            var splashFinished by remember { mutableStateOf(false) }

            SplashScreen(onNavigateNext = { splashFinished = true })

            // The destination is decided off the main thread, so wait for both the animation and
            // the decrypted profile check rather than guessing a route.
            LaunchedEffect(splashFinished, startDestination) {
                val destination = startDestination
                if (splashFinished && destination != null) {
                    navController.navigateAfterSplash(
                        isOnboardingCompleted = destination == StartDestination.MAIN
                    )
                }
            }
        }

        composable(OpenDroidRoutes.ONBOARDING) {
            OnboardingScreen(
                onFinished = { navController.navigateAfterOnboarding() }
            )
        }

        composable(OpenDroidRoutes.MAIN) {
            MainDashboard(
                onNavigateToBenchmark = {
                    navController.navigate(OpenDroidRoutes.BENCHMARK)
                },
                onNavigateToVoiceAudition = {
                    navController.navigate(OpenDroidRoutes.VOICE_AUDITION)
                },
                onNavigateToModelHub = {
                    navController.navigate(OpenDroidRoutes.MODEL_HUB)
                },
                onNavigateToPrivacyPolicy = {
                    navController.navigate(OpenDroidRoutes.PRIVACY_POLICY)
                },
                onNavigateToTermsOfUse = {
                    navController.navigate(OpenDroidRoutes.TERMS_OF_USE)
                },
                onNavigateToHelpCenter = {
                    navController.navigate(OpenDroidRoutes.HELP_CENTER)
                },
                onNavigateToLicense = {
                    navController.navigate(OpenDroidRoutes.LICENSE)
                },
                onNavigateToAbout = {
                    navController.navigate(OpenDroidRoutes.ABOUT)
                },
                onNavigateToAutoReply = {
                    navController.navigate(OpenDroidRoutes.AUTO_REPLY_SETTINGS)
                },
                onNavigateToNotificationHistory = {
                    navController.navigate(OpenDroidRoutes.NOTIFICATION_HISTORY)
                },
                onNavigateToPermissions = {
                    navController.navigate(OpenDroidRoutes.PERMISSIONS)
                },
                onNavigateToCrashLog = {
                    navController.navigate(OpenDroidRoutes.CRASH_LOG)
                },
                onNavigateToRoutines = {
                    navController.navigate(OpenDroidRoutes.ROUTINES)
                }
            )
        }

        composable(OpenDroidRoutes.BENCHMARK) {
            val settingsViewModel: SettingsViewModel = hiltViewModel()
            BenchmarkScreen(
                viewModel = settingsViewModel,
                onNavigateBack = {
                    navController.popBackStack()
                }
            )
        }

        composable(OpenDroidRoutes.VOICE_AUDITION) {
            val auditionViewModel: VoiceAuditionViewModel = hiltViewModel()
            VoiceAuditionScreen(
                viewModel = auditionViewModel,
                onNavigateBack = {
                    navController.popBackStack()
                }
            )
        }

        composable(OpenDroidRoutes.MODEL_HUB) {
            val modelHubViewModel: ModelHubViewModel = hiltViewModel()
            ModelHubScreen(
                viewModel = modelHubViewModel,
                onNavigateBack = {
                    navController.popBackStack()
                }
            )
        }

        composable(OpenDroidRoutes.PRIVACY_POLICY) {
            PrivacyPolicyScreen(
                onNavigateBack = {
                    navController.popBackStack()
                }
            )
        }

        composable(OpenDroidRoutes.ABOUT) {
            AboutScreen(
                onNavigateBack = {
                    navController.popBackStack()
                }
            )
        }

        composable(OpenDroidRoutes.TERMS_OF_USE) {
            TermsOfUseScreen(
                onNavigateBack = {
                    navController.popBackStack()
                }
            )
        }

        composable(OpenDroidRoutes.HELP_CENTER) {
            HelpCenterScreen(
                onNavigateBack = {
                    navController.popBackStack()
                }
            )
        }

        composable(OpenDroidRoutes.LICENSE) {
            LicenseScreen(
                onNavigateBack = {
                    navController.popBackStack()
                }
            )
        }

        composable(OpenDroidRoutes.AUTO_REPLY_SETTINGS) {
            val autoReplyViewModel = hiltViewModel<AutoReplyViewModel>()
            AutoReplySettingsScreen(
                viewModel = autoReplyViewModel,
                onBack = {
                    navController.popBackStack()
                }
            )
        }

        composable(OpenDroidRoutes.NOTIFICATION_HISTORY) {
            val historyViewModel = hiltViewModel<NotificationHistoryViewModel>()
            NotificationHistoryScreen(
                notificationDao = historyViewModel.notificationDao,
                onClearAll = historyViewModel::clearAll,
                onBack = {
                    navController.popBackStack()
                }
            )
        }

        composable(OpenDroidRoutes.PERMISSIONS) {
            PermissionsScreen(
                onNavigateBack = {
                    navController.popBackStack()
                }
            )
        }

        composable(OpenDroidRoutes.CRASH_LOG) {
            CrashLogScreen(
                viewModel = hiltViewModel(),
                onBack = {
                    navController.popBackStack()
                }
            )
        }

        composable(OpenDroidRoutes.ROUTINES) {
            val routineViewModel: com.opendroid.ai.ui.viewmodel.RoutineViewModel = hiltViewModel()
            com.opendroid.ai.ui.screens.RoutinesScreen(
                viewModel = routineViewModel,
                onBack = {
                    navController.popBackStack()
                }
            )
        }

        composable(OpenDroidRoutes.SOCIAL) {
            val socialViewModel: SocialViewModel = hiltViewModel()
            SocialScreen(viewModel = socialViewModel)
        }
    }
}

sealed class Screen(val route: String, val title: String, val icon: ImageVector) {
    object Home : Screen("home", "Home", Icons.Default.AutoAwesome)
    object Chat : Screen("chat", "Chat", Icons.Default.Chat)
    object Plan : Screen("plan", "Tasks", Icons.Default.List)
    object Space : Screen("space", "Space", Icons.Default.Widgets)
    object Memory : Screen("memory", "Memory", Icons.Default.Star)
    object Social : Screen("social", "Social", Icons.Default.Share)
    object Macros : Screen("macros", "Macros", Icons.Default.Build)
    object History : Screen("history", "Logs", Icons.Default.History)
    object Settings : Screen("settings", "Settings", Icons.Default.Settings)
}

@Composable
fun MainDashboard(
    onNavigateToBenchmark: () -> Unit,
    onNavigateToVoiceAudition: () -> Unit = {},
    onNavigateToModelHub: () -> Unit = {},
    onNavigateToPrivacyPolicy: () -> Unit,
    onNavigateToTermsOfUse: () -> Unit,
    onNavigateToHelpCenter: () -> Unit,
    onNavigateToLicense: () -> Unit,
    onNavigateToAbout: () -> Unit,
    onNavigateToAutoReply: () -> Unit = {},
    onNavigateToNotificationHistory: () -> Unit = {},
    onNavigateToPermissions: () -> Unit = {},
    onNavigateToCrashLog: () -> Unit = {},
    onNavigateToRoutines: () -> Unit = {}
) {
    val context = LocalContext.current

    val homeViewModel: HomeViewModel = hiltViewModel()
    val experienceState by homeViewModel.experienceState.collectAsState()

    val micEdgeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        homeViewModel.onMicPermissionChanged()
        if (granted) {
            homeViewModel.startEdgeVoiceQuery()
        }
    }

    var recordAudioServiceStarted by remember { mutableStateOf(false) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                homeViewModel.refreshOverlayPermission()
                val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                if (granted && !recordAudioServiceStarted) {
                    recordAudioServiceStarted = true
                    com.opendroid.ai.core.service.OpenDroidService.start(context)
                }
                val overlayAllowed = experienceState.edgeConfig.enabled &&
                    com.opendroid.ai.core.aora.AoraHardwareCapabilityAudit.canDrawOverlays(context)
                val edgeIntent = android.content.Intent(context, com.opendroid.ai.core.aora.AoraEdgeOverlayService::class.java)
                if (overlayAllowed) {
                    runCatching { context.startService(edgeIntent) }
                } else {
                    runCatching { context.stopService(edgeIntent) }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val reducedMotion = rememberReducedMotionEnabled()
    var currentTab by remember { mutableStateOf<Screen>(Screen.Home) }
    var requestedSettingsCategory by remember { mutableStateOf<String?>(null) }
    val pendingEdgeNav by com.opendroid.ai.core.aora.AoraOverlayNavigationBridge.pendingTarget.collectAsState()
    LaunchedEffect(pendingEdgeNav) {
        val target = pendingEdgeNav
        if (target != null) {
            if (target.route == "settings") {
                currentTab = Screen.Settings
                requestedSettingsCategory = target.categoryName
            }
            com.opendroid.ai.core.aora.AoraOverlayNavigationBridge.consumeIfMatches(target)
        }
    }

    // Ensure background/foreground permission changes propagate to the coordinator immediately
    // without forcing non-Home ViewModels & Room DAOs onto startup.
    LaunchedEffect(Unit) {
        homeViewModel.onMicPermissionChanged()
    }

    val tabs = listOf(
        Screen.Home,
        Screen.Chat,
        Screen.Plan,
        Screen.Space,
        Screen.Settings
    )

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
        bottomBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(AppTheme.colors.background)
            ) {
                HorizontalDivider(
                    thickness = 0.75.dp,
                    color = AppTheme.colors.borderColor.copy(alpha = 0.75f)
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .height(54.dp)
                        .padding(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    tabs.forEach { tab ->
                        val isSelected = currentTab == tab
                        val iconScale by animateFloatAsState(
                            targetValue = if (isSelected && !reducedMotion) 1.08f else 1.0f,
                            animationSpec = if (reducedMotion) {
                                tween(0)
                            } else {
                                spring(
                                    dampingRatio = Spring.DampingRatioNoBouncy,
                                    stiffness = Spring.StiffnessMediumLow
                                )
                            },
                            label = "tabIconScale"
                        )
                        IconButton(
                            onClick = { currentTab = tab },
                            modifier = Modifier.size(52.dp)
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.size(40.dp)
                            ) {
                                if (isSelected) {
                                    Box(
                                        modifier = Modifier
                                            .size(28.dp)
                                            .background(
                                                brush = androidx.compose.ui.graphics.Brush.radialGradient(
                                                    colors = listOf(
                                                        AppTheme.colors.textPrimary.copy(alpha = 0.24f),
                                                        Color.Transparent
                                                    )
                                                ),
                                                shape = androidx.compose.foundation.shape.CircleShape
                                            )
                                    )
                                }
                                Icon(
                                    imageVector = tab.icon,
                                    contentDescription = tab.title,
                                    modifier = Modifier
                                        .size(23.dp)
                                        .scale(iconScale),
                                    tint = if (isSelected) {
                                        AppTheme.colors.textPrimary
                                    } else {
                                        AppTheme.colors.textSecondary.copy(alpha = 0.72f)
                                    }
                                )
                            }
                        }
                    }
                }
            }
        },
        containerColor = AppTheme.colors.background
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .consumeWindowInsets(paddingValues)
        ) {
            AnimatedContent(
                targetState = currentTab,
                transitionSpec = {
                    if (reducedMotion) {
                        fadeIn(tween(0)).togetherWith(fadeOut(tween(0)))
                    } else {
                        fadeIn(animationSpec = tween(200))
                            .togetherWith(fadeOut(animationSpec = tween(160)))
                    }
                },
                label = "DashboardTabTransition"
            ) { tab ->
                when (tab) {
                    Screen.Home -> HomeScreen(
                        viewModel = homeViewModel,
                        onOpenChat = { currentTab = Screen.Chat },
                        onOpenPlans = { currentTab = Screen.Plan },
                        onOpenSettings = { currentTab = Screen.Settings }
                    )
                    Screen.Chat -> ChatScreen(
                        viewModel = hiltViewModel<ChatViewModel>(),
                        onOpenSettings = { currentTab = Screen.Settings }
                    )
                    Screen.Plan -> PlanScreen(viewModel = hiltViewModel<PlanViewModel>())
                    Screen.Space -> SpaceScreen(
                        memoryViewModel = hiltViewModel<MemoryViewModel>(),
                        socialViewModel = hiltViewModel<SocialViewModel>(),
                        macroViewModel = hiltViewModel<MacroViewModel>(),
                        historyViewModel = hiltViewModel<HistoryViewModel>(),
                        onNavigateToRoutines = onNavigateToRoutines
                    )
                    Screen.Memory -> MemoryScreen(viewModel = hiltViewModel<MemoryViewModel>())
                    Screen.Social -> SocialScreen(viewModel = hiltViewModel<SocialViewModel>())
                    Screen.Macros -> MacrosScreen(
                        viewModel = hiltViewModel<MacroViewModel>(),
                        onNavigateToRoutines = onNavigateToRoutines
                    )
                    Screen.History -> LogsScreen(viewModel = hiltViewModel<HistoryViewModel>())
                    Screen.Settings -> SettingsScreen(
                        viewModel = hiltViewModel<SettingsViewModel>(),
                        onNavigateToBenchmark = onNavigateToBenchmark,
                        onNavigateToVoiceAudition = onNavigateToVoiceAudition,
                        onNavigateToModelHub = onNavigateToModelHub,
                        onNavigateToPrivacyPolicy = onNavigateToPrivacyPolicy,
                        onNavigateToTermsOfUse = onNavigateToTermsOfUse,
                        onNavigateToHelpCenter = onNavigateToHelpCenter,
                        onNavigateToLicense = onNavigateToLicense,
                        onNavigateToAbout = onNavigateToAbout,
                        onNavigateToAutoReply = onNavigateToAutoReply,
                        onNavigateToNotificationHistory = onNavigateToNotificationHistory,
                        onNavigateToPermissions = onNavigateToPermissions,
                        onNavigateToCrashLog = onNavigateToCrashLog,
                        onNavigateToRoutines = onNavigateToRoutines,
                        requestedCategoryName = requestedSettingsCategory,
                        onRequestedCategoryConsumed = { requestedSettingsCategory = null }
                    )
                }
            }
        }
        }
        InAppEdgeOverlay(
            experience = experienceState,
            lovqController = homeViewModel.lovqController,
            assetStore = homeViewModel.lovqAssetStore,
            onHandleTap = {
                val hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                if (!hasMic && !experienceState.panelOpen) {
                    homeViewModel.openEdgePanel()
                    micEdgeLauncher.launch(Manifest.permission.RECORD_AUDIO)
                } else {
                    homeViewModel.onEdgeHandleTap()
                }
            },
            onSwipeInward = { homeViewModel.onEdgeHandleSwipeInward() },
            onHoldStart = {
                val hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                if (!hasMic) {
                    homeViewModel.openEdgePanel()
                    micEdgeLauncher.launch(Manifest.permission.RECORD_AUDIO)
                } else {
                    homeViewModel.onEdgeHoldStart()
                }
            },
            onHoldRelease = { homeViewModel.onEdgeHoldRelease() },
            onHoldCancel = { homeViewModel.onEdgeHoldCancel() },
            onMinimize = { homeViewModel.onEdgePanelMinimize() },
            onMicClick = {
                val hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                if (!hasMic) {
                    micEdgeLauncher.launch(Manifest.permission.RECORD_AUDIO)
                } else {
                    homeViewModel.onEdgeHandleTap()
                }
            },
            onStopClick = { homeViewModel.onEdgeStop() },
            onOpenHome = {
                currentTab = Screen.Home
                homeViewModel.onEdgePanelMinimize()
            }
        )
    }
}
