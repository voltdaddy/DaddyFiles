import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

/** Which phones to build for. `-Pabi=x86_64` builds only for an emulator, which is quicker. */
val abis = (findProperty("abi") as String? ?: "arm64-v8a,armeabi-v7a,x86_64").split(",")

/** The key for signing a release. Without this file the debug key is used, for trying out. */
val keys = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

android {
    namespace = "org.daddyfiles.app"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    ndkVersion = "30.0.16248370"

    defaultConfig {
        applicationId = "org.daddyfiles.app"
        minSdk = 29
        targetSdk = 37
        versionCode = 6
        versionName = "0.3.3"
        ndk { abiFilters += abis }
    }

    signingConfigs {
        if (!keys.isEmpty) create("release") {
            storeFile = rootProject.file(keys.getProperty("storeFile"))
            storePassword = keys.getProperty("storePassword")
            keyAlias = keys.getProperty("keyAlias")
            keyPassword = keys.getProperty("keyPassword")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    buildFeatures { compose = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    sourceSets["main"].jniLibs.directories.add(layout.buildDirectory.dir("rust").get().asFile.path)

    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
}

/** Builds the Rust side. Always optimised: hashing and encryption are far too slow without. */
val rust = tasks.register<Exec>("rust") {
    val out = layout.buildDirectory.dir("rust").get().asFile.path
    // Otherwise `clean` could take the library away again after it was built.
    mustRunAfter("clean")
    workingDir = rootDir.parentFile
    environment("ANDROID_NDK_HOME", androidComponents.sdkComponents.ndkDirectory.get().asFile.path)
    commandLine(
        buildList {
            addAll(listOf("cargo", "ndk", "-P", "29", "-o", out))
            abis.forEach { addAll(listOf("-t", it)) }
            addAll(listOf("build", "-p", "bridge", "--release"))
        },
    )
}

tasks.named("preBuild") { dependsOn(rust) }

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.11.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.13.0")
    // Plays videos and music in the preview.
    implementation("androidx.media3:media3-exoplayer:1.11.2")
}
