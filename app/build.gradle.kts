// SPDX-License-Identifier: MIT
plugins {
    alias(libs.plugins.android.application)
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

    lint {
        abortOnError = true
        warningsAsErrors = false
        checkReleaseBuilds = false
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

abstract class CopyRemotePlayShadersTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val shaderFiles: ConfigurableFileCollection

    @get:Input
    abstract val expectedShaderNames: ListProperty<String>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun copyShaders() {
        val expected = expectedShaderNames.get()
        if (expected.isEmpty()) {
            throw GradleException("CopyRemotePlayShadersTask requires at least one expected .frag shader")
        }
        val existingByName = shaderFiles.files.filter { it.isFile }.associateBy { it.name }
        val missing = expected.filter { it !in existingByName }
        if (missing.isNotEmpty()) {
            throw GradleException("Missing required remote play shader file(s): ${missing.joinToString(", ")}")
        }
        val dest = outputDir.get().asFile.resolve("shaders")
        dest.deleteRecursively()
        dest.mkdirs()
        expected.forEach { name ->
            val src = existingByName.getValue(name)
            src.copyTo(dest.resolve(src.name), overwrite = true)
        }
    }
}

androidComponents {
    onVariants { variant ->
        val variantCap = variant.name.replaceFirstChar { it.uppercaseChar() }
        val requiredShaders = listOf(
            rootProject.file("native/shaders/sgsr_v1_oes_4k.frag"),
            rootProject.file("native/shaders/panini_180_arena.frag"),
            rootProject.file("native/shaders/ou3d_dibr_framefill_vsr.frag"),
        )
        val copyShadersTask = tasks.register<CopyRemotePlayShadersTask>("copy${variantCap}RemotePlayShaders") {
            shaderFiles.from(requiredShaders)
            expectedShaderNames.set(requiredShaders.map { it.name })
            outputDir.set(layout.buildDirectory.dir("generated/shaders/${variant.name}"))
        }
        variant.sources.assets?.addGeneratedSourceDirectory(
            copyShadersTask,
            CopyRemotePlayShadersTask::outputDir,
        )
    }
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
