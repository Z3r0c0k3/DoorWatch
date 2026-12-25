import java.net.URI
import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.kapt")
}

kapt { arguments { arg("room.schemaLocation", "$projectDir/schemas") } }
layout.buildDirectory.set(file("build-output"))
dependencyLocking { lockAllConfigurations() }

// Bundle both networks in the APK. No model downloads or cloud inference on the device.
val faceAssets = layout.buildDirectory.dir("generated/doorwatch/assets")
val prepareDoorWatchModels by tasks.registering {
    val revision = "48b10fa505aeb51fbd127fc60a5c660040e823b7"
    val models = mapOf(
        "face_detection_yunet/face_detection_yunet_2023mar.onnx" to
            "8f2383e4dd3cfbb4553ea8718107fc0423210dc964f9f4280604804ed2552fa4",
        "face_recognition_sface/face_recognition_sface_2021dec.onnx" to
            "0ba9fbfa01b5270c96627c4ef784da859931e02f04419c829e83484087c34e79"
    )
    inputs.property("models", models)
    inputs.property("revision", revision)
    outputs.dir(faceAssets)
    val offline = gradle.startParameter.isOffline
    doLast {
        fun File.sha256(): String {
            val digest = MessageDigest.getInstance("SHA-256")
            inputStream().use { input ->
                val buffer = ByteArray(65536)
                while (true) {
                    val size = input.read(buffer)
                    if (size < 0) break
                    digest.update(buffer, 0, size)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
        val directory = faceAssets.get().dir("doorwatch").asFile.apply { mkdirs() }
        for ((path, hash) in models) {
            val target = directory.resolve(path.substringAfterLast('/'))
            if (target.isFile && target.sha256() == hash) continue
            check(!offline) { "Run :app:prepareDoorWatchModels online to download $path" }
            val url = "https://media.githubusercontent.com/media/opencv/opencv_zoo/$revision/models/$path"
            val source = URI(url).toURL().openConnection().apply {
                connectTimeout = 15000
                readTimeout = 60000
            }
            val temporary = temporaryDir.resolve(target.name)
            source.getInputStream().use { input -> temporary.outputStream().use { input.copyTo(it) } }
            check(temporary.sha256() == hash) { "Checksum mismatch for $path" }
            temporary.copyTo(target, overwrite = true)
        }
    }
}

tasks.named("preBuild") { dependsOn(prepareDoorWatchModels) }

android {
    namespace = "dev.frontconsole.launcher"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.frontconsole.launcher"
        minSdk = 26
        targetSdk = 35
        versionCode = 17
        versionName = "0.10.1"
        val releaseBuild = providers.environmentVariable("GITHUB_RUN_NUMBER").orNull?.toIntOrNull() ?: 0
        buildConfigField("int", "RELEASE_BUILD", releaseBuild.toString())
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildTypes { release { isMinifyEnabled = false } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    sourceSets["main"].assets.srcDir(faceAssets)
    packaging {
        // Preserve all ABIs and keep the universal APK within the updater's 128 MiB limit.
        jniLibs.useLegacyPackaging = true
        dex.useLegacyPackaging = true
        resources.pickFirsts += setOf("META-INF/LICENSE.md", "META-INF/NOTICE.md")
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.10.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("com.google.android.gms:play-services-auth:22.0.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.camera:camera-camera2:1.5.3")
    implementation("androidx.camera:camera-lifecycle:1.5.3")
    implementation("org.opencv:opencv:4.12.0")
    implementation("androidx.room:room-runtime:2.8.4")
    implementation("androidx.room:room-ktx:2.8.4")
    kapt("androidx.room:room-compiler:2.8.4")
    implementation("androidx.datastore:datastore-preferences:1.1.7")
    val filament = "1.68.5"
    implementation("com.google.android.filament:filament-android:$filament")
    implementation("com.google.android.filament:gltfio-android:$filament")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.bouncycastle:bcprov-jdk18on:1.87")
    implementation("org.bouncycastle:bcpkix-jdk18on:1.87")
    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
}

