import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.kotlin.serialization)
}

// The release workflow sets these from the version tag; other builds use the defaults.
val releaseVersionName = providers.gradleProperty("droiddive.versionName")
val releaseVersionCode = providers.gradleProperty("droiddive.versionCode")

// -Pdroiddive.look=<absolute folder> draws every state of the bar and its drawings into PNG files there.
// The view tests in the same package need the same renderer, so none of them runs without it.
val lookPictures = providers.gradleProperty("droiddive.look")

// Release signing comes from the environment (docs/BUILD.md). Without it the release APK is unsigned.
val releaseKeystore = providers.environmentVariable("ANDROID_KEYSTORE_FILE").orNull?.takeIf { it.isNotBlank() }

android {
    namespace = "dev.droiddive.android"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }
    buildToolsVersion = "37.0.0"

    defaultConfig {
        applicationId = "dev.droiddive.android"
        minSdk = 26
        targetSdk = 37
        versionCode = releaseVersionCode.orNull?.toInt() ?: 3
        versionName = releaseVersionName.orNull ?: "0.1.0-alpha.3"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Needs a real task model, so it runs only on request (docs/EVALS.md).
        if (!providers.gradleProperty("droiddive.evals").isPresent) {
            testInstrumentationRunnerArguments["notClass"] = "dev.droiddive.android.evals.ModelEvalTest"
        }
    }

    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = file(releaseKeystore)
                storePassword = providers.environmentVariable("ANDROID_KEYSTORE_PASSWORD").orNull
                keyAlias = providers.environmentVariable("ANDROID_KEY_ALIAS").orNull
                keyPassword = providers.environmentVariable("ANDROID_KEY_PASSWORD").orNull
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = false
            isShrinkResources = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    buildTypes {
        // For pre-releases: installs over the debug app, but Android runs it at full speed.
        create("preview") {
            initWith(getByName("release"))
            matchingFallbacks += "release"
            applicationIdSuffix = ".debug"
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = lookPictures.isPresent
            all { test ->
                if (lookPictures.isPresent) {
                    test.systemProperty("droiddive.look", lookPictures.get())
                    // Draws with the hardware renderer, which clips rounded corners and draws shadows.
                    test.systemProperty("roborazzi.test.record", "true")
                    test.systemProperty("robolectric.graphicsMode", "NATIVE")
                    test.systemProperty("robolectric.pixelCopyRenderMode", "hardware")
                    test.maxHeapSize = "768m"
                    // The renderer unpacks 190 MB, which may not fit in a /tmp held in memory.
                    test.systemProperty("java.io.tmpdir", test.temporaryDir.absolutePath)
                } else {
                    test.exclude("**/look/*")
                }
            }
        }
    }

    lint {
        abortOnError = false
        warningsAsErrors = false
        disable += setOf("AndroidGradlePluginVersion", "GradleDependency", "NewerVersionAvailable")
    }

    packaging {
        resources.excludes +=
            setOf("/META-INF/{AL2.0,LGPL2.1}", "/META-INF/DEPENDENCIES", "/about.html")
    }
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)

    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.roborazzi)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.robolectric) {
        // 165 MB, and only needed to draw.
        if (!lookPictures.isPresent) exclude(group = "org.robolectric", module = "nativeruntime-dist-compat")
    }

    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.uiautomator)
    androidTestImplementation(libs.okhttp.mockwebserver)
}
