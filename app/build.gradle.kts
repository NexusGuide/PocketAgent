import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.devtools.ksp")
}

// Release signing: keystore/keystore.properties (see keystore/keystore.properties.example) or the environment variables
// PA_KEYSTORE_FILE, PA_KEYSTORE_PASSWORD, PA_KEY_ALIAS, PA_KEY_PASSWORD. Without either, release builds are unsigned (CI).
val ksProps = Properties().apply {
    val f = rootProject.file("keystore/keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
    System.getenv("PA_KEYSTORE_FILE")?.takeIf { it.isNotBlank() }?.let { setProperty("storeFile", it)
        setProperty("storePassword", System.getenv("PA_KEYSTORE_PASSWORD") ?: ""); setProperty("keyAlias", System.getenv("PA_KEY_ALIAS") ?: "")
        setProperty("keyPassword", System.getenv("PA_KEY_PASSWORD") ?: "") }
}
// storeFile is relative to app/ (as before) or to the repository root
fun ksFile(path: String): File = file(path).takeIf { it.exists() } ?: rootProject.file(path)
val testProxy: String? = providers.gradleProperty("pa.testProxy").orNull ?: System.getenv("PA_TEST_PROXY")

android {
    namespace = "com.pocketagent.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.pocketagent.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 10
        versionName = "1.3.5"
        // v1.3.4 (BUILD-08): the ABIs the bundled proot is built for (src/main/jniLibs)
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables { useSupportLibrary = true }
        resourceConfigurations += listOf("fa", "en")
    }

    signingConfigs {
        create("release") {
            if (ksProps.isNotEmpty()) {
                storeFile = ksFile(ksProps.getProperty("storeFile"))
                storePassword = ksProps.getProperty("storePassword")
                keyAlias = ksProps.getProperty("keyAlias")
                keyPassword = ksProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            if (ksProps.isNotEmpty()) signingConfig = signingConfigs.getByName("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true }
    composeOptions { kotlinCompilerExtensionVersion = "1.5.14" }
    packaging {
        // proot is executed from nativeLibraryDir, so native libs must be extracted to disk.
        jniLibs { useLegacyPackaging = true; keepDebugSymbols += listOf("**/*.so") }
        resources {
            excludes += listOf(
                "META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*",
                "META-INF/*.kotlin_module", "META-INF/AL2.0", "META-INF/LGPL2.1",
                "plugin.properties", "about.html", "META-INF/eclipse.inf", "META-INF/*.SF", "META-INF/*.RSA", "META-INF/*.DSA"
            )
        }
    }
    // v1.3.4 (BUILD-05): lint errors fail the build (R8 / minify stays off, see BUILD_NOTES)
    lint { abortOnError = true; checkReleaseBuilds = true; warningsAsErrors = false }
    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.all {
            // v1.3.4 (BUILD-01): a proxy only when this machine needs one (pa.testProxy=host:port in ~/.gradle/gradle.properties)
            testProxy?.takeIf { p -> ':' in p }?.let { p ->
                val (h, port) = p.substringBeforeLast(':') to p.substringAfterLast(':')
                it.systemProperty("https.proxyHost", h); it.systemProperty("https.proxyPort", port)
                it.systemProperty("http.proxyHost", h); it.systemProperty("http.proxyPort", port)
                it.systemProperty("http.nonProxyHosts", "localhost|127.0.0.1")
            }
            it.testLogging { events("passed", "failed", "skipped"); showStandardStreams = true; exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
        }
    }
}

ksp { arg("room.schemaLocation", "$projectDir/schemas") }

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.06.00")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-compose:1.9.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.3")
    implementation("androidx.navigation:navigation-compose:2.7.7")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("com.google.android.material:material:1.12.0")

    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")

    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    implementation("androidx.biometric:biometric:1.1.0")

    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.6.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")

    implementation("org.eclipse.jgit:org.eclipse.jgit:5.13.3.202401111512-r")
    implementation("org.slf4j:slf4j-nop:1.7.36")
    implementation("io.github.java-diff-utils:java-diff-utils:4.12")
    // Code editor (v1.2): sora-editor + TextMate grammars (assets/textmate). 0.23.5 = last release built with Kotlin 1.9.
    implementation("io.github.Rosemoe.sora-editor:editor:0.23.5")
    implementation("io.github.Rosemoe.sora-editor:language-textmate:0.23.5")

    testImplementation("junit:junit:4.13.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("org.xerial:sqlite-jdbc:3.45.3.0")   // MigrationTest: checks Room migration SQL against exported schemas

    // v1.3.4 (UI-01 / TEST-01): instrumented tests (app/src/androidTest; run on a device or emulator with connectedAndroidTest)
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:rules:1.6.1")
    androidTestImplementation(composeBom)
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")

    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.0.4")
}
