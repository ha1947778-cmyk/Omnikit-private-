package com.example.features.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R

private data class PolicySection(val heading: String, val body: String)

private val privacySections = listOf(
    PolicySection(
        "1. Introduction",
        "Omnikit respects your privacy and aims to keep processing local and transparent. This Privacy Policy explains how Omnikit handles information when you use the Android application."
    ),
    PolicySection(
        "2. Information We Collect",
        "If you choose to sign in with Google, Omnikit receives your basic Google account identifier, display name, and email address via Firebase Authentication. For aggregate diagnostics, Omnikit generates a pseudonymous random installation identifier and counts non-personal app events (such as session starts, downloads, and app updates)."
    ),
    PolicySection(
        "3. Information We Do Not Collect",
        "Omnikit does not collect or access your contacts, SMS messages, call logs, unrelated device files, passwords, payment details, precise GPS location, microphone audio, or camera feed."
    ),
    PolicySection(
        "4. Link Input & Clipboard Handling",
        "Omnikit never silently reads your clipboard on startup or in the background. Clipboard content is read only when you explicitly tap the Paste button. Submitted media URLs are fetched only after you tap Download."
    ),
    PolicySection(
        "5. Downloaded Media & Local Storage",
        "Downloaded videos and audio files are stored locally on your device under Download/Omnikit/ using Android scoped storage (MediaStore). When you select Just MP3 and an audio-only track extraction is needed, processing happens locally on your device."
    ),
    PolicySection(
        "6. Calculator & Currency Exchange",
        "The Calculator runs entirely on your device without network access. Currency Exchange queries public European Central Bank reference rates from the Frankfurter API and caches recent rate tables locally for offline availability."
    ),
    PolicySection(
        "7. Google Sign-In & Firebase Services",
        "You can use Omnikit as a guest without signing in. Optional Google Sign-In uses Android Credential Manager and Firebase Authentication. Firebase Cloud Firestore and Firebase App Check are used for authenticated account sync and request integrity protection."
    ),
    PolicySection(
        "8. Analytics & Telemetry",
        "Aggregate usage metrics use a random installation identifier and app version number with local deduplication. Telemetry does not log your downloaded URLs, local media filenames, or calculator inputs."
    ),
    PolicySection(
        "9. Manual App Updates & Security",
        "Omnikit never downloads or installs updates automatically in the background. When you tap Check for Updates, Omnikit queries an HTTPS release manifest and verifies version numbers, package identity, SHA-256 checksums, and signing certificates before opening the Android installer."
    ),
    PolicySection(
        "10. App Permissions",
        "Omnikit requests only minimal permissions: Internet and Network State for media downloads, currency rates, sign-in, and updates; optional Notification permission (Android 13+) for download completion alerts; and Request Install Packages only when you confirm an update installation."
    ),
    PolicySection(
        "11. Third-Party Services & Sharing",
        "Omnikit does not sell or rent personal data. Network requests are sent only to the media host you request, the Frankfurter ECB currency endpoint, Google/Firebase services, and configured HTTPS release/analytics endpoints."
    ),
    PolicySection(
        "12. Data Retention & Deletion",
        "Local preferences and cached exchange rates remain on your device until you clear app storage or uninstall Omnikit. Signed-in users may sign out at any time or request deletion of account-linked cloud records via our support email."
    ),
    PolicySection(
        "13. Security Measures",
        "Omnikit enforces HTTPS transport (cleartext traffic disabled), scoped storage isolation, Firebase App Check verification, and cryptographic integrity checks for updates."
    ),
    PolicySection(
        "14. Children's Privacy",
        "Omnikit is not directed to children under the age of 13, and we do not knowingly collect personal information from children."
    ),
    PolicySection(
        "15. Your Choices & Rights",
        "You may use Omnikit without an account, decline optional notification permissions without blocking downloads, switch between Dark, Light, and System themes, and sign out of your Google account at any time."
    ),
    PolicySection(
        "16. Changes to This Policy",
        "If Omnikit's features or data practices change, this Privacy Policy will be updated in-app with a revised Effective Date."
    ),
    PolicySection(
        "17. Contact Information",
        "For privacy questions, support, or deletion requests, contact us at ha1947778@gmail.com."
    )
)

@Composable
fun PrivacyPolicyDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(R.string.settings_privacy_policy),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Effective Date: December 1, 2026",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState())
                    .testTag("privacy_policy_content"),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                privacySections.forEachIndexed { index, section ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = section.heading,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = section.body,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (index < privacySections.lastIndex) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("privacy_policy_close_button")
            ) {
                Text(stringResource(R.string.action_close))
            }
        }
    )
}
