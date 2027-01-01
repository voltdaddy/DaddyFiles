import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

/** Which phones to build for. `-Pabi=x86_64` builds only for an emulator, which is quicker. */
val abis = (findProperty("abi") as String? ?: "arm64-v8a,armeabi-v7a,x86_64").split(",")

/** The key for signing a release, not in git. Without it the debug key is used, for trying out: such an app takes no updates. */
val keys = Properties().apply {
    val file = rootDir.resolve("../keys/keystore.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

/** The same version as everything else. */
val version = Regex("(?m)^version = \"(\\d+)\\.(\\d+)\\.(\\d+)\"").find(rootDir.resolve("../Cargo.toml").readText())!!.groupValues.drop(1).map(String::toInt)

/** Where newer versions are looked for. Another place only for trying it out; what is there must be signed just the same. */
val updates = findProperty("updates") as String? ?: "https://github.com/voltdaddy/DaddyFiles/releases/latest/download"

android {
    namespace = "org.daddyfiles.app"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    ndkVersion = "30.0.16248370"

    defaultConfig {
        applicationId = "org.daddyfiles.app"
        minSdk = 29
        targetSdk = 37
        versionCode = version[0] * 10_000 + version[1] * 100 + version[2]
        versionName = version.joinToString(".")
        buildConfigField("String", "UPDATES", "\"$updates\"")
        ndk { abiFilters += abis }
    }

    signingConfigs {
        if (!keys.isEmpty) create("release") {
            storeFile = rootDir.resolve("../keys").resolve(keys.getProperty("storeFile"))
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

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // The tests run on the PC, where Android's own classes do nothing.
    testOptions { unitTests.isReturnDefaultValues = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // The same pictures and the same plasma as on the PC.
    sourceSets["main"].assets.directories.add(rootDir.resolve("../art").path)
    sourceSets["main"].jniLibs.directories.add(layout.buildDirectory.dir("rust").get().asFile.path)

    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
}

/** Builds the Rust side. Always optimised: hashing and encryption are far too slow without. */
val rust = tasks.register<Exec>("rust") {
    val out = layout.buildDirectory.dir("rust").get().asFile.path
    // Otherwise `clean` could take the library away again after it was built.
    mustRunAfter("clean")
    // `cargo ndk` leaves a library alone that is younger than what it built, also when that is one of another version.
    doFirst { File(out).deleteRecursively() }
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

// `-Pnorust` for the tests of the Kotlin part, which need no library.
if (findProperty("norust") == null) tasks.named("preBuild") { dependsOn(rust) }

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.13.0")
    // Plays videos and music in the preview.
    implementation("androidx.media3:media3-exoplayer:1.11.2")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20261213")
}
