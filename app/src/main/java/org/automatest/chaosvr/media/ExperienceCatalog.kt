// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

enum class ChaosPillar(val title: String) {
    LOOK("LOOK"),
    EXPERIENCE("EXPERIENCE"),
    CINEMA("CINEMA"),
    CONSOLE("CONSOLE"),
}

data class VrExperienceItem(
    val index: Int,
    val id: String,
    val title: String,
    val category: String,
    val tagline: String,
    val defaultStereoMode: CinemaStereoMode,
    val isBuiltInProcedural: Boolean = false,
)

/**
 * Curated 10-item VR Experience catalog: #1-#9 published YouTube VR experiences
 * (#1 = 01-hyper-rollercoaster / TJ5WOsZuwvQ) plus #10 built-in procedural 3D VR rollercoaster.
 * Any extra user-imported Companion rides are appended dynamically via [extraCompanionExperiences].
 */
object ExperienceCatalog {
    const val PROCEDURAL_COASTER_ID = "10-emerald-sky-coaster"
    const val PLAYER_360_WORLD_SLUG = "experience-360-player"

    val ALL_EXPERIENCES: List<VrExperienceItem> = listOf(
        VrExperienceItem(1, "01-hyper-rollercoaster", "Hyper VR Roller Coaster", "rollercoaster", "Giant drops & loops in 360° 3D", CinemaStereoMode.VR360_SBS),
        VrExperienceItem(2, "02-tropical-jungle-waterslide", "Tropical Jungle Waterslide", "jungle", "Splash down lush paradise slides", CinemaStereoMode.VR360_MONO),
        VrExperienceItem(3, "03-superhero-city-rescue", "Superhero City Rescue 360", "superhero", "Soar between towers on rescue duty", CinemaStereoMode.VR360_MONO),
        VrExperienceItem(4, "04-red-sea-marsa-alam-dive", "Marsa Alam Coral Reef 8K", "ocean", "Swim over bright Red Sea reefs", CinemaStereoMode.VR360_MONO),
        VrExperienceItem(5, "05-jurassic-dino-coaster", "Jurassic Dinosaur Coaster", "dino", "Speed past towering dinos", CinemaStereoMode.VR360_MONO),
        VrExperienceItem(6, "06-faster-than-light-space", "Faster-Than-Light Space Journey", "space", "Zoom past planets & galaxies", CinemaStereoMode.VR360_MONO),
        VrExperienceItem(7, "07-skydiving-cloud-flight", "3D Skydiving Flight", "flight", "Freefall through clouds in 3D", CinemaStereoMode.VR360_SBS),
        VrExperienceItem(8, "08-dragon-castle-flight", "Dragon Castle Flight VR180", "fantasy", "VR180 3D castle skies & dragons", CinemaStereoMode.VR180_SBS),
        VrExperienceItem(9, "09-giant-whale-encounter", "Giant Whale Encounter 3D", "ocean", "Face-to-face deep ocean wonder", CinemaStereoMode.VR360_SBS),
        VrExperienceItem(
            10,
            PROCEDURAL_COASTER_ID,
            "Emerald Sky Coaster",
            "rollercoaster",
            "Built-in 3D offline sky-island coaster",
            CinemaStereoMode.FLAT_2D,
            isBuiltInProcedural = true,
        ),
    )

    fun byId(id: String): VrExperienceItem =
        ALL_EXPERIENCES.firstOrNull { it.id == id } ?: ALL_EXPERIENCES.last()

    fun matchLocalFile(item: VrExperienceItem, localFiles: List<LocalMovieItem>): LocalMovieItem? {
        if (item.isBuiltInProcedural) return null
        val prefix = item.id.lowercase()
        val numPrefix = "%02d-".format(item.index)
        return localFiles.firstOrNull {
            val fname = it.videoFile.name.lowercase()
            fname.startsWith(prefix) || fname.startsWith(numPrefix)
        }
    }

    /**
     * Prefers an exact filename match verified against [expectedSizeBytes] before falling back
     * to a verified curated prefix match, preventing a lexicographically earlier truncated file
     * from shadowing a valid download.
     */
    fun matchLocalFileVerified(
        item: VrExperienceItem,
        localFiles: List<LocalMovieItem>,
        preferredFilename: String? = null,
        expectedSizeBytes: Long = 0L,
    ): LocalMovieItem? {
        if (item.isBuiltInProcedural) return null
        if (!preferredFilename.isNullOrBlank()) {
            val exact = localFiles.firstOrNull {
                it.videoFile.name.equals(preferredFilename, ignoreCase = true)
            }
            if (exact != null && DownloadProgressFormatter.isExistingFileReady(true, exact.sizeBytes, expectedSizeBytes)) {
                return exact
            }
        }
        val prefix = item.id.lowercase()
        val numPrefix = "%02d-".format(item.index)
        return localFiles.firstOrNull {
            val fname = it.videoFile.name.lowercase()
            (fname.startsWith(prefix) || fname.startsWith(numPrefix)) &&
                DownloadProgressFormatter.isExistingFileReady(true, it.sizeBytes, expectedSizeBytes)
        }
    }

    fun matchCompanionItem(item: VrExperienceItem, remoteItems: List<CompanionMediaItem>): CompanionMediaItem? {
        if (item.isBuiltInProcedural) return null
        val prefix = item.id.lowercase()
        val numPrefix = "%02d-".format(item.index)
        return remoteItems.firstOrNull {
            it.id.equals(item.id, ignoreCase = true) ||
                it.filename.lowercase().startsWith(prefix) ||
                it.filename.lowercase().startsWith(numPrefix)
        }
    }

    /**
     * Returns any Companion experiences beyond the curated #1-#9 YouTube set
     * so user-imported rides appear dynamically without hardcoding a 10th YouTube entry.
     */
    fun extraCompanionExperiences(remoteItems: List<CompanionMediaItem>): List<CompanionMediaItem> {
        val curatedItems = ALL_EXPERIENCES.filter { !it.isBuiltInProcedural }
        val matchedKeys = curatedItems.mapNotNull { exp ->
            matchCompanionItem(exp, remoteItems)?.let { it.filename.lowercase() }
        }.toSet()
        return remoteItems.filter { it.filename.lowercase() !in matchedKeys }
    }
}
