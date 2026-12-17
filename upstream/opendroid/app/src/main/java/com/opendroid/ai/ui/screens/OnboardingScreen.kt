package com.opendroid.ai.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MicNone
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.opendroid.ai.core.voice.AudioSessionState
import com.opendroid.ai.ui.components.AmeCard
import com.opendroid.ai.ui.components.AmeErrorBanner
import com.opendroid.ai.ui.components.AmeInputField
import com.opendroid.ai.ui.components.AmePresenceIndicator
import com.opendroid.ai.ui.components.AmePrimaryButton
import com.opendroid.ai.ui.components.AmeSecondaryButton
import com.opendroid.ai.ui.theme.AmeSpacing
import com.opendroid.ai.ui.theme.AppTheme
import com.opendroid.ai.ui.viewmodel.OnboardingViewModel
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

enum class OnboardingStage {
    WELCOME,
    INTRODUCTION,
    PERMISSIONS
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OnboardingScreen(
    onFinished: () -> Unit,
    viewModel: OnboardingViewModel = hiltViewModel()
) {
    val colors = AppTheme.colors
    var stage by rememberSaveable { mutableStateOf(OnboardingStage.WELCOME) }
    val uiState by viewModel.uiState.collectAsState()
    val initialTabTitle = when (stage) {
        OnboardingStage.WELCOME -> "Welcome to AME"
        OnboardingStage.INTRODUCTION -> "Personalize"
        OnboardingStage.PERMISSIONS -> "Permissions"
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = initialTabTitle,
                        style = MaterialTheme.typography.titleLarge,
                        color = colors.textPrimary,
                        modifier = Modifier.semantics { heading() }
                    )
                },
                actions = {
                    if (stage != OnboardingStage.PERMISSIONS) {
                        TextButton(
                            onClick = { viewModel.completeOnboarding(onFinished) }
                        ) {
                            Text(
                                text = "Skip",
                                style = MaterialTheme.typography.labelLarge,
                                color = colors.textSecondary
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.background)
            )
        },
        containerColor = colors.background
    ) { padding ->
        when (stage) {
            OnboardingStage.WELCOME -> {
                WelcomeStagePanel(
                    padding = padding,
                    onContinue = { stage = OnboardingStage.INTRODUCTION },
                    onSkipAll = { viewModel.completeOnboarding(onFinished) }
                )
            }
            OnboardingStage.INTRODUCTION -> {
                if (uiState.isLoading) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(padding),
                        contentAlignment = Alignment.Center
                    ) {
                        AmePresenceIndicator(
                            state = AudioSessionState.THINKING,
                            isMicActive = false,
                            micRmsLevel = 0f,
                            size = 96.dp
                        )
                    }
                } else {
                    IntroductionPanel(
                        name = uiState.name,
                        onNameChange = viewModel::onNameChange,
                        dob = uiState.dateOfBirth,
                        onDobChange = viewModel::onDateOfBirthChange,
                        onContinue = {
                            if (uiState.name.isNotBlank() || uiState.dateOfBirth.isNotBlank()) {
                                viewModel.saveProfile { stage = OnboardingStage.PERMISSIONS }
                            } else {
                                stage = OnboardingStage.PERMISSIONS
                            }
                        },
                        onSkipStep = { stage = OnboardingStage.PERMISSIONS },
                        profileMustBeReentered = uiState.profileMustBeReentered,
                        storageError = uiState.storageError,
                        modifier = Modifier
                            .padding(padding)
                            .consumeWindowInsets(padding)
                            .imePadding()
                    )
                }
            }
            OnboardingStage.PERMISSIONS -> {
                PermissionsPanel(
                    padding = padding,
                    onFinished = { viewModel.completeOnboarding(onFinished) }
                )
            }
        }
    }
}

@Composable
private fun WelcomeStagePanel(
    padding: PaddingValues,
    onContinue: () -> Unit,
    onSkipAll: () -> Unit
) {
    val colors = AppTheme.colors
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(padding)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = AmeSpacing.screenHorizontal, vertical = AmeSpacing.sm),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        AmePresenceIndicator(
            state = AudioSessionState.STANDBY,
            isMicActive = false,
            micRmsLevel = 0f,
            size = 76.dp
        )

        Spacer(modifier = Modifier.height(AmeSpacing.sm))

        Text(
            text = "Calm, personal assistance.",
            style = MaterialTheme.typography.headlineSmall,
            color = colors.textPrimary,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(AmeSpacing.xxs))

        Text(
            text = "Transparent requests, explicit approvals, and your privacy first.",
            style = MaterialTheme.typography.bodySmall,
            color = colors.textSecondary,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(AmeSpacing.md))

        OnboardingHighlightCard(
            icon = Icons.Default.Lock,
            title = "Local vs. Remote Processing",
            body = "Wake detection (\"Hey Ameila\" / \"Hey AME\") and downloaded Whisper models run on-device. System voice and cloud AI require network access."
        )

        Spacer(modifier = Modifier.height(AmeSpacing.sm))

        OnboardingHighlightCard(
            icon = Icons.Default.MicNone,
            title = "Wake Mode Stays Off Until Enabled",
            body = "Ameila inside AME never enables passive listening or downloads speech models without your explicit consent."
        )

        Spacer(modifier = Modifier.height(AmeSpacing.sm))

        OnboardingHighlightCard(
            icon = Icons.Default.Security,
            title = "Optional Sensitive Permissions",
            body = "Skip permissions now and grant Microphone, Accessibility, or Storage later only when needed."
        )

        Spacer(modifier = Modifier.height(AmeSpacing.sm))

        OnboardingHighlightCard(
            icon = Icons.Default.StopCircle,
            title = "Emergency Audio Stop",
            body = "Whenever the mic is active, a visible indicator and single tap halt capture immediately."
        )

        Spacer(modifier = Modifier.height(AmeSpacing.lg))

        AmePrimaryButton(
            text = "Continue Setup",
            onClick = onContinue,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(modifier = Modifier.height(AmeSpacing.xs))
        AmeSecondaryButton(
            text = "Skip Setup & Enter AME",
            onClick = onSkipAll,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun OnboardingHighlightCard(
    icon: ImageVector,
    title: String,
    body: String
) {
    val colors = AppTheme.colors
    AmeCard(contentPadding = PaddingValues(horizontal = AmeSpacing.md, vertical = AmeSpacing.md)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(AmeSpacing.md),
            verticalAlignment = Alignment.Top
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = colors.accentPrimary
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.textPrimary
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = body,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun IntroductionPanel(
    name: String,
    onNameChange: (String) -> Unit,
    dob: String,
    onDobChange: (String) -> Unit,
    onContinue: () -> Unit,
    onSkipStep: () -> Unit,
    modifier: Modifier = Modifier,
    profileMustBeReentered: Boolean = false,
    storageError: Boolean = false
) {
    val colors = AppTheme.colors
    var showDatePicker by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = AmeSpacing.screenHorizontal, vertical = AmeSpacing.lg),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = "How should Ameila address you?",
            style = MaterialTheme.typography.headlineSmall,
            color = colors.textPrimary,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(AmeSpacing.sm))

        Text(
            text = "Optional details stay encrypted on this device and are only used to greet you personally.",
            style = MaterialTheme.typography.bodyMedium,
            color = colors.textSecondary,
            textAlign = TextAlign.Center
        )

        if (profileMustBeReentered) {
            Spacer(modifier = Modifier.height(AmeSpacing.md))
            AmeErrorBanner(
                message = "Saved details could not be unlocked on this device and were cleared securely. Enter them again or skip."
            )
        }

        if (storageError) {
            Spacer(modifier = Modifier.height(AmeSpacing.md))
            AmeErrorBanner(
                message = "Your details could not be saved securely. You can retry or skip this step."
            )
        }

        Spacer(modifier = Modifier.height(AmeSpacing.xl))

        AmeInputField(
            value = name,
            onValueChange = onNameChange,
            label = "Preferred name (optional)",
            placeholder = "Enter your name",
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next)
        )

        Spacer(modifier = Modifier.height(AmeSpacing.lg))

        AmeInputField(
            value = dob,
            onValueChange = onDobChange,
            label = "Birthday (optional)",
            placeholder = "MM/DD/YYYY",
            trailingIcon = {
                IconButton(onClick = { showDatePicker = true }) {
                    Icon(
                        imageVector = Icons.Default.DateRange,
                        contentDescription = "Pick your birthday",
                        tint = colors.textSecondary
                    )
                }
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { onContinue() })
        )

        if (showDatePicker) {
            val datePickerState = rememberDatePickerState(
                initialSelectedDateMillis = parseDobToUtcMillis(dob),
                yearRange = 1900..Calendar.getInstance().get(Calendar.YEAR)
            )
            DatePickerDialog(
                onDismissRequest = { showDatePicker = false },
                confirmButton = {
                    TextButton(
                        onClick = {
                            datePickerState.selectedDateMillis?.let { millis ->
                                onDobChange(formatUtcMillisAsDob(millis))
                            }
                            showDatePicker = false
                        },
                        enabled = datePickerState.selectedDateMillis != null
                    ) { Text("OK", color = colors.accentPrimary) }
                },
                dismissButton = {
                    TextButton(onClick = { showDatePicker = false }) {
                        Text("Cancel", color = colors.textSecondary)
                    }
                }
            ) {
                DatePicker(state = datePickerState)
            }
        }

        Spacer(modifier = Modifier.height(AmeSpacing.xxl))

        AmePrimaryButton(
            text = "Continue",
            onClick = onContinue,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(modifier = Modifier.height(AmeSpacing.sm))
        AmeSecondaryButton(
            text = "Skip for now",
            onClick = onSkipStep,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

private fun parseDobToUtcMillis(dob: String): Long? = runCatching {
    val format = SimpleDateFormat("MM/dd/yyyy", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
        isLenient = false
    }
    format.parse(dob.trim())?.time
}.getOrNull()

private fun formatUtcMillisAsDob(millis: Long): String {
    val format = SimpleDateFormat("MM/dd/yyyy", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }
    return format.format(Date(millis))
}

@Composable
fun PermissionPromptPanel(
    onContinue: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = AppTheme.colors
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = AmeSpacing.screenHorizontal, vertical = AmeSpacing.xl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        AmePresenceIndicator(
            state = AudioSessionState.STANDBY,
            isMicActive = false,
            micRmsLevel = 0f,
            size = 112.dp
        )

        Spacer(modifier = Modifier.height(AmeSpacing.xl))

        Text(
            text = "Optional Permissions",
            style = MaterialTheme.typography.headlineMedium,
            color = colors.textPrimary,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(AmeSpacing.sm))

        Text(
            text = "Grant only what you want Ameila to use inside AME. You can review or revoke any permission later in Settings.",
            style = MaterialTheme.typography.bodyMedium,
            color = colors.textSecondary,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(AmeSpacing.xxl))

        AmePrimaryButton(
            text = "Review Permissions",
            onClick = onContinue,
            modifier = Modifier.fillMaxWidth()
        )
    }
}
