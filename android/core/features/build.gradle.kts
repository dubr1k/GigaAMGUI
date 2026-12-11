import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    // KGP уже на classpath: AGP 9 подключает его сам, отдельная версия здесь конфликтует.
    id("org.jetbrains.kotlin.jvm")
}

// Байткод 17: Android не принимает классы новее, а собираем мы JDK 21.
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
    implementation(libs.jtransforms)

    testImplementation(libs.junit)
}

tasks.test {
    useJUnit()
    testLogging {
        events("passed", "failed", "skipped")
        showStandardStreams = true
    }
}
