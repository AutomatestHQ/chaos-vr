// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class CinemaLibraryManagerTest {
    @Test
    fun detectsAllElevenStereoModesAndSupportsFourteenExtensions() {
        for (ext in listOf("mp4", "mkv", "webm", "m4v", "mov", "avi", "ts", "m2ts", "flv", "3gp", "wmv", "mpg", "mpeg", "ogv")) {
            assertTrue("Missing extension $ext", ext in CinemaLibraryManager.SUPPORTED_EXTENSIONS)
        }
        assertEquals(CinemaStereoMode.VR360_SBS, CinemaLibraryManager.detectStereoMode("coaster.360-sbs.mp4"))
        assertEquals(CinemaStereoMode.VR360_OU, CinemaLibraryManager.detectStereoMode("space_360_ou.mkv"))
        assertEquals(CinemaStereoMode.VR360_MONO, CinemaLibraryManager.detectStereoMode("jungle.360.webm"))
        assertEquals(CinemaStereoMode.VR180_SBS, CinemaLibraryManager.detectStereoMode("dragon.vr180-sbs.mp4"))
        assertEquals(CinemaStereoMode.HALF_SBS, CinemaLibraryManager.detectStereoMode("movie.hsbs.mp4"))
        assertEquals(CinemaStereoMode.FULL_SBS, CinemaLibraryManager.detectStereoMode("family_trip.sbs.mp4"))
        assertEquals(CinemaStereoMode.HALF_OU, CinemaLibraryManager.detectStereoMode("movie.hou.mkv"))
        assertEquals(CinemaStereoMode.FULL_OU, CinemaLibraryManager.detectStereoMode("movie.over-under.avi"))
        assertEquals(CinemaStereoMode.ANAGLYPH_RC, CinemaLibraryManager.detectStereoMode("movie.anaglyph.mp4"))
        assertEquals(CinemaStereoMode.FLAT_2D, CinemaLibraryManager.detectStereoMode("movie.flat-2d.mov"))
        assertEquals(CinemaStereoMode.REALTIME_2D_TO_3D, CinemaLibraryManager.detectStereoMode("cartoon_ep1.mp4"))
    }

    @Test
    fun handlesMissingOrNullDirectoryGracefully() {
        assertTrue(CinemaLibraryManager.scanMoviesDir(null).isEmpty())
        assertTrue(CinemaLibraryManager.scanExperiencesDir(null).isEmpty())
        val nonexistent = File("/tmp/chaosvr-nonexistent-movies-dir-xyz")
        assertTrue(CinemaLibraryManager.scanMoviesDir(nonexistent).isEmpty())
    }

    @Test
    fun scansMoviesAndExperiencesPairsSidecarsAndIgnoresNonVideoFiles() {
        val dir = Files.createTempDirectory("chaosvr-movies-test").toFile()
        try {
            val sbsVideo = File(dir, "space_odyssey.sbs.mp4").apply { writeBytes(ByteArray(128)) }
            val sidecar = File(dir, "space_odyssey.sbs.cvr3d").apply { writeBytes(ByteArray(32)) }
            val flatVideo = File(dir, "dino-adventure.avi").apply { writeBytes(ByteArray(64)) }
            File(dir, "notes.txt").writeText("ignored")
            File(dir, "cover.png").writeBytes(ByteArray(16))

            val items = CinemaLibraryManager.scanMoviesDir(dir)
            assertEquals(2, items.size)
            assertEquals(2, CinemaLibraryManager.scanExperiencesDir(dir).size)

            val first = items[0]
            assertEquals("dino adventure", first.title)
            assertEquals(flatVideo.name, first.videoFile.name)
            assertNull(first.sidecarFile)
            assertEquals(CinemaStereoMode.REALTIME_2D_TO_3D, first.detectedStereoMode)
            assertEquals(64L, first.sizeBytes)

            val second = items[1]
            assertEquals("space odyssey", second.title)
            assertEquals(sbsVideo.name, second.videoFile.name)
            assertNotNull(second.sidecarFile)
            assertEquals(sidecar.name, second.sidecarFile?.name)
            assertEquals(CinemaStereoMode.FULL_SBS, second.detectedStereoMode)
            assertEquals(128L, second.sizeBytes)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun cleanupStalePartFilesRemovesOnlyPartFilesAndHandlesMissingDirs() {
        assertEquals(0, CinemaLibraryManager.cleanupStalePartFiles(null))
        assertEquals(0, CinemaLibraryManager.cleanupStalePartFiles(File("/tmp/chaosvr-nonexistent-part-dir-xyz")))

        val dir = Files.createTempDirectory("chaosvr-part-cleanup-test").toFile()
        try {
            val part1 = File(dir, "movie_a.mp4.part").apply { writeBytes(ByteArray(32)) }
            val part2 = File(dir, "ride_b.mkv.PART").apply { writeBytes(ByteArray(16)) }
            val video = File(dir, "finished.mp4").apply { writeBytes(ByteArray(64)) }
            val sidecar = File(dir, "finished.cvr3d").apply { writeBytes(ByteArray(8)) }
            val nestedDir = File(dir, "folder.part").apply { mkdirs() }

            val removed = CinemaLibraryManager.cleanupStalePartFiles(dir)
            assertEquals(2, removed)
            assertTrue(!part1.exists())
            assertTrue(!part2.exists())
            assertTrue(video.exists())
            assertTrue(sidecar.exists())
            assertTrue(nestedDir.isDirectory)
            assertEquals(0, CinemaLibraryManager.cleanupStalePartFiles(dir))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun supportsAll33ExtensionsAndPairsSubtitleSidecars() {
        assertEquals(33, CinemaLibraryManager.SUPPORTED_EXTENSIONS.size)
        for (ext in listOf("mk3d", "3g2", "3gpp", "divx", "xvid", "mts", "m2t", "vob", "m2v", "f4v", "asf", "ogg", "rm", "rmvb", "mxf", "dv", "insv", "360", "lrv")) {
            assertTrue("Missing extension $ext", ext in CinemaLibraryManager.SUPPORTED_EXTENSIONS)
        }
        val dir = Files.createTempDirectory("chaosvr-subs-test").toFile()
        try {
            val movie = File(dir, "dune.sbs.mkv").apply { writeBytes(ByteArray(128)) }
            val arSub = File(dir, "dune.ar.srt").apply { writeText("1\n00:00:01,000 --> 00:00:02,000\nمرحبا\n") }
            val enSub = File(dir, "dune.sbs.en.vtt").apply { writeText("WEBVTT\n\n00:00:01.000 --> 00:00:02.000\nHello\n") }
            File(dir, "other.en.srt").writeText("ignored")
            val scanned = CinemaLibraryManager.scanMoviesDir(dir)
            assertEquals(1, scanned.size)
            assertEquals(movie.name, scanned[0].videoFile.name)
            assertEquals(setOf(arSub.name, enSub.name), scanned[0].subtitleSidecars.map { it.name }.toSet())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun exact33ExtensionsAndNoSiblingSubtitlePrefixCollision() {
        val expected33 = setOf(
            "mp4", "m4v", "mkv", "mk3d", "webm", "mov",
            "3gp", "3g2", "3gpp",
            "avi", "divx", "xvid",
            "ts", "m2ts", "mts", "m2t", "vob", "mpg", "mpeg", "m2v",
            "flv", "f4v", "wmv", "asf",
            "ogv", "ogg",
            "rm", "rmvb",
            "mxf", "dv",
            "insv", "360", "lrv",
        )
        assertEquals(expected33, CinemaLibraryManager.SUPPORTED_EXTENSIONS)
        val dir = Files.createTempDirectory("chaosvr-sub-collision-test").toFile()
        try {
            val movie = File(dir, "dune.mkv").apply { writeBytes(ByteArray(128)) }
            val movie2 = File(dir, "dune.part2.mkv").apply { writeBytes(ByteArray(128)) }
            val duneSub = File(dir, "dune.ar.srt").apply { writeText("1\n00:00:01,000 --> 00:00:02,000\nمرحبا\n") }
            val part2Sub = File(dir, "dune.part2.en.srt").apply { writeText("1\n00:00:01,000 --> 00:00:02,000\nPart2\n") }
            val scanned = CinemaLibraryManager.scanMoviesDir(dir).associateBy { it.videoFile.name }
            assertEquals(2, scanned.size)
            assertEquals(setOf(duneSub.name), scanned[movie.name]!!.subtitleSidecars.map { it.name }.toSet())
            assertEquals(setOf(part2Sub.name), scanned[movie2.name]!!.subtitleSidecars.map { it.name }.toSet())
        } finally {
            dir.deleteRecursively()
        }
    }
}
