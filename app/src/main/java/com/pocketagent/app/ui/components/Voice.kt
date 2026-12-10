package com.pocketagent.app.ui.components

import android.Manifest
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
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pocketagent.app.PocketAgentApp
import com.pocketagent.app.R
import com.pocketagent.app.util.VoiceLang
import java.util.Locale

/** Dictation state for one composer. [toggle] starts listening (asking for RECORD_AUDIO first) or stops it. */
class VoiceInput internal constructor() {
    var listening by mutableStateOf(false)
        internal set
    /** Normalised input level 0..1 (drives the pulse). */
    var level by mutableFloatStateOf(0f)
        internal set
    internal var onToggle: (String) -> Unit = {}
    internal var onCancel: () -> Unit = {}
    /** [currentText] is what is in the composer now; recognised words are appended after it. */
    fun toggle(currentText: String) = onToggle(currentText)
    /** Stops at once and drops any pending result (used when the message is sent mid-dictation). */
    fun cancel() = onCancel()
}

/**
 * Android SpeechRecognizer dictation in the language chosen in settings (fa-IR / en-US).
 * Partial results stream into the composer through [onText] (prefix + words so far).
 */
@Composable
fun rememberVoiceInput(onText: (String) -> Unit): VoiceInput {
    val context = LocalContext.current
    val settings by PocketAgentApp.instance.settings.state.collectAsStateWithLifecycle()
    val tag = VoiceLang.tag(settings.voiceLanguage, settings.language, Locale.getDefault().language)
    val state = remember { VoiceInput() }
    val emit by rememberUpdatedState(onText)
    val holder = remember { RecognizerHolder() }

    fun finish() {
        state.listening = false; state.level = 0f
        holder.recognizer?.let { r -> holder.recognizer = null; runCatching { r.destroy() } }
    }

    fun begin() {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) { Toast.makeText(context, R.string.voice_unavailable, Toast.LENGTH_LONG).show(); return }
        finish()
        val r = runCatching { SpeechRecognizer.createSpeechRecognizer(context) }.getOrNull()
            ?: run { Toast.makeText(context, R.string.voice_unavailable, Toast.LENGTH_LONG).show(); return }
        holder.recognizer = r
        val prefix = holder.prefix
        fun best(b: Bundle?) = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { if (holder.recognizer === r) state.listening = true }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) { state.level = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f) }
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { state.level = 0f }
            override fun onError(error: Int) {
                if (holder.recognizer !== r) return
                finish()
                showVoiceError(context, error)
            }
            override fun onResults(results: Bundle?) {
                if (holder.recognizer !== r) return
                best(results)?.let { emit(VoiceLang.compose(prefix, it)) }
                finish()
            }
            override fun onPartialResults(partialResults: Bundle?) {
                if (holder.recognizer !== r) return
                best(partialResults)?.takeIf { it.isNotBlank() }?.let { emit(VoiceLang.compose(prefix, it)) }
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, tag)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, tag)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
        state.listening = true
        try { r.startListening(intent) } catch (e: Exception) { finish(); Toast.makeText(context, e.message ?: context.getString(R.string.voice_unavailable), Toast.LENGTH_LONG).show() }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) begin() else Toast.makeText(context, R.string.voice_denied, Toast.LENGTH_LONG).show()
    }

    state.onToggle = { current ->
        if (state.listening) {
            // stop: the recognizer delivers the final result (onResults) or an error, both of which finish()
            val r = holder.recognizer
            if (r == null) finish()
            else {
                runCatching { r.stopListening() }
                // some recognizers never call back after stopListening(): don't leave the UI stuck in "recording"
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ if (holder.recognizer === r) finish() }, 4000)
            }
        } else {
            holder.prefix = current
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) begin()
            else permission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    state.onCancel = { finish() }
    DisposableEffect(Unit) { onDispose { finish() } }
    return state
}

private class RecognizerHolder { var recognizer: SpeechRecognizer? = null; var prefix: String = "" }

private fun showVoiceError(context: Context, code: Int) {
    val msg = when (VoiceLang.errorKind(code)) {
        VoiceLang.ErrorKind.NO_MATCH -> context.getString(R.string.voice_no_match)
        VoiceLang.ErrorKind.PERMISSION -> context.getString(R.string.voice_denied)
        VoiceLang.ErrorKind.NETWORK -> context.getString(R.string.voice_network)
        VoiceLang.ErrorKind.LANGUAGE -> context.getString(R.string.voice_lang_unsupported)
        VoiceLang.ErrorKind.CANCELLED -> return
        VoiceLang.ErrorKind.OTHER -> context.getString(R.string.voice_error, code)
    }
    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
}

/** Composer mic: outline mic when idle; while recording a pulsing red disc with a stop square (tap to stop). */
@Composable
fun VoiceMicButton(voice: VoiceInput, currentText: () -> String) {
    if (!voice.listening) {
        Box(Modifier.size(36.dp).clip(CircleShape).clickable { voice.toggle(currentText()) }, contentAlignment = Alignment.Center) {
            Icon(painterResource(R.drawable.ic_line_mic), stringResource(R.string.voice_input), Modifier.size(19.dp), tint = MaterialTheme.colorScheme.onSurface)
        }
        return
    }
    val t = rememberInfiniteTransition(label = "mic")
    val pulse by t.animateFloat(1f, 1.35f, infiniteRepeatable(tween(750, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "pulse")
    val level by animateFloatAsState(voice.level, tween(120), label = "level")
    val red = Color(0xFFE5484D)
    Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.size(36.dp).scale(pulse + level * 0.25f).clip(CircleShape).background(red.copy(alpha = 0.22f)))
        Box(Modifier.size(30.dp).clip(CircleShape).background(red).clickable { voice.toggle(currentText()) }, contentAlignment = Alignment.Center) {
            Icon(painterResource(R.drawable.ic_line_stop), stringResource(R.string.voice_stop), Modifier.size(14.dp), tint = Color.White)
        }
    }
}
