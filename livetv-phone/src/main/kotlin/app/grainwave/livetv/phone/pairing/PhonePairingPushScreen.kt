// SPDX-License-Identifier: AGPL-3.0-or-later
package app.grainwave.livetv.phone.pairing

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Lan
import androidx.compose.material.icons.outlined.Tag
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.grainwave.livetv.phone.R
import app.grainwave.livetv.phone.sources.SourceDraft
import app.grainwave.livetv.phone.ui.ConfigureFullScreenDialogWindow
import app.grainwave.livetv.phone.ui.LiveTvActionButton
import app.grainwave.livetv.phone.ui.LiveTvButtonKind
import app.grainwave.livetv.phone.ui.LiveTvErrorText
import app.grainwave.livetv.phone.ui.LiveTvPhoneColors
import app.grainwave.livetv.phone.ui.LiveTvPhoneDimens
import app.grainwave.livetv.phone.ui.LiveTvPhoneText
import app.grainwave.livetv.phone.ui.LiveTvSectionCard
import app.grainwave.livetv.phone.ui.LiveTvSectionHeader
import app.grainwave.livetv.phone.ui.LiveTvTextField
import app.grainwave.livetv.phone.ui.LiveTvTopBar
import app.grainwave.livetv.security.RedactingUrlFormatter
import app.grainwave.livetv.session.SiloSessionProvider
import app.grainwave.livetv.source.SourceKind
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/**
 * Manual-entry phone screen for pushing a configured [SourceDraft] to a TV over the LAN
 * using todo 19's ephemeral pairing protocol.
 */
@Composable
fun PhonePairingPushScreen(
    draft: SourceDraft? = null,
    onDismiss: () -> Unit,
    onDone: () -> Unit = onDismiss,
    viewModel: PhonePairingPushViewModel? = null,
) {
    val resolvedViewModel = viewModel ?: rememberPhonePairingPushViewModel(draft)
    val uiState by resolvedViewModel.state.collectAsState()
    val scope = rememberCoroutineScope()

    LaunchedEffect(resolvedViewModel, draft) {
        if (draft != null) {
            resolvedViewModel.setDraft(draft)
        }
        resolvedViewModel.checkSession()
    }

    val isSending = uiState.step is PushStep.Sending
    Dialog(
        onDismissRequest = { if (!isSending) onDismiss() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            dismissOnBackPress = !isSending,
            dismissOnClickOutside = false,
        ),
    ) {
        ConfigureFullScreenDialogWindow()
        Scaffold(
            modifier = Modifier
                .fillMaxSize()
                .background(LiveTvPhoneColors.SettingsBackground),
            topBar = {
                LiveTvTopBar(
                    title = stringResource(R.string.livetv_pairing_title),
                    onBackClick = if (uiState.step !is PushStep.Sending) onDismiss else null,
                    backDescription = stringResource(R.string.livetv_pairing_back),
                    containerColor = LiveTvPhoneColors.SettingsBackground,
                    centerTitle = true,
                )
            },
            containerColor = LiveTvPhoneColors.SettingsBackground,
            contentWindowInsets = WindowInsets.safeDrawing.only(
                WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom,
            ),
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(
                        PaddingValues(
                            start = LiveTvPhoneDimens.PageGutter,
                            end = LiveTvPhoneDimens.PageGutter,
                            top = LiveTvPhoneDimens.PageTopPadding,
                            bottom = LiveTvPhoneDimens.PageBottomSpacer,
                        ),
                    ),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Column(
                    modifier = Modifier
                        .widthIn(max = LiveTvPhoneDimens.FormMaxWidth)
                        .fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(LiveTvPhoneDimens.SectionGap),
                ) {
                    when (val step = uiState.step) {
                    PushStep.SignInRequired -> StatusActionContent(
                        title = stringResource(R.string.livetv_pairing_signin_required_title),
                        body = stringResource(R.string.livetv_pairing_signin_required_body),
                        icon = Icons.Outlined.ErrorOutline,
                        iconTint = LiveTvPhoneColors.SecondaryText,
                        primaryLabel = stringResource(R.string.livetv_pairing_done),
                        onPrimary = onDismiss,
                    )

                    is PushStep.DraftRequired -> StatusActionContent(
                        title = stringResource(R.string.livetv_pairing_draft_required_title),
                        body = when (step.reason) {
                            DraftMissingReason.NO_DRAFT ->
                                stringResource(R.string.livetv_pairing_draft_required_body)
                            DraftMissingReason.LOCAL_FILE_UNSUPPORTED ->
                                stringResource(R.string.livetv_pairing_local_file_unsupported_body)
                        },
                        icon = Icons.Outlined.ErrorOutline,
                        iconTint = LiveTvPhoneColors.SecondaryText,
                        primaryLabel = stringResource(R.string.livetv_pairing_done),
                        onPrimary = onDismiss,
                    )

                    is PushStep.Ready -> ManualEntryContent(
                        uiState = uiState,
                        validationError = step.validationError,
                        onIpChange = resolvedViewModel::setTvIp,
                        onPortChange = resolvedViewModel::setPortText,
                        onCodeChange = resolvedViewModel::setCode,
                        onSend = { scope.launch { resolvedViewModel.push() } },
                    )

                    PushStep.Sending -> SendingContent()

                    PushStep.CodeMismatch -> RetryOrDismissContent(
                        title = stringResource(R.string.livetv_pairing_code_mismatch_title),
                        body = stringResource(R.string.livetv_pairing_code_mismatch_body),
                        onRetry = resolvedViewModel::retry,
                        onDismiss = onDismiss,
                    )

                    is PushStep.Succeeded -> StatusActionContent(
                        title = stringResource(R.string.livetv_pairing_success_title),
                        body = stringResource(R.string.livetv_pairing_success_body, step.label),
                        icon = Icons.Filled.CheckCircle,
                        iconTint = LiveTvPhoneColors.Success,
                        primaryLabel = stringResource(R.string.livetv_pairing_done),
                        onPrimary = onDone,
                    )

                    PushStep.Expired -> RetryOrDismissContent(
                        title = stringResource(R.string.livetv_pairing_expired_title),
                        body = stringResource(R.string.livetv_pairing_expired_body),
                        onRetry = resolvedViewModel::retry,
                        onDismiss = onDismiss,
                    )

                    PushStep.BadAuth -> RetryOrDismissContent(
                        title = stringResource(R.string.livetv_pairing_bad_auth_title),
                        body = stringResource(R.string.livetv_pairing_bad_auth_body),
                        onRetry = resolvedViewModel::retry,
                        onDismiss = onDismiss,
                    )

                    PushStep.Replay -> RetryOrDismissContent(
                        title = stringResource(R.string.livetv_pairing_replay_title),
                        body = stringResource(R.string.livetv_pairing_replay_body),
                        onRetry = resolvedViewModel::retry,
                        onDismiss = onDismiss,
                    )

                    PushStep.Locked -> RetryOrDismissContent(
                        title = stringResource(R.string.livetv_pairing_locked_title),
                        body = stringResource(R.string.livetv_pairing_locked_body),
                        onRetry = resolvedViewModel::retry,
                        onDismiss = onDismiss,
                    )

                    is PushStep.ConnectionFailed -> RetryOrDismissContent(
                        title = stringResource(R.string.livetv_pairing_title),
                        body = when (step.kind) {
                            ConnectionErrorKind.TIMEOUT ->
                                stringResource(R.string.livetv_pairing_error_timeout)
                            ConnectionErrorKind.NETWORK_ERROR ->
                                stringResource(R.string.livetv_pairing_error_network)
                            ConnectionErrorKind.PROTOCOL_ERROR ->
                                stringResource(R.string.livetv_pairing_error_protocol)
                        },
                        onRetry = resolvedViewModel::retry,
                        onDismiss = onDismiss,
                    )
                }
                }
            }
        }
    }
}

@Composable
private fun rememberPhonePairingPushViewModel(draft: SourceDraft?): PhonePairingPushViewModel {
    val sessionProvider: SiloSessionProvider = koinInject()
    return remember(sessionProvider) {
        PhonePairingPushViewModel(
            sessionProvider = sessionProvider,
            initialDraft = draft,
        )
    }
}

@Composable
private fun ManualEntryContent(
    uiState: PhonePairingPushUiState,
    validationError: PushValidationError,
    onIpChange: (String) -> Unit,
    onPortChange: (String) -> Unit,
    onCodeChange: (String) -> Unit,
    onSend: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        uiState.draft?.let { draft ->
            SourceSummaryCard(draft = draft)
        }

        Text(
            text = stringResource(R.string.livetv_pairing_instructions),
            style = LiveTvPhoneText.Body,
            color = LiveTvPhoneColors.SecondaryText,
            modifier = Modifier.padding(horizontal = 4.dp),
        )

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            LiveTvSectionHeader(title = stringResource(R.string.livetv_pairing_ip_label))
            LiveTvTextField(
                value = uiState.tvIp,
                onValueChange = onIpChange,
                placeholder = stringResource(R.string.livetv_pairing_ip_hint),
                icon = Icons.Outlined.Lan,
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Next,
                isError = validationError.invalidIp,
                showsClearButton = true,
            )
            if (validationError.invalidIp) {
                LiveTvErrorText(text = stringResource(R.string.livetv_pairing_ip_error))
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            LiveTvSectionHeader(title = stringResource(R.string.livetv_pairing_port_label))
            LiveTvTextField(
                value = uiState.portText,
                onValueChange = onPortChange,
                placeholder = stringResource(R.string.livetv_pairing_port_hint),
                icon = Icons.Outlined.Tag,
                keyboardType = KeyboardType.Number,
                imeAction = ImeAction.Next,
                isError = validationError.invalidPort,
                showsClearButton = true,
            )
            if (validationError.invalidPort) {
                LiveTvErrorText(text = stringResource(R.string.livetv_pairing_port_error))
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            LiveTvSectionHeader(title = stringResource(R.string.livetv_pairing_code_label))
            LiveTvTextField(
                value = uiState.code,
                onValueChange = onCodeChange,
                placeholder = stringResource(R.string.livetv_pairing_code_hint),
                icon = Icons.Outlined.Key,
                keyboardType = KeyboardType.Ascii,
                capitalization = KeyboardCapitalization.Characters,
                imeAction = ImeAction.Done,
                isError = validationError.invalidCode,
                showsClearButton = true,
            )
            if (validationError.invalidCode) {
                LiveTvErrorText(text = stringResource(R.string.livetv_pairing_code_error))
            }
        }

        LiveTvActionButton(
            text = stringResource(R.string.livetv_pairing_send_action),
            onClick = onSend,
            kind = LiveTvButtonKind.Primary,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}

@Composable
private fun SourceSummaryCard(draft: SourceDraft) {
    val redactedUrl = RedactingUrlFormatter.formatUrl(draft.playlistUrl.trim(), SourceKind.M3U)
    LiveTvSectionCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = LiveTvPhoneDimens.RowHorizontalPadding, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = stringResource(R.string.livetv_pairing_source_summary_title),
                style = LiveTvPhoneText.RowDescription,
                color = LiveTvPhoneColors.SecondaryText,
            )
            Text(
                text = draft.label.trim(),
                style = LiveTvPhoneText.Headline,
                color = LiveTvPhoneColors.OnSurface,
            )
            if (redactedUrl.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.livetv_pairing_source_summary_url, redactedUrl),
                    style = LiveTvPhoneText.RowDescription,
                    color = LiveTvPhoneColors.SecondaryText,
                )
            }
        }
    }
}

@Composable
private fun SendingContent() {
    LiveTvSectionCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            CircularProgressIndicator(
                color = LiveTvPhoneColors.Paper,
                strokeWidth = 3.dp,
                modifier = Modifier.size(40.dp),
            )
            Text(
                text = stringResource(R.string.livetv_pairing_sending),
                style = LiveTvPhoneText.RowLabel,
                color = LiveTvPhoneColors.OnSurface,
            )
        }
    }
}

@Composable
private fun StatusActionContent(
    title: String,
    body: String,
    icon: ImageVector,
    iconTint: Color,
    primaryLabel: String,
    onPrimary: () -> Unit,
) {
    LiveTvSectionCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(iconTint.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(imageVector = icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(24.dp))
            }
            Text(
                text = title,
                color = LiveTvPhoneColors.OnSurface,
                fontSize = 20.sp,
                lineHeight = 26.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = body,
                style = LiveTvPhoneText.Body,
                color = LiveTvPhoneColors.SecondaryText,
            )
            LiveTvActionButton(
                text = primaryLabel,
                onClick = onPrimary,
                kind = LiveTvButtonKind.Primary,
            )
        }
    }
}

@Composable
private fun RetryOrDismissContent(
    title: String,
    body: String,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    LiveTvSectionCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(LiveTvPhoneColors.Destructive.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Outlined.ErrorOutline,
                    contentDescription = null,
                    tint = LiveTvPhoneColors.Destructive,
                    modifier = Modifier.size(24.dp),
                )
            }
            Text(
                text = title,
                color = LiveTvPhoneColors.OnSurface,
                fontSize = 20.sp,
                lineHeight = 26.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = body,
                style = LiveTvPhoneText.Body,
                color = LiveTvPhoneColors.SecondaryText,
            )
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                LiveTvActionButton(
                    text = stringResource(R.string.livetv_pairing_retry),
                    onClick = onRetry,
                    kind = LiveTvButtonKind.Primary,
                )
                LiveTvActionButton(
                    text = stringResource(R.string.livetv_pairing_done),
                    onClick = onDismiss,
                    kind = LiveTvButtonKind.Glass,
                )
            }
        }
    }
}
