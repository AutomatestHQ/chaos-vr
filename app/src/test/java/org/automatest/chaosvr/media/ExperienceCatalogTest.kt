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
    fun catalogContainsTenCuratedRidesPlusBuiltInCoaster() {
        assertEquals(11, ExperienceCatalog.ALL_EXPERIENCES.size)
        val ids = ExperienceCatalog.ALL_EXPERIENCES.map { it.id }.toSet()
        assertEquals(11, ids.size)
        assertEquals("01-hyper-rollercoaster", ExperienceCatalog.ALL_EXPERIENCES[0].id)
        assertEquals(CinemaStereoMode.VR360_SBS, ExperienceCatalog.ALL_EXPERIENCES[0].defaultStereoMode)
        assertFalse(ExperienceCatalog.ALL_EXPERIENCES[0].isBuiltInProcedural)

        val builtIn = ExperienceCatalog.byId(ExperienceCatalog.PROCEDURAL_COASTER_ID)
        assertTrue(builtIn.isBuiltInProcedural)
        assertEquals(11, builtIn.index)
        // Unknown ID falls back safely to built-in coaster
        assertEquals(builtIn.id, ExperienceCatalog.byId("does-not-exist").id)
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
}
