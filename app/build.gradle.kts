plugins { id("com.android.application") version "8.10.1" }
val media3Version = "1.11.2"
val vlcVersion = "3.7.8"
android {
    buildFeatures { buildConfig = true }
    namespace = "com.zorlu.salon"
    compileSdk = 36
    defaultConfig {
        buildConfigField("String", "MEDIA3_VERSION", "\"$media3Version\"")
        buildConfigField("String", "VLC_VERSION", "\"$vlcVersion\"")
        applicationId = "com.zorlu.salon.next"
        minSdk = 26
        targetSdk = 34
        versionCode = 56
        versionName = "5.0.4"
        ndk { abiFilters += listOf("armeabi-v7a", "arm64-v8a") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
dependencies {
    implementation(files("libs/core-3.5.3.jar"))

    implementation("org.videolan.android:libvlc-all:$vlcVersion")
    implementation("androidx.annotation:annotation:1.7.1")
    implementation("org.jetbrains.kotlin:kotlin-stdlib:1.9.24")
    implementation("androidx.media3:media3-exoplayer:${media3Version}")
    implementation("androidx.media3:media3-exoplayer-hls:${media3Version}")
    implementation("androidx.media3:media3-ui:${media3Version}")
    implementation(files("libs/media3-ffmpeg-decoder-1.9.0+1.aar"))
    implementation(files("libs/media3-1.9.0-dav1d.aar", "libs/media3-1.9.0-libvpx.aar"))
}


tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.isIncremental = false
    System.getenv("SALON_JAVAC")?.let { executable ->
        options.isFork = true
        options.forkOptions.executable = executable
    }
}







