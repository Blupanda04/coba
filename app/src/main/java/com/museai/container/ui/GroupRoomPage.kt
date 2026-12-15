package com.museai.container.ui

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.Reply
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AlternateEmail
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import com.museai.container.GroupRoom
import com.museai.container.PendingGroupAttachment
import com.museai.container.RoomMember
import com.museai.container.SpaceConfig
import com.museai.container.SpaceMessage
import com.museai.container.formatAttachmentSize
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun GroupRoomPage(
    room: GroupRoom,
    warmAccountIds: Set<String>,
    onOpenAccount: (MuseAccount) -> Unit,
    onWakeAccount: (MuseAccount) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    var localError by remember { mutableStateOf<String?>(null) }
    var draftFieldValue by remember { mutableStateOf(TextFieldValue(room.draft)) }
    val listState = rememberLazyListState()
    val composerFocusRequester = remember { FocusRequester() }

    var isListeningVoice by remember { mutableStateOf(false) }
    var voicePartialText by remember { mutableStateOf("") }
    var activeRecognizer by remember { mutableStateOf<SpeechRecognizer?>(null) }

    val attachFilesLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            val warning = room.addAttachments(context, uris)
            if (warning != null) {
                localError = warning
            } else {
                localError = null
            }
        }
    }

    val voiceActivityFallbackLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        isListeningVoice = false
        voicePartialText = ""
        if (result.resultCode == Activity.RESULT_OK) {
            val spoken = result.data
                ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()
                ?.trim()
            if (!spoken.isNullOrEmpty()) {
                room.appendDictatedText(spoken)
                localError = null
            }
        }
    }

    fun stopVoiceRecording(commitPartial: Boolean) {
        val partial = voicePartialText.trim()
        runCatching { activeRecognizer?.stopListening() }
        runCatching { activeRecognizer?.destroy() }
        activeRecognizer = null
        isListeningVoice = false
        voicePartialText = ""
        if (commitPartial && partial.isNotEmpty()) {
            room.appendDictatedText(partial)
        }
    }

    fun startVoiceRecording() {
        localError = null
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "id-ID")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Bicara untuk mengirim pesan ke Grup Muse...")
        }
        if (SpeechRecognizer.isRecognitionAvailable(context)) {
            runCatching { activeRecognizer?.destroy() }
            val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    isListeningVoice = true
                    voicePartialText = ""
                }

                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}

                override fun onError(error: Int) {
                    val partial = voicePartialText.trim()
                    isListeningVoice = false
                    voicePartialText = ""
                    runCatching { recognizer.destroy() }
                    if (activeRecognizer === recognizer) activeRecognizer = null
                    if (partial.isNotEmpty()) {
                        room.appendDictatedText(partial)
                    } else if (error != SpeechRecognizer.ERROR_CLIENT && error != SpeechRecognizer.ERROR_NO_MATCH) {
                        localError = "Gagal merekam suara. Coba ulangi."
                    }
                }

                override fun onResults(results: Bundle?) {
                    val spoken = results
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        ?.trim()
                        .orEmpty()
                    val fallback = voicePartialText.trim()
                    isListeningVoice = false
                    voicePartialText = ""
                    runCatching { recognizer.destroy() }
                    if (activeRecognizer === recognizer) activeRecognizer = null
                    val finalText = spoken.ifEmpty { fallback }
                    if (finalText.isNotEmpty()) {
                        room.appendDictatedText(finalText)
                        localError = null
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val partial = partialResults
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        ?.trim()
                    if (!partial.isNullOrEmpty()) {
                        voicePartialText = partial
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            activeRecognizer = recognizer
            isListeningVoice = true
            runCatching {
                recognizer.startListening(intent)
            }.onFailure {
                isListeningVoice = false
                runCatching { recognizer.destroy() }
                activeRecognizer = null
                runCatching { voiceActivityFallbackLauncher.launch(intent) }
                    .onFailure { localError = "Layanan pengenalan suara tidak tersedia di perangkat ini." }
            }
        } else {
            runCatching {
                isListeningVoice = true
                voiceActivityFallbackLauncher.launch(intent)
            }.onFailure {
                isListeningVoice = false
                localError = "Layanan pengenalan suara tidak tersedia di perangkat ini."
            }
        }
    }

    val audioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            startVoiceRecording()
        } else {
            localError = "Izin mikrofon diperlukan untuk merekam suara."
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { activeRecognizer?.destroy() }
            activeRecognizer = null
        }
    }

    LaunchedEffect(room.draft) {
        if (draftFieldValue.text != room.draft) {
            draftFieldValue = TextFieldValue(
                text = room.draft,
                selection = TextRange(room.draft.length)
            )
        }
    }

    val mentionQuery = room.activeMentionQuery()
    val mentionSuggestions = remember(room.members, mentionQuery) {
        if (mentionQuery == null) {
            emptyList()
        } else {
            val q = mentionQuery.trim().lowercase()
            room.members.filter { member ->
                q.isEmpty() ||
                    member.account.label.lowercase().contains(q) ||
                    member.mention.contains(q)
            }
        }
    }
    val selectedMembers = room.resolvedSelectedMembers()

    DisposableEffect(room.config.normalizedBaseUrl, room.config.normalizedRoom, room.config.token) {
        if (room.config.isConfigured) {
            room.startPolling()
        }
        onDispose {
            room.stopPolling()
        }
    }

    LaunchedEffect(room.messages.size) {
        if (room.messages.isNotEmpty()) {
            listState.animateScrollToItem(room.messages.lastIndex)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .padding(bottom = 78.dp)
    ) {
        // Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = "Muse Space",
                    style = MaterialTheme.typography.headlineSmall.copy(fontSize = 23.sp),
                    color = MuseColors.TextPrimary
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        imageVector = if (room.config.isConfigured && room.isConnected) Icons.Rounded.CloudDone else Icons.Rounded.CloudOff,
                        contentDescription = null,
                        tint = if (room.config.isConfigured && room.isConnected) MuseColors.StatusLive else MuseColors.TextMuted,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = when {
                            !room.config.isConfigured -> "Cloudflare Space belum diatur"
                            room.isConnected -> "Room #${room.config.normalizedRoom} • Live"
                            else -> "Room #${room.config.normalizedRoom} • Menghubungkan..."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (room.isConnected) MuseColors.StatusLiveText else MuseColors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (room.config.isConfigured) {
                    Surface(
                        onClick = { room.refreshNow() },
                        shape = CircleShape,
                        color = MuseColors.SurfaceWhite,
                        border = BorderStroke(1.dp, MuseColors.BorderSubtle)
                    ) {
                        Box(modifier = Modifier.size(38.dp), contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "Muat ulang Space",
                                tint = MuseColors.TextPrimary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }

                if (room.messages.isNotEmpty()) {
                    Surface(
                        onClick = { room.clearHistory() },
                        shape = CircleShape,
                        color = MuseColors.SurfaceWhite,
                        border = BorderStroke(1.dp, MuseColors.BorderSubtle)
                    ) {
                        Box(modifier = Modifier.size(38.dp), contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteSweep,
                                contentDescription = "Bersihkan pesan room",
                                tint = MuseColors.StatusDanger,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }

        // Main content: Setup card OR Live Space messages
        if (!room.config.isConfigured) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 8.dp)
            ) {
                EditorialCard(
                    shape = RoundedCornerShape(24.dp),
                    containerColor = MuseColors.SurfaceWhite,
                    borderColor = MuseColors.BorderSubtle,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = "Hubungkan Cloudflare Space",
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold
                            ),
                            color = MuseColors.TextPrimary
                        )
                        Text(
                            text = "Semua akun Muse bisa saling baca dan balas di 1 ruang grup bersama melalui Cloudflare Worker gratis (tanpa membebani RAM HP).",
                            style = MaterialTheme.typography.bodySmall,
                            color = MuseColors.TextSecondary
                        )
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MuseColors.SurfaceSoft,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = "Langkah cepat:",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MuseColors.TextPrimary
                                )
                                Text(
                                    text = "1. Deploy folder cloudflare-space/ ke Cloudflare Workers (gratis).\n2. Masukkan URL Worker di pengaturan di bawah.\n3. Tekan tombol Undang untuk menyalin instruksi ke tiap akun Muse.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MuseColors.TextSecondary
                                )
                            }
                        }

                        Button(
                            onClick = { room.refreshNow() },
                            shape = CircleShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MuseColors.Accent,
                                contentColor = Color.White
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                        ) {
                            Text("Hubungkan Ulang Space", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (room.isLoadingMessages && room.messages.isEmpty()) {
                    item(key = "loading_space") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 32.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(28.dp),
                                strokeWidth = 2.5.dp,
                                color = MuseColors.Accent
                            )
                        }
                    }
                } else if (room.messages.isEmpty()) {
                    item(key = "empty_space") {
                        EditorialCard(
                            shape = RoundedCornerShape(22.dp),
                            containerColor = MuseColors.SurfaceWhite,
                            borderColor = MuseColors.BorderSubtle,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(18.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    text = "Ruang privat #${room.config.normalizedRoom} siap",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                    color = MuseColors.TextPrimary
                                )
                                Text(
                                    text = "Ketik @ di bawah untuk memilih satu atau beberapa akun Muse, lalu kirim pesan. Balasan masuk otomatis ke ruang ini.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MuseColors.TextSecondary
                                )
                                if (room.members.isNotEmpty()) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        room.members.forEach { member ->
                                            Surface(
                                                onClick = {
                                                    if (member.hasSavedCookie) {
                                                        room.insertMention(member)
                                                    } else {
                                                        onOpenAccount(member.account)
                                                    }
                                                },
                                                shape = CircleShape,
                                                color = if (member.hasSavedCookie) MuseColors.AccentSoft else MuseColors.SurfaceSoft,
                                                border = BorderStroke(
                                                    1.dp,
                                                    if (member.hasSavedCookie) MuseColors.AccentBorder else MuseColors.BorderSubtle
                                                )
                                            ) {
                                                Row(
                                                    modifier = Modifier.padding(start = 5.dp, end = 10.dp, top = 5.dp, bottom = 5.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                ) {
                                                    AccountAvatar(
                                                        account = member.account,
                                                        size = 22.dp,
                                                        showLiveDot = member.hasSavedCookie
                                                    )
                                                    Text(
                                                        text = if (member.hasSavedCookie) "@${member.mention}" else "${member.account.label} (Login)",
                                                        style = MaterialTheme.typography.labelMedium,
                                                        color = if (member.hasSavedCookie) MuseColors.AccentText else MuseColors.TextSecondary,
                                                        maxLines = 1
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else {
                    items(room.messages, key = { it.id }) { msg ->
                        SwipeableReplyMessageItem(
                            message = msg,
                            members = room.members,
                            onSwipeReply = { swipedMsg ->
                                val matchedMember = room.startReplyTo(swipedMsg)
                                if (matchedMember != null) {
                                    onWakeAccount(matchedMember.account)
                                }
                                runCatching { composerFocusRequester.requestFocus() }
                                localError = null
                            },
                            onSwipeTagOnly = { swipedMsg ->
                                val matchedMember = room.tagMemberOnlyFromMessage(swipedMsg)
                                if (matchedMember != null) {
                                    onWakeAccount(matchedMember.account)
                                }
                                runCatching { composerFocusRequester.requestFocus() }
                                localError = null
                            },
                            onDeleteMessage = { targetMsg ->
                                room.deleteMessage(targetMsg)
                            },
                            onResendMessage = { targetMsg ->
                                room.resendMessageToAgents(targetMsg)
                            }
                        )
                    }
                }
            }
        }

        // @ Mention Autocomplete Popup (triggers automatically when typing "@")
        if (mentionSuggestions.isNotEmpty()) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MuseColors.SurfaceWhite,
                border = BorderStroke(1.dp, MuseColors.AccentBorder),
                shadowElevation = 6.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .heightIn(max = 210.dp)
            ) {
                LazyColumn(contentPadding = PaddingValues(vertical = 6.dp)) {
                    items(mentionSuggestions, key = { "suggest_${it.account.id}" }) { member ->
                        val isWarm = member.account.id in warmAccountIds
                        val isSelected = member.account.id in room.selectedIds
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    room.insertMention(member)
                                    onWakeAccount(member.account)
                                    localError = null
                                }
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            AccountAvatar(account = member.account, size = 34.dp, showLiveDot = isWarm)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = member.account.label,
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                    color = MuseColors.TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "@${member.mention}",
                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                                    color = MuseColors.TextSecondary
                                )
                            }
                            if (isSelected) {
                                Surface(shape = CircleShape, color = MuseColors.AccentSoft) {
                                    Text(
                                        text = "Dipilih",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MuseColors.AccentText,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Bottom composer bar
        Surface(
            color = MuseColors.SurfaceWhite,
            border = BorderStroke(1.dp, MuseColors.BorderSubtle),
            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Swipe-to-reply active banner
                val replyTarget = room.replyingTo
                if (replyTarget != null) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MuseColors.SurfaceSoft,
                        border = BorderStroke(1.dp, MuseColors.AccentBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 10.dp, end = 6.dp, top = 7.dp, bottom = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(3.dp)
                                    .height(30.dp)
                                    .clip(CircleShape)
                                    .background(MuseColors.Accent)
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(1.dp)
                            ) {
                                Text(
                                    text = "Membalas ${replyTarget.sender}",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                    color = MuseColors.AccentText,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = replyTarget.text.replace('\n', ' ').trim(),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MuseColors.TextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Surface(
                                onClick = { room.clearReplyTarget() },
                                shape = CircleShape,
                                color = Color.Transparent
                            ) {
                                Box(
                                    modifier = Modifier.size(28.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "Batalkan balasan",
                                        tint = MuseColors.TextMuted,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                // Selected Muse account chips (clearly show selected account names)
                if (selectedMembers.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Ke:",
                            style = MaterialTheme.typography.labelMedium,
                            color = MuseColors.TextMuted
                        )
                        selectedMembers.forEach { member ->
                            SelectedRecipientChip(
                                member = member,
                                onRemove = { room.removeSelectedMember(member) }
                            )
                        }
                    }
                }

                val activeStatus = room.dispatchStatus
                if (!activeStatus.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MuseColors.AccentSoft,
                        border = BorderStroke(1.dp, MuseColors.AccentBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = MuseColors.Accent
                            )
                            Text(
                                text = activeStatus,
                                style = MaterialTheme.typography.labelMedium,
                                color = MuseColors.AccentText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = "Batal",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = MuseColors.StatusDanger,
                                modifier = Modifier
                                    .clickable { room.cancelDispatch() }
                                    .padding(horizontal = 4.dp, vertical = 2.dp)
                            )
                        }
                    }
                }

                // Live voice dictation indicator banner
                if (isListeningVoice) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MuseColors.StatusDanger.copy(alpha = 0.10f),
                        border = BorderStroke(1.dp, MuseColors.StatusDanger.copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(9.dp)
                                    .clip(CircleShape)
                                    .background(MuseColors.StatusDanger)
                            )
                            Text(
                                text = voicePartialText.ifBlank { "Mendengarkan suara... Ketuk Stop untuk selesai" },
                                style = MaterialTheme.typography.labelMedium,
                                color = MuseColors.TextPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = "Batal",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = MuseColors.StatusDanger,
                                modifier = Modifier
                                    .clickable { stopVoiceRecording(commitPartial = false) }
                                    .padding(horizontal = 4.dp, vertical = 2.dp)
                            )
                        }
                    }
                }

                // Pending local file attachment chips
                if (room.pendingAttachments.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        room.pendingAttachments.forEach { file ->
                            PendingAttachmentChip(
                                attachment = file,
                                onRemove = { room.removeAttachment(file.id) }
                            )
                        }
                    }
                }

                val shownError = localError ?: room.errorMessage
                if (!shownError.isNullOrBlank()) {
                    Text(
                        text = shownError,
                        style = MaterialTheme.typography.bodySmall,
                        color = MuseColors.StatusDanger
                    )
                }

                val canSendNow = (room.hasMessageBodyText() || room.pendingAttachments.isNotEmpty()) && !isListeningVoice

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Surface(
                        onClick = {
                            if (room.activeMentionQuery() == null) {
                                val sep = if (room.draft.isEmpty() || room.draft.endsWith(" ")) "" else " "
                                room.draft = "${room.draft}$sep@"
                            }
                            localError = null
                        },
                        enabled = room.members.isNotEmpty(),
                        shape = CircleShape,
                        color = MuseColors.AccentSoft,
                        modifier = Modifier.size(42.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.AlternateEmail,
                                contentDescription = "Pilih akun Muse (@)",
                                tint = MuseColors.Accent,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }

                    Surface(
                        onClick = {
                            runCatching { attachFilesLauncher.launch(arrayOf("*/*")) }
                                .onFailure { localError = "Tidak bisa membuka pemilih file." }
                        },
                        enabled = !room.isSending,
                        shape = CircleShape,
                        color = if (room.pendingAttachments.isNotEmpty()) MuseColors.Accent else MuseColors.AccentSoft,
                        modifier = Modifier.size(42.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.AttachFile,
                                contentDescription = "Lampirkan file",
                                tint = if (room.pendingAttachments.isNotEmpty()) Color.White else MuseColors.Accent,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }

                    OutlinedTextField(
                        value = draftFieldValue,
                        onValueChange = { value ->
                            draftFieldValue = value
                            room.draft = value.text
                            localError = null
                        },
                        placeholder = {
                            Text(
                                text = "Ketik @akun atau pesan...",
                                style = MaterialTheme.typography.bodySmall,
                                color = MuseColors.TextMuted
                            )
                        },
                        shape = RoundedCornerShape(16.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = MuseColors.Accent,
                            unfocusedBorderColor = MuseColors.BorderStrong,
                            focusedContainerColor = MuseColors.SurfaceSoft,
                            unfocusedContainerColor = MuseColors.SurfaceSoft,
                            focusedTextColor = MuseColors.TextPrimary,
                            unfocusedTextColor = MuseColors.TextPrimary,
                            cursorColor = MuseColors.Accent
                        ),
                        maxLines = 4,
                        modifier = Modifier
                            .weight(1f)
                            .focusRequester(composerFocusRequester)
                    )

                    Surface(
                        onClick = {
                            when {
                                isListeningVoice -> {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    stopVoiceRecording(commitPartial = true)
                                }
                                canSendNow -> {
                                    if (room.config.isConfigured) {
                                        localError = room.send(context)
                                        runCatching { composerFocusRequester.requestFocus() }
                                    } else {
                                        room.refreshNow()
                                    }
                                }
                                else -> {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    val hasPerm = ContextCompat.checkSelfPermission(
                                        context,
                                        Manifest.permission.RECORD_AUDIO
                                    ) == PackageManager.PERMISSION_GRANTED
                                    if (hasPerm) {
                                        startVoiceRecording()
                                    } else {
                                        audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                    }
                                }
                            }
                        },
                        enabled = !room.isSending,
                        shape = CircleShape,
                        color = when {
                            isListeningVoice -> MuseColors.StatusDanger
                            else -> MuseColors.Accent
                        },
                        modifier = Modifier.size(44.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            if (room.isSending) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = Color.White
                                )
                            } else {
                                Icon(
                                    imageVector = when {
                                        isListeningVoice -> Icons.Rounded.Stop
                                        canSendNow -> Icons.AutoMirrored.Rounded.Send
                                        else -> Icons.Rounded.Mic
                                    },
                                    contentDescription = when {
                                        isListeningVoice -> "Hentikan rekaman suara"
                                        canSendNow -> "Kirim pesan ke Space"
                                        else -> "Rekam suara ke teks"
                                    },
                                    tint = Color.White,
                                    modifier = Modifier.size(20.dp)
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
private fun PendingAttachmentChip(
    attachment: PendingGroupAttachment,
    onRemove: () -> Unit
) {
    val isImage = attachment.mimeType.startsWith("image/", ignoreCase = true)
    val sizeText = formatAttachmentSize(attachment.sizeBytes)
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MuseColors.SurfaceSoft,
        border = BorderStroke(1.dp, MuseColors.AccentBorder)
    ) {
        Row(
            modifier = Modifier.padding(start = 8.dp, end = 6.dp, top = 5.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Icon(
                imageVector = if (isImage) Icons.Rounded.Image else Icons.Rounded.InsertDriveFile,
                contentDescription = null,
                tint = MuseColors.Accent,
                modifier = Modifier.size(15.dp)
            )
            Text(
                text = if (sizeText.isNotEmpty()) "${attachment.fileName} ($sizeText)" else attachment.fileName,
                style = MaterialTheme.typography.labelMedium,
                color = MuseColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 170.dp)
            )
            Surface(
                onClick = onRemove,
                shape = CircleShape,
                color = Color.Transparent
            ) {
                Box(modifier = Modifier.size(20.dp), contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Hapus lampiran",
                        tint = MuseColors.TextMuted,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun SwipeableReplyMessageItem(
    message: SpaceMessage,
    members: List<RoomMember>,
    onSwipeReply: (SpaceMessage) -> Unit,
    onSwipeTagOnly: (SpaceMessage) -> Unit,
    onDeleteMessage: (SpaceMessage) -> Unit,
    onResendMessage: (SpaceMessage) -> Unit
) {
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val maxDragPx = with(density) { 78.dp.toPx() }
    val triggerPx = with(density) { 48.dp.toPx() }
    val offsetX = remember(message.id) { Animatable(0f) }
    var hapticTriggered by remember(message.id) { mutableStateOf(false) }

    val leftProgress = ((-offsetX.value) / triggerPx).coerceIn(0f, 1f)
    val rightProgress = ((offsetX.value) / triggerPx).coerceIn(0f, 1f)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .pointerInput(message.id) {
                detectHorizontalDragGestures(
                    onDragEnd = {
                        val current = offsetX.value
                        hapticTriggered = false
                        when {
                            -current >= triggerPx -> onSwipeReply(message)
                            current >= triggerPx -> onSwipeTagOnly(message)
                        }
                        scope.launch {
                            offsetX.animateTo(0f, animationSpec = spring(dampingRatio = 0.78f, stiffness = 500f))
                        }
                    },
                    onDragCancel = {
                        hapticTriggered = false
                        scope.launch {
                            offsetX.animateTo(0f, animationSpec = spring(dampingRatio = 0.78f, stiffness = 500f))
                        }
                    },
                    onHorizontalDrag = { _, dragAmount ->
                        val next = (offsetX.value + dragAmount).coerceIn(-maxDragPx, maxDragPx)
                        scope.launch { offsetX.snapTo(next) }
                        val absNext = kotlin.math.abs(next)
                        if (!hapticTriggered && absNext >= triggerPx) {
                            hapticTriggered = true
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        } else if (hapticTriggered && absNext < triggerPx * 0.7f) {
                            hapticTriggered = false
                        }
                    }
                )
            }
    ) {
        // Right swipe indicator: tag name only (@)
        if (rightProgress > 0.05f) {
            Surface(
                shape = CircleShape,
                color = if (rightProgress >= 1f) MuseColors.Accent else MuseColors.AccentSoft,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 6.dp)
                    .size(34.dp)
                    .alpha(rightProgress)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.AlternateEmail,
                        contentDescription = "Tag nama akun",
                        tint = if (rightProgress >= 1f) Color.White else MuseColors.Accent,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        // Left swipe indicator: quote reply
        if (leftProgress > 0.05f) {
            Surface(
                shape = CircleShape,
                color = if (leftProgress >= 1f) MuseColors.Accent else MuseColors.AccentSoft,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 6.dp)
                    .size(34.dp)
                    .alpha(leftProgress)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.Reply,
                        contentDescription = "Balas pesan ini",
                        tint = if (leftProgress >= 1f) Color.White else MuseColors.Accent,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .offset { IntOffset(offsetX.value.roundToInt(), 0) }
        ) {
            SpaceMessageBubble(
                message = message,
                members = members,
                onReplyClick = { onSwipeReply(message) },
                onDeleteClick = { onDeleteMessage(message) },
                onResendClick = if (message.role != "agent") ({ onResendMessage(message) }) else null
            )
        }
    }
}

@Composable
private fun SpaceMessageBubble(
    message: SpaceMessage,
    members: List<RoomMember>,
    onReplyClick: () -> Unit,
    onDeleteClick: () -> Unit,
    onResendClick: (() -> Unit)? = null
) {
    var menuExpanded by remember(message.id) { mutableStateOf(false) }
    val isUser = message.role != "agent"
    val matchedAccount = remember(members, message.sender) {
        members.firstOrNull {
            it.account.label.equals(message.sender, ignoreCase = true) ||
                it.mention.equals(message.sender, ignoreCase = true)
        }?.account
    }
    val timeText = remember(message.createdAt) {
        if (message.createdAt > 0L) {
            SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(message.createdAt))
        } else {
            ""
        }
    }

    if (isUser) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = Color(0xFF1E1D1B),
            border = BorderStroke(1.dp, Color(0xFF2E2C28)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = message.sender,
                        style = MaterialTheme.typography.labelMedium,
                        color = Color(0xFFD6D2C9),
                        modifier = Modifier.weight(1f)
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        if (timeText.isNotEmpty()) {
                            Text(
                                text = timeText,
                                style = MaterialTheme.typography.labelMedium.copy(fontSize = 10.sp),
                                color = Color(0xFFA6A198)
                            )
                        }
                        Box {
                            Box(
                                modifier = Modifier
                                    .size(26.dp)
                                    .clip(CircleShape)
                                    .clickable { menuExpanded = true },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.MoreVert,
                                    contentDescription = "Aksi pesan",
                                    tint = Color.White.copy(alpha = 0.88f),
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                            MessageActionDropdown(
                                expanded = menuExpanded,
                                onDismiss = { menuExpanded = false },
                                onReply = {
                                    menuExpanded = false
                                    onReplyClick()
                                },
                                onResend = onResendClick?.let { resend ->
                                    {
                                        menuExpanded = false
                                        resend()
                                    }
                                },
                                onDelete = {
                                    menuExpanded = false
                                    onDeleteClick()
                                }
                            )
                        }
                    }
                }
                SelectionContainer {
                    Text(
                        text = message.text,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White
                    )
                }
            }
        }
    } else {
        EditorialCard(
            shape = RoundedCornerShape(18.dp),
            containerColor = MuseColors.SurfaceWhite,
            borderColor = MuseColors.BorderSubtle,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (matchedAccount != null) {
                        AccountAvatar(account = matchedAccount, size = 28.dp)
                    } else {
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .background(MuseColors.AccentSoft),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = message.sender.take(1).uppercase(),
                                style = MaterialTheme.typography.labelMedium,
                                color = MuseColors.AccentText
                            )
                        }
                    }
                    Text(
                        text = message.sender,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color = MuseColors.TextPrimary,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        if (timeText.isNotEmpty()) {
                            Text(
                                text = timeText,
                                style = MaterialTheme.typography.labelMedium.copy(fontSize = 10.sp),
                                color = MuseColors.TextMuted
                            )
                        }
                        Box {
                            Box(
                                modifier = Modifier
                                    .size(26.dp)
                                    .clip(CircleShape)
                                    .clickable { menuExpanded = true },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.MoreVert,
                                    contentDescription = "Aksi pesan",
                                    tint = MuseColors.TextSecondary,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                            MessageActionDropdown(
                                expanded = menuExpanded,
                                onDismiss = { menuExpanded = false },
                                onReply = {
                                    menuExpanded = false
                                    onReplyClick()
                                },
                                onResend = onResendClick?.let { resend ->
                                    {
                                        menuExpanded = false
                                        resend()
                                    }
                                },
                                onDelete = {
                                    menuExpanded = false
                                    onDeleteClick()
                                }
                            )
                        }
                    }
                }
                SelectionContainer {
                    Text(
                        text = message.text,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MuseColors.TextPrimary
                    )
                }
            }
        }
    }
}

@Composable
private fun MessageActionDropdown(
    expanded: Boolean,
    onDismiss: () -> Unit,
    onReply: () -> Unit,
    onResend: (() -> Unit)? = null,
    onDelete: () -> Unit
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        containerColor = MuseColors.SurfaceWhite
    ) {
        DropdownMenuItem(
            text = { Text("Balas", color = MuseColors.TextPrimary) },
            leadingIcon = {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.Reply,
                    contentDescription = null,
                    tint = MuseColors.Accent,
                    modifier = Modifier.size(18.dp)
                )
            },
            onClick = onReply
        )
        if (onResend != null) {
            DropdownMenuItem(
                text = { Text("Kirim ulang ke Muse", color = MuseColors.TextPrimary) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Replay,
                        contentDescription = null,
                        tint = MuseColors.Accent,
                        modifier = Modifier.size(18.dp)
                    )
                },
                onClick = onResend
            )
        }
        DropdownMenuItem(
            text = { Text("Hapus", color = MuseColors.StatusDanger) },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = null,
                    tint = MuseColors.StatusDanger,
                    modifier = Modifier.size(18.dp)
                )
            },
            onClick = onDelete
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SpaceConfigSheet(
    currentConfig: SpaceConfig,
    isTesting: Boolean,
    statusMessage: String?,
    onDismiss: () -> Unit,
    onSaveAndTest: (SpaceConfig) -> Unit,
    onCreateNewPrivateRoom: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var url by remember(currentConfig) { mutableStateOf(currentConfig.baseUrl) }
    var roomName by remember(currentConfig) { mutableStateOf(currentConfig.roomName) }
    var token by remember(currentConfig) { mutableStateOf(currentConfig.token) }
    var displayName by remember(currentConfig) { mutableStateOf(currentConfig.displayName) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MuseColors.SurfaceWhite,
        contentColor = MuseColors.TextPrimary,
        shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "Pengaturan Cloudflare Space",
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    ),
                    color = MuseColors.TextPrimary
                )
                Text(
                    text = "Tiap perangkat otomatis mendapat ruang privat sendiri. Ubah hanya jika ingin gabung room lain atau pakai server pribadi.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MuseColors.TextSecondary
                )
            }

            OutlinedTextField(
                value = url,
                onValueChange = { url = it },
                singleLine = true,
                label = { Text("URL Cloudflare Worker") },
                placeholder = { Text("https://muse-space.nama.workers.dev", color = MuseColors.TextMuted) },
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = roomName,
                    onValueChange = { if (it.length <= 32) roomName = it },
                    singleLine = true,
                    label = { Text("Room") },
                    placeholder = { Text("main") },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = displayName,
                    onValueChange = { if (it.length <= 24) displayName = it },
                    singleLine = true,
                    label = { Text("Nama Anda") },
                    placeholder = { Text("Anda") },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.weight(1f)
                )
            }

            OutlinedTextField(
                value = token,
                onValueChange = { token = it },
                singleLine = true,
                label = { Text("Token Rahasia (opsional)") },
                placeholder = { Text("Sesuai SPACE_TOKEN di Worker", color = MuseColors.TextMuted) },
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            )

            if (!statusMessage.isNullOrBlank()) {
                Text(
                    text = statusMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MuseColors.TextSecondary
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    onClick = { if (!isTesting) onCreateNewPrivateRoom() },
                    shape = CircleShape,
                    color = MuseColors.SurfaceSoft,
                    border = BorderStroke(1.dp, MuseColors.BorderSubtle),
                    modifier = Modifier.height(48.dp)
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Room Baru",
                            style = MaterialTheme.typography.labelLarge,
                            color = MuseColors.TextPrimary
                        )
                    }
                }
                Button(
                    onClick = {
                        onSaveAndTest(
                            SpaceConfig(
                                baseUrl = url,
                                roomName = roomName,
                                token = token,
                                displayName = displayName
                            )
                        )
                    },
                    enabled = !isTesting && url.trim().startsWith("https://"),
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MuseColors.Accent,
                        contentColor = Color.White
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                ) {
                    Text(
                        text = if (isTesting) "Menguji Koneksi..." else "Simpan & Uji",
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SpaceAgentGuideSheet(
    room: GroupRoom,
    onDismiss: () -> Unit,
    onCopyPrompt: (RoomMember) -> Unit,
    onCopyAndOpen: (RoomMember) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MuseColors.SurfaceWhite,
        contentColor = MuseColors.TextPrimary,
        shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "Undang Akun Muse ke Space",
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    ),
                    color = MuseColors.TextPrimary
                )
                Text(
                    text = "Salin instruksi lalu tempel sekali ke chat akun muse.ai agar agent mulai membaca & membalas di #${room.config.normalizedRoom}.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MuseColors.TextSecondary
                )
            }

            if (room.members.isEmpty()) {
                Text(
                    text = "Belum ada akun Muse. Tambahkan akun dari tab Akun terlebih dahulu.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MuseColors.TextSecondary
                )
            } else {
                LazyColumn(
                    modifier = Modifier.heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(room.members, key = { it.account.id }) { member ->
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MuseColors.SurfaceSoft,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                AccountAvatar(account = member.account, size = 36.dp)
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = member.account.label,
                                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                        color = MuseColors.TextPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "@${member.mention}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MuseColors.TextSecondary
                                    )
                                }
                                Surface(
                                    onClick = { onCopyPrompt(member) },
                                    shape = CircleShape,
                                    color = MuseColors.SurfaceWhite,
                                    border = BorderStroke(1.dp, MuseColors.BorderSubtle)
                                ) {
                                    Box(modifier = Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = Icons.Rounded.ContentCopy,
                                            contentDescription = "Salin instruksi ${member.account.label}",
                                            tint = MuseColors.TextPrimary,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                                Surface(
                                    onClick = { onCopyAndOpen(member) },
                                    shape = CircleShape,
                                    color = MuseColors.Accent
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Text(
                                            text = "Buka",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = Color.White
                                        )
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                                            contentDescription = null,
                                            tint = Color.White,
                                            modifier = Modifier.size(14.dp)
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
}

@Composable
private fun SelectedRecipientChip(
    member: RoomMember,
    onRemove: () -> Unit
) {
    Surface(
        shape = CircleShape,
        color = MuseColors.AccentSoft,
        border = BorderStroke(1.dp, MuseColors.AccentBorder)
    ) {
        Row(
            modifier = Modifier
                .clickable(onClick = onRemove)
                .padding(start = 5.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            AccountAvatar(account = member.account, size = 20.dp)
            Text(
                text = member.account.label,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                color = MuseColors.AccentText,
                maxLines = 1
            )
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = "Hapus ${member.account.label}",
                tint = MuseColors.AccentText,
                modifier = Modifier.size(13.dp)
            )
        }
    }
}
