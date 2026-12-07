plugins { id("com.android.application") version "8.5.2" }
android {
    namespace = "com.zorlu.salon"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.zorlu.salon.next"
        minSdk = 26
        targetSdk = 34
        versionCode = 44
        versionName = "4.4.9"
        ndk { abiFilters += listOf("armeabi-v7a", "arm64-v8a") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
dependencies {
    val media3Version = "1.9.0"
    implementation("org.videolan.android:libvlc-all:3.6.5")
    implementation("androidx.annotation:annotation:1.7.1")
    implementation("org.jetbrains.kotlin:kotlin-stdlib:1.9.24")
    implementation("androidx.media3:media3-exoplayer:${media3Version}")
    implementation("androidx.media3:media3-exoplayer-hls:${media3Version}")
    implementation("androidx.media3:media3-ui:${media3Version}")
    implementation("org.jellyfin.media3:media3-ffmpeg-decoder:${media3Version}+1")
    implementation(files("libs/media3-${media3Version}-dav1d.aar", "libs/media3-${media3Version}-libvpx.aar"))
}


tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.isIncremental = false
    System.getenv("SALON_JAVAC")?.let { executable ->
        options.isFork = true
        options.forkOptions.executable = executable
    }
}



