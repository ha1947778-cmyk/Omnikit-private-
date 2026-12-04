package com.example

import android.content.ContextWrapper
import android.content.Intent
import android.content.res.AssetManager
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.core.preferences.ThemeMode
import com.example.core.security.configureAppCheck
import com.example.navigation.OmnikitAppRoot
import com.example.ui.MainViewModel
import com.example.ui.theme.OmnikitTheme
import com.example.updater.UpdateNotificationHelper
import java.util.Locale

class MainActivity : ComponentActivity() {
    private var openUpdateTrigger by mutableIntStateOf(0)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(UpdateNotificationHelper.EXTRA_OPEN_UPDATE_DIALOG, false)) {
            openUpdateTrigger++
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        configureAppCheck(this, intent)

        if (intent?.getBooleanExtra(UpdateNotificationHelper.EXTRA_OPEN_UPDATE_DIALOG, false) == true) {
            openUpdateTrigger++
        }

        val container = (application as OmnikitApplication).container

        setContent {
            val mainViewModel: MainViewModel = viewModel(
                factory = viewModelFactory {
                    initializer {
                        MainViewModel(
                            repository = container.omnikitRepository,
                            preferencesRepository = container.preferencesRepository,
                            analyticsTracker = container.analyticsTracker,
                            ownerRepository = container.ownerRepository,
                            auth = container.auth,
                            apkUpdateManager = container.apkUpdateManager,
                            firestore = container.firestore,
                            appContext = applicationContext
                        )
                    }
                }
            )

            val preferences by mainViewModel.preferences.collectAsStateWithLifecycle()
            val darkTheme = when (preferences.themeMode) {
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
            }

            DisposableEffect(darkTheme) {
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(
                        android.graphics.Color.TRANSPARENT,
                        android.graphics.Color.TRANSPARENT
                    ) { darkTheme },
                    navigationBarStyle = SystemBarStyle.auto(
                        android.graphics.Color.argb(0xe6, 0xFF, 0xFF, 0xFF),
                        android.graphics.Color.argb(0x80, 0x1b, 0x1b, 0x1b)
                    ) { darkTheme }
                )
                onDispose {}
            }

            val activityContext = this@MainActivity
            val localizedTuple = remember(preferences.language.code) {
                val locale = Locale.forLanguageTag(preferences.language.code)
                val config = Configuration(activityContext.resources.configuration).apply {
                    setLocale(locale)
                    setLayoutDirection(locale)
                }
                val configCtx = activityContext.createConfigurationContext(config)
                val wrapper = object : ContextWrapper(activityContext) {
                    override fun getResources(): Resources = configCtx.resources
                    override fun getAssets(): AssetManager = configCtx.assets
                }
                wrapper to configCtx.resources.configuration
            }
            val layoutDirection = if (preferences.language.isRtl) {
                LayoutDirection.Rtl
            } else {
                LayoutDirection.Ltr
            }

            CompositionLocalProvider(
                LocalContext provides localizedTuple.first,
                LocalConfiguration provides localizedTuple.second,
                LocalLayoutDirection provides layoutDirection,
                LocalActivityResultRegistryOwner provides activityContext,
                LocalOnBackPressedDispatcherOwner provides activityContext,
                LocalLifecycleOwner provides activityContext
            ) {
                OmnikitTheme(darkTheme = darkTheme, dynamicColor = false) {
                    OmnikitAppRoot(
                        container = container,
                        mainViewModel = mainViewModel,
                        isDarkTheme = darkTheme,
                        openUpdateTrigger = openUpdateTrigger
                    )
                }
            }
        }
    }
}
