import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "dev.dubr1k.gigaam"
    compileSdk = 36
    ndkVersion = "27.3.13750724"
    sourceSets["main"].assets.directories.add("../../licenses")
    sourceSets["main"].assets.directories.add("../../src/services/updates/keys")

    defaultConfig {
        applicationId = "dev.dubr1k.gigaam"
        minSdk = 28
        targetSdk = 36
        versionCode = 4000000
        versionName = "4.0.0"
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
            isUniversalApk = true
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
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
        unitTests.isIncludeAndroidResources = true
    }
}

// AGP не считает отсутствующие jniLibs ошибкой. Не выпускаем неполный APK.
val checkReleaseJni = tasks.register("checkReleaseJni") {
    val libraries = android.splits.abiFilters.flatMap { abi ->
        listOf("libtinyasr_jni.so", "libffaudio.so").map { file("src/main/jniLibs/$abi/$it") }
    }
    inputs.files(libraries)
    doLast {
        val missing = libraries.filterNot { it.isFile && it.length() > 0 }
        check(missing.isEmpty()) {
            "Run bash native/build-all.sh. Missing: $missing"
        }
    }
}

androidComponents.onVariants(androidComponents.selector().withBuildType("release")) {
    it.lifecycleTasks.registerPreBuild(checkReleaseJni)
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":core:features"))
    implementation(project(":core:media"))
    implementation(project(":core:asr"))
    implementation(project(":core:models"))
    implementation(project(":core:export"))
    implementation(project(":core:history"))
    implementation(project(":core:diarization"))
    implementation(project(":core:tinyasr"))
    implementation(libs.onnxruntime.android)
    implementation(libs.commonmark.core)
    implementation(libs.commonmark.tables)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.common)
    implementation(libs.androidx.media3.transformer)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)

    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.androidx.test.ext.junit)

    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.espresso.core)
}
