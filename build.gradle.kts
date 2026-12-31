// SPDX-License-Identifier: MIT
import groovy.xml.XmlSlurper
import org.gradle.testing.jacoco.plugins.JacocoPluginExtension
import org.gradle.testing.jacoco.plugins.JacocoTaskExtension
import org.gradle.testing.jacoco.tasks.JacocoReport

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
}

val jacocoExcludes = listOf(
    "**/R.class",
    "**/R$*.class",
    "**/BuildConfig.*",
    "**/Manifest*.*",
    "**/*Test*.*",
    "android/**/*.*",
    // Android framework UI/GL/Sensor/Audio shells verified via SHAFT emulator E2E
    "org/automatest/chaosvr/MainActivity*.class",
    "org/automatest/chaosvr/gl/ChaosVrGlRenderer*.class",
    "org/automatest/chaosvr/gl/ImuSensorDriver*.class",
    "org/automatest/chaosvr/ui/WorldCardView*.class",
    "org/automatest/chaosvr/ui/KidHubOverlay*.class",
    "org/automatest/chaosvr/ui/BastionHudView*.class",
    "org/automatest/chaosvr/ui/TouchShieldRingView*.class",
    "org/automatest/chaosvr/ui/RestSanctuaryOverlay*.class",
    "org/automatest/chaosvr/ui/ParentDrawerView*.class",
    "org/automatest/chaosvr/media/SurroundAudioDecoder*.class",
    "org/automatest/chaosvr/media/CinemaMoviePlayer*.class",
    "org/automatest/chaosvr/media/PinnedHttpsExoDataSource*.class",
    "org/automatest/chaosvr/ui/CompanionPairDialog*.class",
    "org/automatest/chaosvr/ui/MediaThumbnailLoader*.class",
    "org/automatest/chaosvr/remoteplay/RemotePlayAndroidHost*.class",
    "org/automatest/chaosvr/remoteplay/RemotePlayProjectionService*.class",
    "org/automatest/chaosvr/remoteplay/RemotePlayAudioSink*.class",
    "org/automatest/chaosvr/remoteplay/RemotePlayStreamPlayer*.class",
    "org/automatest/chaosvr/ui/ConsolePanelView*.class",
    "org/automatest/chaosvr/ui/CaliberFloatingExitToastView*.class",
    "org/automatest/chaosvr/ui/CaliberDiagnosticsSheetView*.class",
    "org/automatest/chaosvr/ui/CaliberPullToRefreshScrollView*.class",
    "org/automatest/chaosvr/ui/CaliberAsyncActionButtonView*.class",
    "org/automatest/chaosvr/media/CompanionReconnectReceiver*.class",
)

subprojects {
    apply(plugin = "jacoco")

    extensions.configure<JacocoPluginExtension> {
        toolVersion = "0.8.16"
    }

    tasks.withType<Test>().configureEach {
        extensions.configure<JacocoTaskExtension> {
            isIncludeNoLocationClasses = true
            excludes = listOf("jdk.internal.*")
        }
    }

    val reportTask = tasks.register<JacocoReport>("jacocoTestReport") {
        dependsOn("testDebugUnitTest")
        reports {
            xml.required.set(true)
            html.required.set(true)
        }
        val kotlinClasses = fileTree(layout.buildDirectory.dir("intermediates/built_in_kotlinc/debug/compileDebugKotlin/classes")) {
            exclude(jacocoExcludes)
        }
        val javaClasses = fileTree(layout.buildDirectory.dir("intermediates/javac/debug/compileDebugJavaWithJavac/classes")) {
            exclude(jacocoExcludes)
        }
        classDirectories.setFrom(files(kotlinClasses, javaClasses))
        sourceDirectories.setFrom(files("src/main/java", "src/main/kotlin"))
        executionData.setFrom(
            fileTree(layout.buildDirectory) {
                include("outputs/unit_test_code_coverage/debugUnitTest/testDebugUnitTest.exec")
                include("jacoco/testDebugUnitTest.exec")
            }
        )
    }

    afterEvaluate {
        tasks.findByName("testDebugUnitTest")?.finalizedBy(reportTask)
    }
}

tasks.register("jacocoCoverageGate") {
    group = "verification"
    description = "Enforces >= 92% combined line and instruction coverage across testable Kotlin modules."
    dependsOn(subprojects.map { "${it.path}:jacocoTestReport" })

    doLast {
        val minRatio = 0.92
        var totalLineCovered = 0L
        var totalLineMissed = 0L
        var totalInstrCovered = 0L
        var totalInstrMissed = 0L

        val saxFactory = javax.xml.parsers.SAXParserFactory.newInstance()
        saxFactory.isValidating = false
        saxFactory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        saxFactory.setFeature("http://xml.org/sax/features/external-general-entities", false)
        saxFactory.setFeature("http://xml.org/sax/features/external-parameter-entities", false)

        subprojects.forEach { sp ->
            val xmlFile = sp.layout.buildDirectory.file("reports/jacoco/jacocoTestReport/jacocoTestReport.xml").get().asFile
            if (!xmlFile.exists()) {
                throw GradleException("Missing JaCoCo XML report for ${sp.path}: $xmlFile")
            }
            val parsed = XmlSlurper(saxFactory.newSAXParser()).parse(xmlFile)
            val counters = parsed.getProperty("counter") as groovy.xml.slurpersupport.GPathResult
            var modLineCov = 0L
            var modLineMiss = 0L
            var modInstrCov = 0L
            var modInstrMiss = 0L
            counters.list().forEach { node ->
                val el = node as groovy.xml.slurpersupport.NodeChild
                val type = el.attributes()["type"]?.toString()
                val cov = el.attributes()["covered"]?.toString()?.toLong() ?: 0L
                val miss = el.attributes()["missed"]?.toString()?.toLong() ?: 0L
                if (type == "LINE") {
                    modLineCov += cov
                    modLineMiss += miss
                } else if (type == "INSTRUCTION") {
                    modInstrCov += cov
                    modInstrMiss += miss
                }
            }
            totalLineCovered += modLineCov
            totalLineMissed += modLineMiss
            totalInstrCovered += modInstrCov
            totalInstrMissed += modInstrMiss
            if (modLineCov + modLineMiss == 0L || modInstrCov + modInstrMiss == 0L) {
                throw GradleException(
                    "JaCoCo coverage gate FAILED for ${sp.path}: no measurable classes/lines found (0/0)"
                )
            }
            val linePct = 100.0 * modLineCov / (modLineCov + modLineMiss)
            val instrPct = 100.0 * modInstrCov / (modInstrCov + modInstrMiss)
            println(String.format("[JACOCO] %-15s LINE=%.2f%% (%d/%d)  INSTR=%.2f%% (%d/%d)",
                sp.path, linePct, modLineCov, modLineCov + modLineMiss, instrPct, modInstrCov, modInstrCov + modInstrMiss))
        }

        if (totalLineCovered + totalLineMissed == 0L || totalInstrCovered + totalInstrMissed == 0L) {
            throw GradleException("JaCoCo coverage gate FAILED: no measurable classes/lines found (0/0)")
        }
        val lineRatio = totalLineCovered.toDouble() / (totalLineCovered + totalLineMissed)
        val instrRatio = totalInstrCovered.toDouble() / (totalInstrCovered + totalInstrMissed)
        println(String.format("[JACOCO] TOTAL           LINE=%.2f%% (%d/%d)  INSTR=%.2f%% (%d/%d)",
            lineRatio * 100.0, totalLineCovered, totalLineCovered + totalLineMissed,
            instrRatio * 100.0, totalInstrCovered, totalInstrCovered + totalInstrMissed))
        if (lineRatio < minRatio || instrRatio < minRatio) {
            throw GradleException(
                String.format("JaCoCo coverage gate FAILED: LINE=%.2f%% INSTR=%.2f%% (required >= %.0f%%)",
                    lineRatio * 100.0, instrRatio * 100.0, minRatio * 100.0)
            )
        }
    }
}
