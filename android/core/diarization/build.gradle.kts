import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    // KGP уже на classpath: AGP 9 подключает его сам, отдельная версия здесь конфликтует.
    id("org.jetbrains.kotlin.jvm")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":core:media"))
    implementation(project(":core:asr"))
    implementation(project(":core:features"))
    implementation(libs.jtransforms)

    compileOnly(libs.onnxruntime)

    testImplementation(libs.onnxruntime)
    testImplementation(libs.kotlinx.serialization.json)
    testImplementation(libs.junit)
}

tasks.test {
    useJUnit()
    testLogging {
        events("passed", "failed", "skipped")
        showStandardStreams = true
    }
    systemProperty("gigaam.segModel", providers.environmentVariable("GIGAAM_SEG_MODEL").orNull ?: "")
    systemProperty("gigaam.embModel", providers.environmentVariable("GIGAAM_EMB_MODEL").orNull ?: "")
}
