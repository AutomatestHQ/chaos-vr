// SPDX-License-Identifier: MIT
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "org.automatest.chaosvr.safety"
    compileSdk = 35

    defaultConfig {
        minSdk = 29
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":core-media"))
    testImplementation(libs.junit)
}
