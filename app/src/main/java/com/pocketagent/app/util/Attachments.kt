package com.pocketagent.app.util

import com.pocketagent.app.data.Attachment
import java.util.Locale
import kotlin.math.roundToInt

/** Pure helpers for composer attachments (unit-tested; no Android dependencies). */
object AttachmentMath {
    /** Longest edge of an image sent to the model (Anthropic's recommended max; also fine for OpenAI/Gemini). */
    const val MODEL_MAX_DIM = 1568
    /** Longest edge decoded into memory before the exact downscale (keeps 48–200 MP camera photos from OOM-ing). */
    const val DECODE_MAX_DIM = 3000

    /** "0 B", "980 B", "1.2 KB", "34 KB", "5.6 MB", "1.1 GB" (Latin digits, 1024-based; one decimal below 10). */
    fun formatSize(bytes: Long): String {
        if (bytes < 0) return "—"
        if (bytes < 1024) return "$bytes B"
        val units = listOf("KB", "MB", "GB", "TB")
        var v = bytes / 1024.0
        var i = 0
        while (v >= 1024 && i < units.lastIndex) { v /= 1024; i++ }
        // avoid "1024 KB" after rounding
        if (v >= 1023.95 && i < units.lastIndex) { v /= 1024; i++ }
        return if (v < 10) String.format(Locale.US, "%.1f %s", v, units[i]).replace(".0 ", " ") else "${v.roundToInt()} ${units[i]}"
    }

    /** Power-of-two BitmapFactory inSampleSize so the decoded longest edge is ≤ [maxDim] (or as close as powers of two allow, never below it/2). */
    fun sampleSize(width: Int, height: Int, maxDim: Int = DECODE_MAX_DIM): Int {
        if (width <= 0 || height <= 0) return 1
        var s = 1
        while (maxOf(width, height) / s > maxDim) s *= 2
        return s
    }

    /** Largest power-of-two inSampleSize that keeps the image's shorter side ≥ [reqShort] (for center-cropped thumbnails). */
    fun thumbSampleSize(width: Int, height: Int, reqShort: Int): Int {
        if (width <= 0 || height <= 0 || reqShort <= 0) return 1
        val short = minOf(width, height)
        var s = 1
        while (short / (s * 2) >= reqShort) s *= 2
        return s
    }

    /** Size an image of [width]×[height] is scaled to so its longest edge is ≤ [maxDim], keeping the aspect ratio (never upscales, min 1 px). */
    fun targetSize(width: Int, height: Int, maxDim: Int = MODEL_MAX_DIM): Pair<Int, Int> {
        if (width <= 0 || height <= 0) return 0 to 0
        val longest = maxOf(width, height)
        if (longest <= maxDim) return width to height
        val scale = maxDim.toDouble() / longest
        return if (width >= height) maxDim to maxOf(1, (height * scale).roundToInt())
        else maxOf(1, (width * scale).roundToInt()) to maxDim
    }

    /** EXIF orientation → clockwise rotation in degrees (mirrored variants map to their rotation; flips are ignored). */
    fun exifRotation(orientation: Int): Int = when (orientation) {
        3, 4 -> 180      // ROTATE_180, FLIP_VERTICAL
        5, 6 -> 90       // TRANSPOSE, ROTATE_90
        7, 8 -> 270      // TRANSVERSE, ROTATE_270
        else -> 0
    }

    fun isImage(mime: String) = mime.startsWith("image/")

    enum class FileKind { IMAGE, PDF, CODE, TEXT, ARCHIVE, AUDIO, VIDEO, OTHER }

    private val codeExt = setOf("kt", "kts", "java", "py", "js", "ts", "tsx", "jsx", "c", "h", "cpp", "hpp", "cc", "cs", "go", "rs", "rb", "php", "swift",
        "dart", "sh", "bash", "sql", "html", "htm", "css", "scss", "xml", "json", "yaml", "yml", "toml", "gradle", "lua", "r", "m", "vue", "svelte")
    private val textExt = setOf("txt", "md", "markdown", "csv", "tsv", "log", "ini", "cfg", "conf", "rtf", "doc", "docx", "odt", "properties", "env")
    private val archiveExt = setOf("zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz", "apk", "jar", "aar")

    /** Rough kind used to pick the file card's icon. */
    fun fileKind(name: String, mime: String): FileKind {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
        return when {
            mime.startsWith("image/") -> FileKind.IMAGE
            mime == "application/pdf" || ext == "pdf" -> FileKind.PDF
            ext in archiveExt || mime.contains("zip") || mime.contains("compressed") || mime.contains("archive") -> FileKind.ARCHIVE
            ext in codeExt -> FileKind.CODE
            mime.startsWith("audio/") -> FileKind.AUDIO
            mime.startsWith("video/") -> FileKind.VIDEO
            mime.startsWith("text/") || ext in textExt -> FileKind.TEXT
            else -> FileKind.OTHER
        }
    }

    /** Short uppercase extension shown on a file card ("PDF", "KT"), or null. */
    fun extLabel(name: String): String? = name.substringAfterLast('.', "").takeIf { it.isNotEmpty() && it.length <= 5 && it != name }?.uppercase(Locale.US)
}

/** Lifecycle of one composer attachment: PREPARING (copy / downscale, progress 0..1) → READY, or FAILED. */
enum class PrepState { PREPARING, READY, FAILED }

data class PendingAttachment(
    val key: String,
    val name: String,
    val mime: String,
    val size: Long = -1,
    val state: PrepState = PrepState.PREPARING,
    val progress: Float = 0f,
    val attachment: Attachment? = null,
    val error: String? = null,
) {
    val isImage get() = AttachmentMath.isImage(attachment?.mime ?: mime)
}

/** Immutable state transitions for the composer's attachment list (UI keeps a List<PendingAttachment> in Compose state). */
object AttachmentQueue {
    fun add(list: List<PendingAttachment>, item: PendingAttachment) = if (list.any { it.key == item.key }) list else list + item

    /** Progress only moves forward and only while preparing. */
    fun progress(list: List<PendingAttachment>, key: String, p: Float) = list.map {
        if (it.key == key && it.state == PrepState.PREPARING) it.copy(progress = maxOf(it.progress, p.coerceIn(0f, 0.99f))) else it
    }

    fun ready(list: List<PendingAttachment>, key: String, att: Attachment) = list.map {
        if (it.key == key && it.state == PrepState.PREPARING) it.copy(state = PrepState.READY, progress = 1f, attachment = att, mime = att.mime,
            size = if (att.size > 0) att.size else it.size) else it
    }

    fun failed(list: List<PendingAttachment>, key: String, error: String?) = list.map {
        if (it.key == key && it.state == PrepState.PREPARING) it.copy(state = PrepState.FAILED, error = error) else it
    }

    fun remove(list: List<PendingAttachment>, key: String) = list.filterNot { it.key == key }

    fun isPreparing(list: List<PendingAttachment>) = list.any { it.state == PrepState.PREPARING }

    fun readyAttachments(list: List<PendingAttachment>) = list.filter { it.state == PrepState.READY }.mapNotNull { it.attachment }

    /**
     * Send gating: nothing may still be preparing; then there must be text or at least one ready attachment.
     * Failed items do not block (the UI shows them in red and they are not sent).
     */
    fun canSend(text: String, list: List<PendingAttachment>): Boolean =
        !isPreparing(list) && (text.isNotBlank() || readyAttachments(list).isNotEmpty())
}

/** Voice-input language: setting value ("auto" | "fa" | "en") → BCP-47 tag for SpeechRecognizer. */
object VoiceLang {
    const val FA = "fa-IR"
    const val EN = "en-US"

    /** [appLanguage] is the app's language setting ("fa" | "en" | "system"); [systemLanguage] the device's ISO language (e.g. "fa"). */
    fun tag(setting: String, appLanguage: String, systemLanguage: String): String = when (setting) {
        "fa" -> FA
        "en" -> EN
        else -> when (appLanguage) {
            "fa" -> FA
            "en" -> EN
            // v1.3.1: Persian-first — only an English device language picks English
            else -> if (systemLanguage.lowercase(Locale.US) == "en") EN else FA
        }
    }

    /** The other dictation language (secondary / allowed for detection). */
    fun other(tag: String) = if (tag == FA) EN else FA

    /** Long-press on the mic: switch the saved voice language between fa and en (from "auto", the opposite of what auto gave). */
    fun toggled(currentTag: String): String = if (currentTag == FA) "en" else "fa"

    /**
     * v1.3.1: RecognizerIntent extras (keys inlined so this is JVM-testable). SpeechRecognizer does not auto-detect the
     * language: EXTRA_LANGUAGE / _PREFERENCE carry [tag]; Google's recognizer also reads EXTRA_ADDITIONAL_LANGUAGES. With
     * [detect] (setting "auto"), API 33+ enables language detection limited to fa-IR / en-US and API 34+ language switching.
     */
    fun extras(tag: String, sdk: Int, packageName: String, detect: Boolean): Map<String, Any> {
        val m = LinkedHashMap<String, Any>()
        m["android.speech.extra.LANGUAGE_MODEL"] = "free_form"
        m["android.speech.extra.LANGUAGE"] = tag
        m["android.speech.extra.LANGUAGE_PREFERENCE"] = tag
        m["android.speech.extra.ONLY_RETURN_LANGUAGE_PREFERENCE"] = false
        m["android.speech.extra.EXTRA_ADDITIONAL_LANGUAGES"] = arrayOf(other(tag))
        m["android.speech.extra.PARTIAL_RESULTS"] = true
        m["android.speech.extra.MAX_RESULTS"] = 1
        m["calling_package"] = packageName
        if (detect && sdk >= 33) {
            m["android.speech.extra.ENABLE_LANGUAGE_DETECTION"] = true
            m["android.speech.extra.LANGUAGE_DETECTION_ALLOWED_LANGUAGES"] = arrayListOf(tag, other(tag))
        }
        if (detect && sdk >= 34) {
            m["android.speech.extra.ENABLE_LANGUAGE_SWITCH"] = "balanced"
            m["android.speech.extra.LANGUAGE_SWITCH_ALLOWED_LANGUAGES"] = arrayListOf(tag, other(tag))
        }
        return m
    }

    /**
     * Which recognition service to use: Google's (understands fa-IR) when installed, otherwise the system default (null).
     * Some ROMs (e.g. HyperOS) make their own recognizer the default, and it falls back to English for Persian.
     */
    fun pickService(services: List<Pair<String, String>>): Pair<String, String>? =
        services.firstOrNull { it.first == "com.google.android.googlequicksearchbox" } ?: services.firstOrNull { it.first == "com.google.android.tts" }

    /** Whisper-compatible transcription endpoint and model for a provider type (OpenAI / Groq); null = not available. */
    fun cloudModel(providerType: String): String? = when (providerType) { "OPENAI" -> "whisper-1"; "GROQ" -> "whisper-large-v3-turbo"; else -> null }

    /** Text in the composer while dictating: what was typed before the mic was tapped, then the recognised words. */
    fun compose(prefix: String, spoken: String): String {
        val s = spoken.trim()
        if (s.isEmpty()) return prefix
        if (prefix.isEmpty()) return s
        return if (prefix.last().isWhitespace()) prefix + s else "$prefix $s"
    }

    enum class ErrorKind { NO_MATCH, PERMISSION, NETWORK, LANGUAGE, CANCELLED, OTHER }

    /** SpeechRecognizer.ERROR_* code → what to tell the user (constants inlined so this stays JVM-testable). */
    fun errorKind(code: Int): ErrorKind = when (code) {
        6, 7 -> ErrorKind.NO_MATCH            // SPEECH_TIMEOUT, NO_MATCH
        9 -> ErrorKind.PERMISSION              // INSUFFICIENT_PERMISSIONS
        1, 2, 4 -> ErrorKind.NETWORK           // NETWORK_TIMEOUT, NETWORK, SERVER
        12, 13 -> ErrorKind.LANGUAGE           // LANGUAGE_NOT_SUPPORTED, LANGUAGE_UNAVAILABLE (API 31+)
        5, 11 -> ErrorKind.CANCELLED           // CLIENT (after stop/cancel), SERVER_DISCONNECTED
        else -> ErrorKind.OTHER                // AUDIO(3), RECOGNIZER_BUSY(8), TOO_MANY_REQUESTS(10), …
    }
}
