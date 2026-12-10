plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Push is optional: self-hosters build the app with their own Firebase project's values,
// e.g. in ~/.gradle/gradle.properties or as -P flags. Empty = no push; the app fetches while open.
fun prop(name: String) = (findProperty(name) as String?).orEmpty()

android {
    namespace = "org.netpechu.app"
    compileSdk = 37
    ndkVersion = "27.1.12297006" // needed to strip libsignal's native debug symbols (~130 MB per ABI unstripped)

    defaultConfig {
        applicationId = "org.netpechu.app"
        minSdk = 26
        targetSdk = 36
        versionCode = (findProperty("netpechu.versionCode") as String?)?.toInt() ?: 1
        versionName = (findProperty("netpechu.versionName") as String?) ?: "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
        buildConfigField("String", "FCM_PROJECT_ID", "\"${prop("netpechu.fcm.projectId")}\"")
        buildConfigField("String", "FCM_APP_ID", "\"${prop("netpechu.fcm.appId")}\"")
        buildConfigField("String", "FCM_API_KEY", "\"${prop("netpechu.fcm.apiKey")}\"")
        buildConfigField("String", "FCM_SENDER_ID", "\"${prop("netpechu.fcm.senderId")}\"")
    }

    signingConfigs {
        create("release") {
            // Set by CI from secrets; absent locally, release builds stay unsigned.
            val store = System.getenv("NETPECHU_KEYSTORE")
            if (store != null) {
                storeFile = file(store)
                storePassword = System.getenv("NETPECHU_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("NETPECHU_KEY_ALIAS")
                keyPassword = System.getenv("NETPECHU_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (System.getenv("NETPECHU_KEYSTORE") != null) signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true // libsignal needs it
    }

    packaging {
        // libsignal-client ships desktop and test-only natives; phones need only libsignal_jni.so.
        jniLibs.excludes += "**/libsignal_jni_testing.so"
        resources.excludes += listOf("/*.dylib", "/*.dll", "/libsignal_jni*.so")
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.icons)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.process)
    implementation(libs.coroutines.android)
    implementation(libs.okhttp)
    implementation(libs.sqlcipher)
    implementation(libs.sqlite)
    implementation(libs.firebase.messaging)
    implementation(libs.zxing.core)
    implementation(libs.zxing.embedded)
    implementation(libs.libsignal.android)
    coreLibraryDesugaring(libs.desugar)

    testImplementation(libs.junit)
    androidTestImplementation(libs.test.runner)
    androidTestImplementation(libs.test.ext.junit)
    testImplementation(libs.json) // android.jar's org.json is a stub in unit tests
    // Host (desktop) native library so libsignal runs in JVM unit tests.
    testImplementation(libs.libsignal.client)
}

// libsignal-client's host jar targets Java 21, so unit tests run on a 21 toolchain.
tasks.withType<Test>().configureEach {
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) })
}
