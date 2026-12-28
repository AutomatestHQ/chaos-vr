// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ExperienceCatalogTest {
    @Test
    fun catalogContainsNineYoutubeRidesPlusBuiltInCoasterAndDynamicExtras() {
        assertEquals(10, ExperienceCatalog.ALL_EXPERIENCES.size)
        val ids = ExperienceCatalog.ALL_EXPERIENCES.map { it.id }.toSet()
        assertEquals(10, ids.size)
        assertEquals("01-hyper-rollercoaster", ExperienceCatalog.ALL_EXPERIENCES[0].id)
        assertEquals(CinemaStereoMode.VR360_SBS, ExperienceCatalog.ALL_EXPERIENCES[0].defaultStereoMode)
        assertFalse(ExperienceCatalog.ALL_EXPERIENCES[0].isBuiltInProcedural)
        assertEquals("09-giant-whale-encounter", ExperienceCatalog.ALL_EXPERIENCES[8].id)

        val builtIn = ExperienceCatalog.byId(ExperienceCatalog.PROCEDURAL_COASTER_ID)
        assertEquals("10-emerald-sky-coaster", builtIn.id)
        assertTrue(builtIn.isBuiltInProcedural)
        assertEquals(10, builtIn.index)
        // Unknown ID falls back safely to built-in coaster
        assertEquals(builtIn.id, ExperienceCatalog.byId("does-not-exist").id)

        val curatedRemote = CompanionMediaItem(
            id = "01-hyper-rollercoaster",
            filename = "01-hyper-rollercoaster.360-sbs.mp4",
            title = "Hyper VR Roller Coaster",
            kind = "experiences",
            extension = "mp4",
            sizeBytes = 1024L,
            stereoMode = CinemaStereoMode.VR360_SBS,
            enhanced = true,
            audioChannels = 2,
            streamPath = "/api/v1/media/experiences/01-hyper-rollercoaster.360-sbs.mp4",
            downloadPath = "/api/v1/media/experiences/01-hyper-rollercoaster.360-sbs.mp4",
            sha256 = "",
            thumbPath = "/api/v1/thumb/experiences/01-hyper-rollercoaster.360-sbs.mp4",
        )
        val customRemote = curatedRemote.copy(
            id = "custom-mars-rover",
            filename = "custom-mars-rover.360.mp4",
            title = "Mars Rover Tour",
            stereoMode = CinemaStereoMode.VR360_MONO,
            streamPath = "/api/v1/media/experiences/custom-mars-rover.360.mp4",
            downloadPath = "/api/v1/media/experiences/custom-mars-rover.360.mp4",
            thumbPath = "/api/v1/thumb/experiences/custom-mars-rover.360.mp4",
        )
        val extras = ExperienceCatalog.extraCompanionExperiences(listOf(curatedRemote, customRemote))
        assertEquals(listOf("custom-mars-rover"), extras.map { it.id })
    }

    @Test
    fun matchesLocalAndRemoteExperiencesByPrefixOrId() {
        val coaster = ExperienceCatalog.ALL_EXPERIENCES[0]
        val local = LocalMovieItem(
            title = "Hyper Coaster",
            videoFile = File("/tmp/01-hyper-rollercoaster.360-sbs.mp4"),
            sidecarFile = null,
            detectedStereoMode = CinemaStereoMode.VR360_SBS,
            sizeBytes = 1024L,
        )
        val remote = CompanionMediaItem(
            id = "01-hyper-rollercoaster",
            filename = "01-hyper-rollercoaster.360-sbs.mp4",
            title = "Hyper VR Roller Coaster",
            kind = "experiences",
            extension = "mp4",
            sizeBytes = 1024L,
            stereoMode = CinemaStereoMode.VR360_SBS,
            enhanced = true,
            audioChannels = 2,
            streamPath = "/api/v1/media/experiences/01-hyper-rollercoaster.360-sbs.mp4",
            downloadPath = "/api/v1/media/experiences/01-hyper-rollercoaster.360-sbs.mp4",
            sha256 = "",
        )
        assertNotNull(ExperienceCatalog.matchLocalFile(coaster, listOf(local)))
        assertNotNull(ExperienceCatalog.matchCompanionItem(coaster, listOf(remote)))
        assertNull(ExperienceCatalog.matchLocalFile(ExperienceCatalog.ALL_EXPERIENCES.last(), listOf(local)))
        assertNull(ExperienceCatalog.matchCompanionItem(ExperienceCatalog.ALL_EXPERIENCES.last(), listOf(remote)))
    }

    @Test
    fun matchLocalFileVerifiedPrefersExactValidFileOverEarlierTruncatedPrefix() {
        val coaster = ExperienceCatalog.ALL_EXPERIENCES[0]
        val truncatedEarlier = LocalMovieItem(
            title = "Old Coaster",
            videoFile = File("/tmp/01-aaa-old.mp4"),
            sidecarFile = null,
            detectedStereoMode = CinemaStereoMode.VR360_SBS,
            sizeBytes = 100L,
        )
        val validExact = LocalMovieItem(
            title = "Hyper Coaster",
            videoFile = File("/tmp/01-hyper-rollercoaster.mp4"),
            sidecarFile = null,
            detectedStereoMode = CinemaStereoMode.VR360_SBS,
            sizeBytes = 1024L,
        )
        // Alphabetically sorted list places truncated 01-aaa-old.mp4 first
        val matched = ExperienceCatalog.matchLocalFileVerified(
            coaster,
            listOf(truncatedEarlier, validExact),
            preferredFilename = "01-hyper-rollercoaster.mp4",
            expectedSizeBytes = 1024L,
        )
        assertEquals(validExact.videoFile.name, matched?.videoFile?.name)

        // Even without preferredFilename, prefix fallback skips truncated file
        val prefixMatched = ExperienceCatalog.matchLocalFileVerified(
            coaster,
            listOf(truncatedEarlier, validExact),
            expectedSizeBytes = 1024L,
        )
        assertEquals(validExact.videoFile.name, prefixMatched?.videoFile?.name)

        // Only truncated file -> returns null (must re-download)
        assertNull(
            ExperienceCatalog.matchLocalFileVerified(
                coaster,
                listOf(truncatedEarlier),
                preferredFilename = "01-hyper-rollercoaster.mp4",
                expectedSizeBytes = 1024L,
            ),
        )
    }
}
