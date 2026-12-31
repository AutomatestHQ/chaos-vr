// SPDX-License-Identifier: MIT
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "org.automatest.chaosvr"
    compileSdk = 35
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = "org.automatest.chaosvr"
        minSdk = 29
        targetSdk = 35
        val rawVersionCode = project.findProperty("chaosVrVersionCode")?.toString()?.trim()
        val rawVersionName = project.findProperty("chaosVrVersionName")?.toString()?.trim()
        if ((rawVersionCode != null) != (rawVersionName != null)) {
            throw GradleException(
                "Both -PchaosVrVersionName and -PchaosVrVersionCode must be supplied together " +
                    "(got versionName=${rawVersionName ?: "<unset>"}, versionCode=${rawVersionCode ?: "<unset>"})"
            )
        }
        versionCode = if (rawVersionCode != null) {
            rawVersionCode.toIntOrNull()?.takeIf { it > 0 }
                ?: throw GradleException("Invalid -PchaosVrVersionCode='$rawVersionCode' (expected positive integer)")
        } else {
            4
        }
        versionName = if (rawVersionName != null) {
            rawVersionName.takeIf { it.isNotEmpty() }
                ?: throw GradleException("Invalid -PchaosVrVersionName (must not be blank)")
        } else {
            "1.1.0"
        }

        externalNativeBuild {
            cmake {
                cppFlags += listOf("-std=c++20", "-Wall", "-Wextra", "-Werror")
                arguments += listOf("-DCHAOSVR_BUILD_TESTS=OFF")
            }
        }
    }

    buildTypes {
        release {
            ndk {
                abiFilters += "arm64-v8a"
            }
            isMinifyEnabled = false
            isDebuggable = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            ndk {
                abiFilters += listOf("arm64-v8a", "x86_64")
            }
            isDebuggable = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    externalNativeBuild {
        cmake {
            path = file("../native/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
    }

    sourceSets {
        getByName("main") {
            assets.srcDir(layout.buildDirectory.dir("generated/shaders"))
        }
    }

    lint {
        abortOnError = true
        warningsAsErrors = false
        checkReleaseBuilds = false
    }
}

val copyRemotePlayShaders = tasks.register<Copy>("copyRemotePlayShaders") {
    from(rootProject.file("native/shaders/sgsr_v1_oes_4k.frag"))
    from(rootProject.file("native/shaders/panini_180_arena.frag"))
    from(rootProject.file("native/shaders/ou3d_dibr_framefill_vsr.frag"))
    into(layout.buildDirectory.dir("generated/shaders/shaders"))
}

tasks.named("preBuild") {
    dependsOn(copyRemotePlayShaders)
}

dependencies {
    implementation(project(":core-vr"))
    implementation(project(":core-optics"))
    implementation(project(":core-media"))
    implementation(project(":core-depth"))
    implementation(project(":core-worlds"))
    implementation(project(":core-safety"))
    implementation(project(":core-copilot"))
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.datasource)
    implementation(libs.media3.extractor)
    implementation(libs.media3.common)

    testImplementation(libs.junit)
}
