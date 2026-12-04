package com.example.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Handyman
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.Handyman
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.R
import com.example.core.network.NetworkClients
import com.example.core.security.GoogleAuthHelper
import com.example.data.models.OmnikitRoutes
import com.example.di.OmnikitContainer
import com.example.features.downloader.DownloaderViewModel
import com.example.features.downloader.MediaPreviewScreen
import com.example.features.home.DownloaderHomeScreen
import com.example.features.settings.SettingsScreen
import com.example.features.settings.SettingsViewModel
import com.example.features.settings.UpdateStatusDialog
import com.example.features.settings.UpdateUiState
import com.example.features.utilities.CalculatorScreen
import com.example.features.utilities.CurrencyExchangeScreen
import com.example.features.utilities.CurrencyViewModel
import com.example.features.utilities.ToolsScreen
import com.example.owner.OwnerDashboardScreen
import com.example.owner.OwnerDashboardViewModel
import com.example.ui.MainViewModel

private data class BottomNavDest(
    val route: String,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

private val primaryDestinations = listOf(
    BottomNavDest(OmnikitRoutes.HOME, R.string.nav_home, Icons.Rounded.Home, Icons.Outlined.Home, "nav_home"),
    BottomNavDest(OmnikitRoutes.TOOLS, R.string.nav_tools, Icons.Rounded.Handyman, Icons.Outlined.Handyman, "nav_tools"),
    BottomNavDest(OmnikitRoutes.SETTINGS, R.string.nav_settings, Icons.Rounded.Settings, Icons.Outlined.Settings, "nav_settings")
)

@Composable
fun OmnikitAppRoot(
    container: OmnikitContainer,
    mainViewModel: MainViewModel,
    isDarkTheme: Boolean = true,
    openUpdateTrigger: Int = 0
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }

    val navController = rememberNavController()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route

    val preferences by mainViewModel.preferences.collectAsStateWithLifecycle()
    val currentUser by mainViewModel.currentUser.collectAsStateWithLifecycle()
    val isOwnerAuthorized by mainViewModel.isOwnerAuthorized.collectAsStateWithLifecycle()
    val pendingUpdate by mainViewModel.pendingUpdate.collectAsStateWithLifecycle()

    val downloaderViewModel: DownloaderViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                DownloaderViewModel(
                    repository = container.omnikitRepository,
                    analyticsTracker = container.analyticsTracker
                )
            }
        }
    )
    val currencyViewModel: CurrencyViewModel = viewModel(
        factory = viewModelFactory {
            initializer { CurrencyViewModel(NetworkClients.currencyApi, container.preferencesRepository) }
        }
    )
    val settingsViewModel: SettingsViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                SettingsViewModel(
                    updateManager = container.apkUpdateManager,
                    preferencesRepository = container.preferencesRepository,
                    analyticsTracker = container.analyticsTracker,
                    firestore = container.firestore,
                    auth = container.auth
                )
            }
        }
    )

    val updateState by settingsViewModel.updateState.collectAsStateWithLifecycle()

    LaunchedEffect(openUpdateTrigger) {
        if (openUpdateTrigger > 0) {
            settingsViewModel.presentAvailableUpdate(pendingUpdate)
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                settingsViewModel.refreshInstallPermission()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    if (currentRoute != OmnikitRoutes.SETTINGS && updateState !is UpdateUiState.Idle) {
        UpdateStatusDialog(
            state = updateState,
            onDownload = { settingsViewModel.startUpdateDownload(it) },
            onCancelDownload = { settingsViewModel.cancelUpdateDownload() },
            onInstall = { settingsViewModel.launchInstallerOrPermission() },
            onOpenUnknownSources = {
                runCatching {
                    context.startActivity(settingsViewModel.openUnknownSourcesSettingsIntent())
                }
            },
            onRequestSignIn = {
                settingsViewModel.dismissUpdateDialog()
                GoogleAuthHelper.onGoogleSignInClicked(
                    context = context,
                    credentialManager = credentialManager,
                    scope = scope,
                    onAuthSuccess = {
                        mainViewModel.refreshOwnerStatus()
                        settingsViewModel.checkForUpdatesManually()
                    },
                    onAuthError = {},
                    onAuthCancelled = {}
                )
            },
            onDismiss = { settingsViewModel.dismissUpdateDialog() }
        )
    }

    val topLevelRoutes = remember { primaryDestinations.map { it.route }.toSet() }
    val showTopLevelNav = currentRoute in topLevelRoutes

    val navigateToTopLevel: (String) -> Unit = { route ->
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            bottomBar = {
                if (showTopLevelNav && !useRail) {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surface,
                        tonalElevation = 1.dp
                    ) {
                        primaryDestinations.forEach { dest ->
                            val selected = currentRoute == dest.route
                            NavigationBarItem(
                                selected = selected,
                                onClick = { navigateToTopLevel(dest.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                        contentDescription = stringResource(dest.labelRes)
                                    )
                                },
                                label = {
                                    Text(
                                        text = stringResource(dest.labelRes),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                modifier = Modifier.testTag(dest.testTag)
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (showTopLevelNav && useRail) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surface,
                        modifier = Modifier
                            .fillMaxHeight()
                            .windowInsetsPadding(WindowInsets(0))
                    ) {
                        Spacer(Modifier.weight(0.1f))
                        primaryDestinations.forEach { dest ->
                            val selected = currentRoute == dest.route
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigateToTopLevel(dest.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                        contentDescription = stringResource(dest.labelRes)
                                    )
                                },
                                label = {
                                    Text(
                                        text = stringResource(dest.labelRes),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                modifier = Modifier.testTag(dest.testTag)
                            )
                        }
                        Spacer(Modifier.weight(1f))
                    }
                }

                Box(modifier = Modifier.weight(1f).fillMaxSize()) {
                    NavHost(
                        navController = navController,
                        startDestination = OmnikitRoutes.HOME
                    ) {
                        composable(OmnikitRoutes.HOME) {
                            DownloaderHomeScreen(
                                currentUser = currentUser,
                                isOwnerAuthorized = isOwnerAuthorized,
                                onAuthChanged = mainViewModel::refreshOwnerStatus,
                                onOpenOwnerConsole = {
                                    if (currentUser != null && isOwnerAuthorized) {
                                        navController.navigate(OmnikitRoutes.OWNER_DASHBOARD) {
                                            launchSingleTop = true
                                        }
                                    }
                                },
                                onStartDownload = { url ->
                                    if (downloaderViewModel.resolveForPreview(url)) {
                                        navController.navigate(OmnikitRoutes.DOWNLOAD_PREVIEW) {
                                            launchSingleTop = true
                                        }
                                    }
                                },
                                pendingUpdate = pendingUpdate,
                                onOpenUpdate = {
                                    settingsViewModel.presentAvailableUpdate(pendingUpdate)
                                }
                            )
                        }

                        composable(OmnikitRoutes.DOWNLOAD_PREVIEW) {
                            MediaPreviewScreen(
                                viewModel = downloaderViewModel,
                                onBack = { navController.popBackStack() }
                            )
                        }

                        composable(OmnikitRoutes.TOOLS) {
                            ToolsScreen(
                                onOpenTool = { tool ->
                                    navController.navigate(tool.route) {
                                        launchSingleTop = true
                                    }
                                }
                            )
                        }

                        composable(OmnikitRoutes.TOOL_CALCULATOR) {
                            CalculatorScreen(onBack = { navController.popBackStack() })
                        }

                        composable(OmnikitRoutes.TOOL_CURRENCY) {
                            CurrencyExchangeScreen(
                                currencyViewModel = currencyViewModel,
                                onBack = { navController.popBackStack() }
                            )
                        }

                        composable(OmnikitRoutes.SETTINGS) {
                            SettingsScreen(
                                preferences = preferences,
                                currentUser = currentUser,
                                settingsViewModel = settingsViewModel,
                                onSetThemeMode = mainViewModel::setThemeMode,
                                onAuthChanged = mainViewModel::refreshOwnerStatus
                            )
                        }

                        composable(OmnikitRoutes.OWNER_DASHBOARD) {
                            val activeOwner = currentUser
                            if (activeOwner == null || !isOwnerAuthorized) {
                                LaunchedEffect(Unit) {
                                    navController.popBackStack()
                                }
                            } else {
                                key(activeOwner.uid) {
                                    val ownerVm: OwnerDashboardViewModel = viewModel(
                                        key = activeOwner.uid,
                                        factory = viewModelFactory {
                                            initializer { OwnerDashboardViewModel(container.ownerRepository) }
                                        }
                                    )
                                    OwnerDashboardScreen(
                                        viewModel = ownerVm,
                                        ownerEmail = activeOwner.email.orEmpty(),
                                        onBack = { navController.popBackStack() }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
