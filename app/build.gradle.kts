plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.aboutlibraries.android)
}

android {
    namespace = "io.github.vlukyanets.lemonflow"
    compileSdk = 37

    defaultConfig {
        applicationId = "io.github.vlukyanets.lemonflow"
        minSdk = 34
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            // R8: drops unused code (Compose, Material, ...) and resources. A missing keep rule only
            // fails at runtime, so a release build is tried on a device before it ships.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    // One APK per CPU architecture, each with only its own SQLCipher library. arm64 is nearly
    // every phone since ~2017, armeabi-v7a older 32-bit ones, x86_64 emulators. Google Play
    // would get an App Bundle instead.
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }
}

// Each architecture's APK gets its own version code (versionCode * 10 + n), so an update never
// offers a phone the APK of another architecture.
val abiCodes = mapOf("armeabi-v7a" to 1, "arm64-v8a" to 2, "x86_64" to 3)
androidComponents {
    onVariants { variant ->
        variant.outputs.forEach { output ->
            val abi = output.filters.find { it.filterType == com.android.build.api.variant.FilterConfiguration.FilterType.ABI }?.identifier
            val base = output.versionCode.orNull ?: return@forEach
            abiCodes[abi]?.let { code -> output.versionCode.set(base * 10 + code) }
        }
    }
}

// Generates R.raw.aboutlibraries (third-party licenses shown in the app) and fails the
// build when a dependency uses a license outside the allow-list (see AGENTS.md).
aboutLibraries {
    offlineMode = true
    collect {
        configPath = file("aboutlibraries")
        includePlatform = false
    }
    license {
        strictMode = com.mikepenz.aboutlibraries.plugin.StrictMode.FAIL
        allowedLicenses.addAll("Apache-2.0", "MIT", "BSD-2-Clause", "BSD-3-Clause", "ISC")
        // SQLCipher's POM names no license; its text (BSD-3-Clause) is in aboutlibraries/licenses.
        // OFL-1.1 only for the OpenDyslexic font (owner's approval, 2026-12-04), bundled unmodified.
        allowedLicensesMap = mapOf(
            "SQLCipher Community Edition License" to listOf("net.zetetic"),
            "OFL-1.1" to listOf("org.opendyslexic"),
        )
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
    arg("room.generateKotlin", "true")
}

dependencies {
    implementation(project(":domain"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)

    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.sqlcipher.android)
    implementation(libs.androidx.sqlite)

    implementation(libs.aboutlibraries.compose.m3)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.navigation3)
    implementation(libs.navigation3.ui)
    implementation(libs.reorderable)

    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
}
