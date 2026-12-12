import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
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
    api(project(":core:storage-api"))
    testImplementation(project(":core:storage-testing"))
    testImplementation(libs.kotlin.test)
}

tasks.test {
    useJUnitPlatform()
    // Імена файлів із кирилицею потребують UTF-8 незалежно від локалі середовища.
    environment("LC_ALL", "C.UTF-8")
}
