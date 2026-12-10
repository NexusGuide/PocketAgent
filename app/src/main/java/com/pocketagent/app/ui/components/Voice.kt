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
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.unit.sp
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.asRequestBody
import kotlinx.coroutines.launch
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
    val detect = settings.voiceLanguage == "auto"
    val state = remember { VoiceInput() }
    val emit by rememberUpdatedState(onText)
    val holder = remember { RecognizerHolder() }
    val scope = rememberCoroutineScope()
    val allProviders by PocketAgentApp.instance.secure.providers.collectAsStateWithLifecycle()
    val cloudProvider = if (settings.voiceCloud) allProviders.firstOrNull { VoiceLang.cloudModel(it.type.name) != null && it.apiKey.isNotBlank() } else null

    fun finish() {
        state.listening = false; state.level = 0f
        holder.recognizer?.let { r -> holder.recognizer = null; runCatching { r.destroy() } }
        holder.cloud?.let { c -> holder.cloud = null; c.levelJob?.cancel(); runCatching { c.rec.stop() }; runCatching { c.rec.release() }; c.file.delete() }
    }

    /** v1.3.1: Google's recognizer when installed (some ROMs default to one that only does English), else the system default. */
    fun createRecognizer(): SpeechRecognizer? {
        val services = runCatching {
            context.packageManager.queryIntentServices(Intent(android.speech.RecognitionService.SERVICE_INTERFACE), 0)
                .mapNotNull { it.serviceInfo?.let { si -> si.packageName to si.name } }
        }.getOrDefault(emptyList())
        VoiceLang.pickService(services)?.let { (pkg, cls) ->
            runCatching { SpeechRecognizer.createSpeechRecognizer(context, android.content.ComponentName(pkg, cls)) }.getOrNull()?.let { return it }
        }
        return runCatching { SpeechRecognizer.createSpeechRecognizer(context) }.getOrNull()
    }

    /** v1.3.1 cloud transcription: record AAC to the cache, then Whisper (auto language detection) on stop. */
    fun beginCloud(p: com.pocketagent.app.llm.ProviderConfig) {
        finish()
        val file = java.io.File(context.cacheDir, "voice-${System.currentTimeMillis()}.m4a")
        val rec = try {
            (if (android.os.Build.VERSION.SDK_INT >= 31) android.media.MediaRecorder(context) else @Suppress("DEPRECATION") android.media.MediaRecorder()).apply {
                setAudioSource(android.media.MediaRecorder.AudioSource.MIC)
                setOutputFormat(android.media.MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(android.media.MediaRecorder.AudioEncoder.AAC)
                setAudioSamplingRate(16_000); setAudioEncodingBitRate(64_000)
                setOutputFile(file.path)
                prepare(); start()
            }
        } catch (e: Exception) { file.delete(); Toast.makeText(context, e.message ?: context.getString(R.string.voice_unavailable), Toast.LENGTH_LONG).show(); return }
        val c = CloudRec(file, rec, p)
        c.levelJob = scope.launch { while (true) { kotlinx.coroutines.delay(120); state.level = (runCatching { rec.maxAmplitude }.getOrDefault(0) / 12_000f).coerceIn(0f, 1f) } }
        holder.cloud = c
        state.listening = true
    }

    fun stopCloud(c: CloudRec) {
        holder.cloud = null; c.levelJob?.cancel()
        state.listening = false; state.level = 0f
        val ok = runCatching { c.rec.stop() }.isSuccess
        runCatching { c.rec.release() }
        if (!ok) { c.file.delete(); showVoiceError(context, 7); return }
        val prefix = holder.prefix
        Toast.makeText(context, R.string.voice_transcribing, Toast.LENGTH_SHORT).show()
        scope.launch {
            try {
                val text = VoiceCloud.transcribe(c.provider, c.file)
                if (text.isBlank()) showVoiceError(context, 7) else emit(VoiceLang.compose(prefix, text))
            } catch (e: kotlinx.coroutines.CancellationException) { throw e
            } catch (e: Exception) { Toast.makeText(context, context.getString(R.string.voice_cloud_failed, e.message ?: ""), Toast.LENGTH_LONG).show()
            } finally { c.file.delete() }
        }
    }

    fun begin(withDetection: Boolean = detect) {
        if (cloudProvider != null) { beginCloud(cloudProvider); return }
        if (!SpeechRecognizer.isRecognitionAvailable(context)) { Toast.makeText(context, R.string.voice_unavailable, Toast.LENGTH_LONG).show(); return }
        finish()
        val r = createRecognizer()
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
                // language detection not supported by this recognizer → retry once with the fixed language only
                if (withDetection && VoiceLang.errorKind(error) == VoiceLang.ErrorKind.LANGUAGE) { begin(withDetection = false); return }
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
        VoiceLang.extras(tag, android.os.Build.VERSION.SDK_INT, context.packageName, withDetection).forEach { (k, v) ->
            when (v) {
                is String -> intent.putExtra(k, v)
                is Boolean -> intent.putExtra(k, v)
                is Int -> intent.putExtra(k, v)
                is Array<*> -> intent.putExtra(k, v.map { it.toString() }.toTypedArray())
                is ArrayList<*> -> intent.putStringArrayListExtra(k, ArrayList(v.map { it.toString() }))
            }
        }
        state.listening = true
        try { r.startListening(intent) } catch (e: Exception) { finish(); Toast.makeText(context, e.message ?: context.getString(R.string.voice_unavailable), Toast.LENGTH_LONG).show() }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) begin() else Toast.makeText(context, R.string.voice_denied, Toast.LENGTH_LONG).show()
    }

    state.onToggle = { current ->
        val cloud = holder.cloud
        if (cloud != null) stopCloud(cloud)
        else if (state.listening) {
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

private class RecognizerHolder { var recognizer: SpeechRecognizer? = null; var prefix: String = ""; var cloud: CloudRec? = null }

private class CloudRec(val file: java.io.File, val rec: android.media.MediaRecorder, val provider: com.pocketagent.app.llm.ProviderConfig) { var levelJob: kotlinx.coroutines.Job? = null }

/** v1.3.1: Whisper transcription through the OpenAI-compatible /audio/transcriptions endpoint (OpenAI, Groq); no language → auto-detect. */
object VoiceCloud {
    suspend fun transcribe(p: com.pocketagent.app.llm.ProviderConfig, file: java.io.File): String {
        val model = VoiceLang.cloudModel(p.type.name) ?: error("no transcription model for ${p.type.label}")
        val base = p.baseUrl.ifBlank { p.type.defaultBaseUrl }.trimEnd('/')
        val body = okhttp3.MultipartBody.Builder().setType(okhttp3.MultipartBody.FORM)
            .addFormDataPart("model", model)
            .addFormDataPart("response_format", "json")
            .addFormDataPart("file", file.name, file.asRequestBody("audio/mp4".toMediaType()))
            .build()
        val req = okhttp3.Request.Builder().url("$base/audio/transcriptions").header("Authorization", "Bearer " + p.apiKey).post(body).build()
        return com.pocketagent.app.llm.Http.execute(req) { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw com.pocketagent.app.llm.LlmException("HTTP ${r.code}: ${text.take(200)}", r.code)
            (com.pocketagent.app.data.AppJson.parseToJsonElement(text) as? kotlinx.serialization.json.JsonObject)?.get("text")
                ?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }.orEmpty().trim()
        }
    }
}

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
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun VoiceMicButton(voice: VoiceInput, currentText: () -> String) {
    if (!voice.listening) {
        val context = LocalContext.current
        val app = PocketAgentApp.instance
        val st by app.settings.state.collectAsStateWithLifecycle()
        val tag = VoiceLang.tag(st.voiceLanguage, st.language, Locale.getDefault().language)
        // v1.3.1: long-press switches the dictation language فا ↔ EN (saved); a small badge shows the current one
        Box(Modifier.size(36.dp).clip(CircleShape).combinedClickable(onClick = { voice.toggle(currentText()) }, onLongClick = {
            val next = VoiceLang.toggled(tag)
            app.settings.update { it.copy(voiceLanguage = next) }
            Toast.makeText(context, context.getString(R.string.voice_lang_now, if (next == "fa") "فارسی" else "English"), Toast.LENGTH_SHORT).show()
        }), contentAlignment = Alignment.Center) {
            Icon(painterResource(R.drawable.ic_line_mic), stringResource(R.string.voice_input), Modifier.size(19.dp), tint = MaterialTheme.colorScheme.onSurface)
            androidx.compose.material3.Text(if (tag == VoiceLang.FA) "فا" else "EN", fontSize = 7.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.align(Alignment.BottomEnd))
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
