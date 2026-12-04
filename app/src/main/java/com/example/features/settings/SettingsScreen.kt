package com.example.features.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Policy
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.BuildConfig
import com.example.R
import com.example.core.preferences.ThemeMode
import com.example.core.preferences.UserPreferences
import com.example.core.security.GoogleAuthHelper
import com.example.core.utils.FormatUtils
import com.example.ui.components.ErrorBanner
import com.google.firebase.auth.FirebaseUser
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(
    preferences: UserPreferences,
    currentUser: FirebaseUser?,
    settingsViewModel: SettingsViewModel,
    onSetThemeMode: (ThemeMode) -> Unit,
    onAuthChanged: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val credentialManager = remember(context) { CredentialManager.create(context) }

    val updateState by settingsViewModel.updateState.collectAsStateWithLifecycle()

    var showPrivacyDialog by remember { mutableStateOf(false) }
    var showSupportDialog by remember { mutableStateOf(false) }
    var isSigningIn by remember { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                settingsViewModel.refreshInstallPermission()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Global UpdateStatusDialog is also rendered at AppRoot level; keep Settings self-contained when tested standalone.
    if (updateState !is UpdateUiState.Idle) {
        UpdateStatusDialog(
            state = updateState,
            onDownload = { settingsViewModel.startUpdateDownload(it) },
            onCancelDownload = { settingsViewModel.cancelUpdateDownload() },
            onInstall = { settingsViewModel.launchInstallerOrPermission() },
            onOpenUnknownSources = {
                runCatching {
                    context.startActivity(settingsViewModel.openUnknownSourcesSettingsIntent())
                }.onFailure {
                    scope.launch {
                        snackbarHostState.showSnackbar("Enable 'Install unknown apps' for Omnikit in Android Settings.")
                    }
                }
            },
            onRequestSignIn = {
                settingsViewModel.dismissUpdateDialog()
                isSigningIn = true
                GoogleAuthHelper.onGoogleSignInClicked(
                    context = context,
                    credentialManager = credentialManager,
                    scope = scope,
                    onAuthSuccess = {
                        isSigningIn = false
                        onAuthChanged()
                        settingsViewModel.checkForUpdatesManually()
                    },
                    onAuthError = { err ->
                        isSigningIn = false
                        scope.launch { snackbarHostState.showSnackbar(err) }
                    },
                    onAuthCancelled = { isSigningIn = false }
                )
            },
            onDismiss = { settingsViewModel.dismissUpdateDialog() }
        )
    }

    if (showPrivacyDialog) {
        PrivacyPolicyDialog(onDismiss = { showPrivacyDialog = false })
    }

    if (showSupportDialog) {
        AlertDialog(
            onDismissRequest = { showSupportDialog = false },
            title = { Text(stringResource(R.string.settings_support)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Email: ha1947778@gmail.com",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = stringResource(R.string.settings_version_format, BuildConfig.VERSION_NAME),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        FormatUtils.copyToClipboard(context, "Support Email", "ha1947778@gmail.com")
                        showSupportDialog = false
                        scope.launch { snackbarHostState.showSnackbar("Support email copied.") }
                    }
                ) {
                    Text("Copy Email")
                }
            },
            dismissButton = {
                TextButton(onClick = { showSupportDialog = false }) {
                    Text(stringResource(R.string.action_close))
                }
            }
        )
    }

    Scaffold(
        contentWindowInsets = androidx.compose.foundation.layout.WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        modifier = modifier
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            LazyColumn(
                modifier = Modifier
                    .widthIn(max = 720.dp)
                    .fillMaxSize()
                    .testTag("settings_list"),
                contentPadding = PaddingValues(20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                item {
                    Text(
                        text = stringResource(R.string.settings_title),
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold
                    )
                }

                // 1. Check for Updates
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        shape = MaterialTheme.shapes.large,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.SystemUpdate,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Spacer(Modifier.width(12.dp))
                                Column {
                                    Text(
                                        text = stringResource(R.string.settings_updates),
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = stringResource(R.string.settings_version_format, BuildConfig.VERSION_NAME),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Spacer(Modifier.width(12.dp))
                            Button(
                                onClick = { settingsViewModel.checkForUpdatesManually() },
                                modifier = Modifier.testTag("check_updates_button")
                            ) {
                                Text("Check")
                            }
                        }
                    }
                }

                // 2. Google Account
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        shape = MaterialTheme.shapes.large,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_account_card")
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = if (currentUser != null) Icons.Rounded.CloudDone else Icons.Rounded.AccountCircle,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = stringResource(R.string.settings_account),
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = currentUser?.email?.takeIf { it.isNotBlank() }
                                            ?: "Guest mode · Optional Google Sign-In",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }

                            if (currentUser == null) {
                                Button(
                                    enabled = !isSigningIn,
                                    onClick = {
                                        isSigningIn = true
                                        GoogleAuthHelper.onGoogleSignInClicked(
                                            context = context,
                                            credentialManager = credentialManager,
                                            scope = scope,
                                            onAuthSuccess = {
                                                isSigningIn = false
                                                onAuthChanged()
                                                scope.launch { snackbarHostState.showSnackbar("Signed in with Google.") }
                                            },
                                            onAuthError = { err ->
                                                isSigningIn = false
                                                scope.launch { snackbarHostState.showSnackbar(err) }
                                            },
                                            onAuthCancelled = { isSigningIn = false }
                                        )
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("google_sign_in_button")
                                ) {
                                    Text(if (isSigningIn) "Signing in..." else stringResource(R.string.action_sign_in_google))
                                }
                            } else {
                                OutlinedButton(
                                    onClick = {
                                        GoogleAuthHelper.signOut(credentialManager, scope) {
                                            onAuthChanged()
                                            scope.launch { snackbarHostState.showSnackbar("Signed out.") }
                                        }
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("google_sign_out_button")
                                ) {
                                    Text(stringResource(R.string.action_sign_out))
                                }
                            }
                        }
                    }
                }

                // 3. Appearance (Dark / Light / System)
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        shape = MaterialTheme.shapes.large,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Rounded.Palette,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Spacer(Modifier.width(12.dp))
                                Text(
                                    text = stringResource(R.string.settings_appearance),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                FilterChip(
                                    selected = preferences.themeMode == ThemeMode.DARK,
                                    onClick = { onSetThemeMode(ThemeMode.DARK) },
                                    label = {
                                        Text(
                                            stringResource(R.string.theme_dark),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("theme_dark_chip")
                                )
                                FilterChip(
                                    selected = preferences.themeMode == ThemeMode.LIGHT,
                                    onClick = { onSetThemeMode(ThemeMode.LIGHT) },
                                    label = {
                                        Text(
                                            stringResource(R.string.theme_light),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("theme_light_chip")
                                )
                                FilterChip(
                                    selected = preferences.themeMode == ThemeMode.SYSTEM,
                                    onClick = { onSetThemeMode(ThemeMode.SYSTEM) },
                                    label = {
                                        Text(
                                            stringResource(R.string.theme_system),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("theme_system_chip")
                                )
                            }
                        }
                    }
                }

                // 4, 5, 6: Privacy Policy, Contact & Support, App Version
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        shape = MaterialTheme.shapes.large,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column {
                            SettingsActionRow(
                                icon = Icons.Rounded.Policy,
                                title = stringResource(R.string.settings_privacy_policy),
                                onClick = { showPrivacyDialog = true },
                                modifier = Modifier.testTag("settings_privacy_policy_row")
                            )
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                            SettingsActionRow(
                                icon = Icons.Rounded.Email,
                                title = stringResource(R.string.settings_support),
                                onClick = { showSupportDialog = true },
                                modifier = Modifier.testTag("settings_support_row")
                            )
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Info,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Spacer(Modifier.width(12.dp))
                                Text(
                                    text = stringResource(R.string.settings_app_version),
                                    style = MaterialTheme.typography.bodyLarge,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = BuildConfig.VERSION_NAME,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsActionRow(
    icon: ImageVector,
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(12.dp))
        Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null)
    }
}

@Composable
fun UpdateStatusDialog(
    state: UpdateUiState,
    onDownload: (com.example.updater.UpdateManifest) -> Unit,
    onCancelDownload: () -> Unit,
    onInstall: () -> Unit,
    onOpenUnknownSources: () -> Unit,
    onRequestSignIn: (() -> Unit)? = null,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("App Update") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when (state) {
                    UpdateUiState.Idle -> Unit
                    UpdateUiState.Checking -> {
                        Text("Checking for updates...")
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    UpdateUiState.UpToDate -> {
                        Text("You are running the latest version of Omnikit (v${BuildConfig.VERSION_NAME}).")
                    }
                    UpdateUiState.SignInRequired -> {
                        Text(
                            "Sign in with your Google Account to receive automatic in-app update notifications and install releases directly inside Omnikit."
                        )
                    }
                    is UpdateUiState.Available -> {
                        Text(
                            "New Version Available: v${state.manifest.versionName}",
                            fontWeight = FontWeight.Bold
                        )
                        if (state.manifest.releaseNotes.isNotEmpty()) {
                            Text("What's new:", style = MaterialTheme.typography.labelLarge)
                            state.manifest.releaseNotes.forEach { note ->
                                Text("• $note", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    is UpdateUiState.Downloading -> {
                        Text("Downloading Omnikit-v${state.manifest.versionName}.apk...")
                        if (state.totalBytes > 0) {
                            val ratio = (state.bytesDownloaded.toFloat() / state.totalBytes).coerceIn(0f, 1f)
                            LinearProgressIndicator(progress = { ratio }, modifier = Modifier.fillMaxWidth())
                            Text(
                                "${FormatUtils.formatFileSize(state.bytesDownloaded)} / ${FormatUtils.formatFileSize(state.totalBytes)}",
                                style = MaterialTheme.typography.bodySmall
                            )
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                    }
                    is UpdateUiState.ReadyToInstall -> {
                        Text("Update package verified and ready to install.")
                        if (state.needsPermission) {
                            Text(
                                "Allow 'Install unknown apps' for Omnikit before launching the installer.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                    is UpdateUiState.Error -> {
                        ErrorBanner(message = state.message)
                    }
                }
            }
        },
        confirmButton = {
            when (state) {
                is UpdateUiState.Available -> {
                    Button(onClick = { onDownload(state.manifest) }) { Text("Update Now") }
                }
                UpdateUiState.SignInRequired -> {
                    if (onRequestSignIn != null) {
                        Button(onClick = onRequestSignIn) { Text(stringResource(R.string.action_sign_in_google)) }
                    } else {
                        TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) }
                    }
                }
                is UpdateUiState.ReadyToInstall -> {
                    if (state.needsPermission) {
                        Button(onClick = onOpenUnknownSources) { Text("Allow Permission") }
                    } else {
                        Button(onClick = onInstall) { Text("Install Update") }
                    }
                }
                is UpdateUiState.Downloading -> {
                    TextButton(onClick = onCancelDownload) { Text(stringResource(R.string.action_cancel)) }
                }
                else -> {
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) }
                }
            }
        },
        dismissButton = {
            if (state is UpdateUiState.Available || state is UpdateUiState.ReadyToInstall || state is UpdateUiState.SignInRequired) {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) }
            }
        }
    )
}
