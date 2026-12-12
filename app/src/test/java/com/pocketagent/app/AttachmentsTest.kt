package com.pocketagent.app

import com.pocketagent.app.data.AppJson
import com.pocketagent.app.data.Attachment
import com.pocketagent.app.util.AttachmentMath
import com.pocketagent.app.util.AttachmentMath.FileKind
import com.pocketagent.app.util.AttachmentQueue
import com.pocketagent.app.util.PendingAttachment
import com.pocketagent.app.util.PrepState
import com.pocketagent.app.util.VoiceLang
import kotlinx.serialization.builtins.ListSerializer
import org.junit.Assert.*
import org.junit.Test

/** v1.2 part 3: attachments (state machine, send gating, sizes, downscale math, stored JSON) and voice-input language. */
class AttachmentsTest {
    private val img = Attachment("IMG_1.jpg", "image/jpeg", "/x/a.jpg", size = 120_000, width = 1568, height = 1176)
    private val doc = Attachment("notes.md", "text/markdown", "/x/b_notes.md", size = 2048)

    // ---------------------------------------------------------------- state machine

    @Test fun preparingThenReady() {
        var l = AttachmentQueue.add(emptyList(), PendingAttachment("a", "IMG_1.jpg", "image/jpeg"))
        assertEquals(PrepState.PREPARING, l[0].state)
        assertEquals(0f, l[0].progress, 0f)
        l = AttachmentQueue.progress(l, "a", 0.4f)
        assertEquals(0.4f, l[0].progress, 1e-6f)
        l = AttachmentQueue.progress(l, "a", 0.2f)                      // never goes backwards
        assertEquals(0.4f, l[0].progress, 1e-6f)
        l = AttachmentQueue.progress(l, "a", 1.5f)                      // capped below 1 until ready
        assertTrue(l[0].progress < 1f)
        l = AttachmentQueue.ready(l, "a", img)
        assertEquals(PrepState.READY, l[0].state)
        assertEquals(1f, l[0].progress, 0f)
        assertEquals(img, l[0].attachment)
        assertEquals(120_000L, l[0].size)
        // late progress callbacks after READY are ignored
        assertEquals(l, AttachmentQueue.progress(l, "a", 0.5f))
    }

    @Test fun failedAndRemoved() {
        var l = AttachmentQueue.add(emptyList(), PendingAttachment("a", "x.bin", "application/octet-stream"))
        l = AttachmentQueue.add(l, PendingAttachment("b", "y.txt", "text/plain"))
        l = AttachmentQueue.add(l, PendingAttachment("b", "dup", "text/plain"))     // same key not added twice
        assertEquals(2, l.size)
        l = AttachmentQueue.failed(l, "a", "boom")
        assertEquals(PrepState.FAILED, l[0].state)
        assertEquals("boom", l[0].error)
        assertEquals(l, AttachmentQueue.ready(l, "a", doc))           // a failed item can't become ready
        l = AttachmentQueue.remove(l, "b")
        assertEquals(listOf("a"), l.map { it.key })
    }

    @Test fun sendWaitsUntilAllAttachmentsAreReady() {
        assertFalse(AttachmentQueue.canSend("", emptyList()))
        assertFalse(AttachmentQueue.canSend("   ", emptyList()))
        assertTrue(AttachmentQueue.canSend("hi", emptyList()))
        var l = AttachmentQueue.add(emptyList(), PendingAttachment("a", "p.jpg", "image/jpeg"))
        l = AttachmentQueue.add(l, PendingAttachment("b", "d.md", "text/markdown"))
        assertTrue(AttachmentQueue.isPreparing(l))
        assertFalse(AttachmentQueue.canSend("hi", l))                  // text alone does not override preparing
        l = AttachmentQueue.ready(l, "a", img)
        assertFalse(AttachmentQueue.canSend("hi", l))                  // b still preparing
        l = AttachmentQueue.ready(l, "b", doc)
        assertTrue(AttachmentQueue.canSend("hi", l))
        assertTrue(AttachmentQueue.canSend("", l))                     // attachments alone can be sent
        assertEquals(listOf(img, doc), AttachmentQueue.readyAttachments(l))
    }

    @Test fun failedItemsDoNotBlockOrGetSent() {
        var l = AttachmentQueue.add(emptyList(), PendingAttachment("a", "p.jpg", "image/jpeg"))
        l = AttachmentQueue.failed(l, "a", "decode")
        assertFalse(AttachmentQueue.isPreparing(l))
        assertFalse(AttachmentQueue.canSend("", l))                    // only a failed item: nothing to send
        assertTrue(AttachmentQueue.canSend("text", l))
        assertTrue(AttachmentQueue.readyAttachments(l).isEmpty())
    }

    // ---------------------------------------------------------------- sizes & kinds

    @Test fun formatSize() {
        assertEquals("0 B", AttachmentMath.formatSize(0))
        assertEquals("1023 B", AttachmentMath.formatSize(1023))
        assertEquals("1 KB", AttachmentMath.formatSize(1024))
        assertEquals("1.5 KB", AttachmentMath.formatSize(1536))
        assertEquals("34 KB", AttachmentMath.formatSize(34 * 1024 + 100))
        assertEquals("1 MB", AttachmentMath.formatSize(1024L * 1024 - 1))            // rounds up into MB, never "1024 KB"
        assertEquals("5.6 MB", AttachmentMath.formatSize((5.6 * 1024 * 1024).toLong()))
        assertEquals("120 MB", AttachmentMath.formatSize(120L * 1024 * 1024))
        assertEquals("2 GB", AttachmentMath.formatSize(2L * 1024 * 1024 * 1024))
        assertEquals("—", AttachmentMath.formatSize(-1))
    }

    @Test fun fileKindsAndExtensionLabel() {
        assertEquals(FileKind.PDF, AttachmentMath.fileKind("report.pdf", "application/octet-stream"))
        assertEquals(FileKind.CODE, AttachmentMath.fileKind("Main.kt", "application/octet-stream"))
        assertEquals(FileKind.TEXT, AttachmentMath.fileKind("readme", "text/plain"))
        assertEquals(FileKind.ARCHIVE, AttachmentMath.fileKind("src.zip", "application/zip"))
        assertEquals(FileKind.IMAGE, AttachmentMath.fileKind("a.png", "image/png"))
        assertEquals(FileKind.AUDIO, AttachmentMath.fileKind("voice.m4a", "audio/mp4"))
        assertEquals(FileKind.OTHER, AttachmentMath.fileKind("blob", "application/octet-stream"))
        assertEquals("PDF", AttachmentMath.extLabel("report.pdf"))
        assertNull(AttachmentMath.extLabel("Makefile"))
        assertNull(AttachmentMath.extLabel("archive.verylongext"))
    }

    // ---------------------------------------------------------------- downscale math

    @Test fun downscaleKeepsAspectAndNeverUpscales() {
        assertEquals(1568 to 1176, AttachmentMath.targetSize(4032, 3024))              // 12 MP landscape
        assertEquals(1176 to 1568, AttachmentMath.targetSize(3024, 4032))              // portrait
        assertEquals(1568 to 1568, AttachmentMath.targetSize(5000, 5000))
        assertEquals(800 to 600, AttachmentMath.targetSize(800, 600))                  // small: untouched
        assertEquals(1568 to 1, AttachmentMath.targetSize(20000, 5))                   // extreme panorama: ≥ 1 px
        assertEquals(0 to 0, AttachmentMath.targetSize(0, 100))
        val (w, h) = AttachmentMath.targetSize(4000, 3000, maxDim = 1000)
        assertEquals(1000, w); assertEquals(750, h)
    }

    @Test fun decodeSampleSizes() {
        assertEquals(1, AttachmentMath.sampleSize(3000, 2000))
        assertEquals(2, AttachmentMath.sampleSize(4032, 3024))
        assertEquals(4, AttachmentMath.sampleSize(12000, 9000))                       // 108 MP → 3000×2250
        assertEquals(1, AttachmentMath.sampleSize(-1, -1))
        // thumbnails keep the short side ≥ requested
        assertEquals(8, AttachmentMath.thumbSampleSize(4032, 3024, 300))              // 3024/8 = 378 ≥ 300, /16 = 189
        assertEquals(1, AttachmentMath.thumbSampleSize(200, 200, 168))
        assertEquals(1, AttachmentMath.thumbSampleSize(0, 0, 100))
    }

    @Test fun exifRotation() {
        assertEquals(0, AttachmentMath.exifRotation(1))
        assertEquals(90, AttachmentMath.exifRotation(6))
        assertEquals(180, AttachmentMath.exifRotation(3))
        assertEquals(270, AttachmentMath.exifRotation(8))
        assertEquals(0, AttachmentMath.exifRotation(0))
    }

    // ---------------------------------------------------------------- stored metadata (messages.attachmentsJson)

    @Test fun attachmentJsonIsBackwardCompatible() {
        val ser = ListSerializer(Attachment.serializer())
        // a v1.0/v1.1 row: no size/width/height
        val old = AppJson.decodeFromString(ser, """[{"name":"a.jpg","mime":"image/jpeg","path":"/p/a.jpg"}]""")
        assertEquals(listOf(Attachment("a.jpg", "image/jpeg", "/p/a.jpg", 0, 0, 0)), old)
        // round trip of the new fields
        val json = AppJson.encodeToString(ser, listOf(img, doc))
        assertEquals(listOf(img, doc), AppJson.decodeFromString(ser, json))
        assertTrue(json.contains("\"width\":1568"))
    }

    // ---------------------------------------------------------------- voice input

    @Test fun voiceLanguageMapping() {
        assertEquals("fa-IR", VoiceLang.tag("fa", "en", "en"))
        assertEquals("en-US", VoiceLang.tag("en", "fa", "fa"))
        assertEquals("fa-IR", VoiceLang.tag("auto", "fa", "en"))
        assertEquals("en-US", VoiceLang.tag("auto", "en", "fa"))
        assertEquals("fa-IR", VoiceLang.tag("auto", "system", "fa"))
        assertEquals("fa-IR", VoiceLang.tag("auto", "system", "de"))   // v1.3.1: Persian-first
        assertEquals("fa-IR", VoiceLang.tag("bogus", "fa", "en"))                     // unknown value behaves like auto
    }

    @Test fun dictationAppendsToTypedText() {
        assertEquals("سلام دنیا", VoiceLang.compose("", " سلام دنیا "))
        assertEquals("fix the bug in Main.kt", VoiceLang.compose("fix the bug", "in Main.kt"))
        assertEquals("fix the bug in", VoiceLang.compose("fix the bug ", "in"))
        assertEquals("draft", VoiceLang.compose("draft", "  "))
    }

    @Test fun voiceErrorMapping() {
        assertEquals(VoiceLang.ErrorKind.NO_MATCH, VoiceLang.errorKind(7))
        assertEquals(VoiceLang.ErrorKind.NO_MATCH, VoiceLang.errorKind(6))
        assertEquals(VoiceLang.ErrorKind.PERMISSION, VoiceLang.errorKind(9))
        assertEquals(VoiceLang.ErrorKind.NETWORK, VoiceLang.errorKind(2))
        assertEquals(VoiceLang.ErrorKind.LANGUAGE, VoiceLang.errorKind(12))
        assertEquals(VoiceLang.ErrorKind.CANCELLED, VoiceLang.errorKind(5))
        assertEquals(VoiceLang.ErrorKind.OTHER, VoiceLang.errorKind(8))
    }
}
