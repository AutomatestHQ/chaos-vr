// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

enum class OmniVrModality(
    val id: String,
    val projectionTag: String,
    val requiresCompanionPreconform: Boolean,
    val coppaZeroCamMicCompliant: Boolean = true,
) {
    IMAX_2D_AMBIENT("01_imax_2d_ambient", "FLAT_2D", false),
    SBS_3D_STEREO("02_sbs_3d_stereo", "FULL_SBS", false),
    OU_3D_STEREO("03_ou_3d_stereo", "FULL_OU", false),
    VR180_EQUIRECT_SBS("04_vr180_equirect_sbs", "VR180_SBS", false),
    VR180_FISHEYE_SBS("05_vr180_fisheye_sbs", "VR180_FISHEYE_SBS", true),
    VR360_EQUIRECT("06_vr360_equirect", "VR360_MONO", false),
    VR360_EAC_CUBEMAP("07_vr360_eac_cubemap", "VR360_EAC", true),
    MV_HEVC_SPATIAL_WINDOW("08_mv_hevc_spatial_window", "MV_HEVC_SPATIAL", true),
    RGBD_6DOF_DEPTH_CINEMA("09_rgbd_6dof_depth_cinema", "RGBD_6DOF_PARALLAX", true),
    OFFLINE_CAS_9_WORLDS("10_offline_cas_9_worlds", "PROCEDURAL_GLES32", false),
    PLANETARIUM_ISS_TOUR("11_planetarium_iss_tour", "VR360_PLANETARIUM", false),
    FOA_BINAURAL_HOTSPOT_SAFARI("12_foa_binaural_hotspot_safari", "VR360_FOA_TOUR", false),
    COMFORT_COCKPIT_COASTER("13_comfort_cockpit_coaster", "PROCEDURAL_COASTER", false),
    ROG_AND_CONSOLE_VR_STREAM("14_rog_and_console_vr_stream", "FULL_SBS", true),
    DAD_COPILOT_SPECTATOR_DIRECTOR("15_dad_copilot_spectator_director", "MONO_MIRROR_480P15", false),
}

data class VerifiedOpenSampleSpec(
    val rank: Int,
    val slug: String,
    val title: String,
    val modality: OmniVrModality,
    val creator: String,
    val spdxLicense: String,
    val sourceUrl: String,
    val stripLicensedAudioOnIngest: Boolean = false,
)

object VerifiedTop10OpenShowcase {
    val ITEMS: List<VerifiedOpenSampleSpec> = listOf(
        VerifiedOpenSampleSpec(1, "01-nasa-svs14576-black-hole-360", "NASA Beyond the Brink Black Hole 360", OmniVrModality.PLANETARIUM_ISS_TOUR, "NASA SVS #14576", "CC0-1.0", "https://science.nasa.gov/svs/nasa-black-hole-visualization-takes-viewers-beyond-the-brink/"),
        VerifiedOpenSampleSpec(2, "02-nasa-jpl-curiosity-gediz-360", "Curiosity Rover Gediz Vallis Mars 360", OmniVrModality.VR360_EQUIRECT, "NASA / JPL-Caltech", "CC0-1.0", "https://www.jpl.nasa.gov/videos/curiosity-rover-leaves-gediz-vallis-channel-360-view/"),
        VerifiedOpenSampleSpec(3, "03-noaa-florida-keys-coral-360", "NOAA Explore the Blue Coral Restoration 360", OmniVrModality.FOA_BINAURAL_HOTSPOT_SAFARI, "NOAA Sanctuaries", "CC0-1.0", "https://sanctuaries.noaa.gov/vr/florida-keys/coral-restoration/"),
        VerifiedOpenSampleSpec(4, "04-nasa-svs13733-bennu-tag-360", "NASA OSIRIS-REx Asteroid Bennu TAG 360 (Silent/CC0 Audio)", OmniVrModality.PLANETARIUM_ISS_TOUR, "NASA SVS #13733", "CC0-1.0", "https://science.nasa.gov/svs/sample-asteroid-bennu-in-360/", stripLicensedAudioOnIngest = true),
        VerifiedOpenSampleSpec(5, "05-esa-iss-columbus-360", "ESA ISS Columbus Science Lab 360", OmniVrModality.VR360_EAC_CUBEMAP, "European Space Agency", "CC-BY-SA-3.0-IGO", "https://www.youtube.com/watch?v=ZCLHDt4UQoI"),
        VerifiedOpenSampleSpec(6, "06-blender-spring-rgbd-6dof", "Spring (Blender Open Movie RGB-D 6DoF Cinema)", OmniVrModality.RGBD_6DOF_DEPTH_CINEMA, "Blender Studio", "CC-BY-4.0", "https://commons.wikimedia.org/wiki/Category:Blender_movies"),
        VerifiedOpenSampleSpec(7, "07-blender-wing-it-imax-2d", "Wing It! (Blender Open Movie Virtual IMAX)", OmniVrModality.IMAX_2D_AMBIENT, "Blender Studio", "CC-BY-4.0", "https://commons.wikimedia.org/wiki/Category:Blender_movies"),
        VerifiedOpenSampleSpec(8, "08-blender-big-buck-bunny-3d-sbs", "Big Buck Bunny Stereoscopic 3D Full-SBS", OmniVrModality.SBS_3D_STEREO, "Blender Foundation", "CC-BY-3.0", "https://commons.wikimedia.org/wiki/Category:Blender_movies"),
        VerifiedOpenSampleSpec(9, "09-blender-charge-contrast-ca", "Charge (Myopia & Lateral CA Calibration Cinema)", OmniVrModality.MV_HEVC_SPATIAL_WINDOW, "Blender Studio", "CC-BY-4.0", "https://commons.wikimedia.org/wiki/Category:Blender_movies"),
        VerifiedOpenSampleSpec(10, "10-emerald-sky-coaster-and-planetarium", "Built-In Emerald Sky Coaster & Comfort Cockpit", OmniVrModality.COMFORT_COCKPIT_COASTER, "Chaos VR Built-In", "CC0-1.0", "chaosvr://builtin/10-emerald-sky-coaster"),
    )
}
