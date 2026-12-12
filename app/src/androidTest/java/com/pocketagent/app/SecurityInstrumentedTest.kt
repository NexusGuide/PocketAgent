package com.pocketagent.app

import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.pocketagent.app.data.SecureStore
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * v1.3.4 (UI-01 / TEST-01) instrumented tests: run with `./gradlew connectedDebugAndroidTest` on a device or emulator.
 * They cover what JVM unit tests cannot: the real Android Keystore, FileProvider paths and the bundled proot.
 */
@RunWith(AndroidJUnit4::class)
class SecurityInstrumentedTest {
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun secureStoreOpensAndRoundTrips() {
        val opened = SecureStore.open(ctx)
        assertNotNull(opened.error, opened.prefs)
        val s = SecureStore(opened)
        s.setSecret("PA_TEST", "value-123456")
        assertEquals("value-123456", SecureStore(SecureStore.open(ctx)).secrets.value["PA_TEST"])
        s.setSecret("PA_TEST", null)
    }

    @Test fun fileProviderSharesOnlyAllowedFolders() {
        val auth = ctx.packageName + ".fileprovider"
        val export = File(ctx.cacheDir, "export").apply { mkdirs() }.resolve("x.zip").apply { writeText("z") }
        assertNotNull(FileProvider.getUriForFile(ctx, auth, export))
        val db = File(ctx.filesDir, "active_tasks.json").apply { writeText("{}") }
        try { FileProvider.getUriForFile(ctx, auth, db); fail("files/ root must not be shareable") } catch (_: IllegalArgumentException) {}
    }

    @Test fun bundledProotIsExtracted() {
        val lib = File(ctx.applicationInfo.nativeLibraryDir, "libproot.so")
        assertTrue("proot must be on disk (extractNativeLibs)", lib.exists())
    }
}
