// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UniversalMediaFormatRegistryTest {
    @Test
    fun registersAll33VideoExtensionsAndSubtitleSidecars() {
        val expectedVideo = listOf(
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
        assertEquals(33, expectedVideo.size)
        assertEquals(33, UniversalMediaFormatRegistry.VIDEO_EXTENSIONS.size)
        for (ext in expectedVideo) {
            assertTrue("Missing video ext $ext", UniversalMediaFormatRegistry.isSupportedVideoExtension(ext))
            assertTrue("Missing dotted video ext .$ext", UniversalMediaFormatRegistry.isSupportedVideoExtension(".$ext"))
        }
        assertTrue(UniversalMediaFormatRegistry.isSupportedVideoExtension("MKV"))
        assertFalse(UniversalMediaFormatRegistry.isSupportedVideoExtension("exe"))

        for (ext in listOf("srt", "ass", "ssa", "vtt", "sub", "idx")) {
            assertTrue("Missing subtitle ext $ext", UniversalMediaFormatRegistry.isSupportedSubtitleExtension(".$ext"))
        }
        assertFalse(UniversalMediaFormatRegistry.isSupportedSubtitleExtension("txt"))
    }

    @Test
    fun sniffsAllSupportedContainerMagics() {
        val ebmlMkv = byteArrayOf(
            0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(),
            0x42, 0x82.toByte(), 0x88.toByte(),
        ) + "matroska".toByteArray(Charsets.US_ASCII)
        val ebmlWebm = byteArrayOf(
            0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(),
            0x42, 0x82.toByte(), 0x84.toByte(),
        ) + "webm".toByteArray(Charsets.US_ASCII)

        assertEquals(ContainerFormat.MKV, UniversalMediaFormatRegistry.sniffContainer(ebmlMkv))
        assertEquals(ContainerFormat.WEBM, UniversalMediaFormatRegistry.sniffContainer(ebmlWebm))
        assertEquals(ContainerFormat.MP4, UniversalMediaFormatRegistry.sniffContainer(ftypHeader("isom")))
        assertEquals(ContainerFormat.MOV, UniversalMediaFormatRegistry.sniffContainer(ftypHeader("qt  ")))
        assertEquals(ContainerFormat.THREE_GP, UniversalMediaFormatRegistry.sniffContainer(ftypHeader("3gp5")))
        assertEquals(ContainerFormat.INSV, UniversalMediaFormatRegistry.sniffContainer(ftypHeader("isom", "insv")))
        assertEquals(ContainerFormat.CAM_360, UniversalMediaFormatRegistry.sniffContainer(ftypHeader("mp42", "gp36")))

        val avi = "RIFF".toByteArray() + byteArrayOf(0, 0, 0, 0) + "AVI ".toByteArray()
        assertEquals(ContainerFormat.AVI, UniversalMediaFormatRegistry.sniffContainer(avi))

        val ts = ByteArray(192)
        ts[0] = 0x47
        ts[188] = 0x47
        assertEquals(ContainerFormat.MPEG_TS, UniversalMediaFormatRegistry.sniffContainer(ts))

        val m2ts = ByteArray(200)
        m2ts[4] = 0x47
        m2ts[196] = 0x47
        assertEquals(ContainerFormat.MPEG_TS, UniversalMediaFormatRegistry.sniffContainer(m2ts))

        assertEquals(
            ContainerFormat.MPEG_PS,
            UniversalMediaFormatRegistry.sniffContainer(byteArrayOf(0x00, 0x00, 0x01, 0xBA.toByte())),
        )
        assertEquals(
            ContainerFormat.FLV,
            UniversalMediaFormatRegistry.sniffContainer(byteArrayOf(0x46, 0x4C, 0x56, 0x01, 0x05)),
        )
        assertEquals(
            ContainerFormat.ASF,
            UniversalMediaFormatRegistry.sniffContainer(
                byteArrayOf(
                    0x30, 0x26, 0xB2.toByte(), 0x75,
                    0x8E.toByte(), 0x66, 0xCF.toByte(), 0x11,
                    0xA6.toByte(), 0xD9.toByte(), 0x00, 0xAA.toByte(),
                    0x00, 0x62, 0xCE.toByte(), 0x6C,
                ),
            ),
        )
        assertEquals(
            ContainerFormat.OGG,
            UniversalMediaFormatRegistry.sniffContainer("OggS\u0000\u0002".toByteArray(Charsets.ISO_8859_1)),
        )
        assertEquals(
            ContainerFormat.REALMEDIA,
            UniversalMediaFormatRegistry.sniffContainer(".RMF\u0000\u0000".toByteArray(Charsets.ISO_8859_1)),
        )
        assertEquals(
            ContainerFormat.MXF,
            UniversalMediaFormatRegistry.sniffContainer(
                byteArrayOf(0x06, 0x0E, 0x2B, 0x34, 0x02, 0x05, 0x01, 0x01, 0x0D, 0x01, 0x02, 0x01, 0x01, 0x02),
            ),
        )
        assertEquals(ContainerFormat.UNKNOWN, UniversalMediaFormatRegistry.sniffContainer(ByteArray(0)))
        assertEquals(ContainerFormat.UNKNOWN, UniversalMediaFormatRegistry.sniffContainer("nope".toByteArray()))
        assertEquals(ContainerFormat.UNKNOWN, UniversalMediaFormatRegistry.sniffContainer(byteArrayOf(0x47)))
        assertEquals(ContainerFormat.UNKNOWN, UniversalMediaFormatRegistry.sniffContainer("GIF89a".toByteArray(Charsets.US_ASCII)))
        assertEquals(ContainerFormat.UNKNOWN, UniversalMediaFormatRegistry.sniffContainer("GET / HTTP/1.1".toByteArray(Charsets.US_ASCII)))
        val shortTs = ByteArray(188)
        shortTs[0] = 0x47
        assertEquals(ContainerFormat.UNKNOWN, UniversalMediaFormatRegistry.sniffContainer(shortTs))
        val minTs = ByteArray(189)
        minTs[0] = 0x47
        minTs[188] = 0x47
        assertEquals(ContainerFormat.MPEG_TS, UniversalMediaFormatRegistry.sniffContainer(minTs))
    }

    @Test
    fun mapsMatroskaStereoModesAndMp4SpatialBoxes() {
        assertEquals(StereoProjectionHint.MONO_2D, UniversalMediaFormatRegistry.mapMatroskaStereoMode(0))
        assertEquals(StereoProjectionHint.SBS_LEFT_FIRST, UniversalMediaFormatRegistry.mapMatroskaStereoMode(1))
        assertEquals(StereoProjectionHint.OU_RIGHT_FIRST, UniversalMediaFormatRegistry.mapMatroskaStereoMode(2))
        assertEquals(StereoProjectionHint.OU_LEFT_FIRST, UniversalMediaFormatRegistry.mapMatroskaStereoMode(3))
        assertEquals(StereoProjectionHint.CHECKERBOARD_RIGHT_FIRST, UniversalMediaFormatRegistry.mapMatroskaStereoMode(4))
        assertEquals(StereoProjectionHint.CHECKERBOARD_LEFT_FIRST, UniversalMediaFormatRegistry.mapMatroskaStereoMode(5))
        assertEquals(StereoProjectionHint.ROW_INTERLEAVED_RIGHT_FIRST, UniversalMediaFormatRegistry.mapMatroskaStereoMode(6))
        assertEquals(StereoProjectionHint.ROW_INTERLEAVED_LEFT_FIRST, UniversalMediaFormatRegistry.mapMatroskaStereoMode(7))
        assertEquals(StereoProjectionHint.COL_INTERLEAVED_RIGHT_FIRST, UniversalMediaFormatRegistry.mapMatroskaStereoMode(8))
        assertEquals(StereoProjectionHint.COL_INTERLEAVED_LEFT_FIRST, UniversalMediaFormatRegistry.mapMatroskaStereoMode(9))
        assertEquals(StereoProjectionHint.ANAGLYPH_CYAN_RED, UniversalMediaFormatRegistry.mapMatroskaStereoMode(10))
        assertEquals(StereoProjectionHint.SBS_RIGHT_FIRST, UniversalMediaFormatRegistry.mapMatroskaStereoMode(11))
        assertEquals(StereoProjectionHint.ANAGLYPH_GREEN_MAGENTA, UniversalMediaFormatRegistry.mapMatroskaStereoMode(12))
        assertEquals(StereoProjectionHint.FRAME_PACKED_LEFT_FIRST, UniversalMediaFormatRegistry.mapMatroskaStereoMode(13))
        assertEquals(StereoProjectionHint.FRAME_PACKED_RIGHT_FIRST, UniversalMediaFormatRegistry.mapMatroskaStereoMode(14))
        assertEquals(StereoProjectionHint.MONO_2D, UniversalMediaFormatRegistry.mapMatroskaStereoMode(99))

        assertEquals(StereoProjectionHint.VR360_MONO, UniversalMediaFormatRegistry.mapMp4SpatialBoxes(0, "equirectangular"))
        assertEquals(StereoProjectionHint.VR360_OU, UniversalMediaFormatRegistry.mapMp4SpatialBoxes(1, "equirectangular"))
        assertEquals(StereoProjectionHint.VR360_SBS, UniversalMediaFormatRegistry.mapMp4SpatialBoxes(2, "equirectangular"))
        assertEquals(StereoProjectionHint.VR180_SBS, UniversalMediaFormatRegistry.mapMp4SpatialBoxes(2, "vr180"))
        assertEquals(StereoProjectionHint.SBS_LEFT_FIRST, UniversalMediaFormatRegistry.mapMp4SpatialBoxes(2, null))
        assertEquals(StereoProjectionHint.OU_LEFT_FIRST, UniversalMediaFormatRegistry.mapMp4SpatialBoxes(1, null))
    }

    @Test
    fun normalizesRotationSwapsDisplaySizeDetectsHdrAndBuildsMimeTypes() {
        assertEquals(0, UniversalMediaFormatRegistry.normalizeRotationDeg(0))
        assertEquals(90, UniversalMediaFormatRegistry.normalizeRotationDeg(90))
        assertEquals(270, UniversalMediaFormatRegistry.normalizeRotationDeg(-90))
        assertEquals(180, UniversalMediaFormatRegistry.normalizeRotationDeg(540))

        assertEquals(1920 to 1080, UniversalMediaFormatRegistry.effectiveDisplaySize(1920, 1080, 0))
        assertEquals(1080 to 1920, UniversalMediaFormatRegistry.effectiveDisplaySize(1920, 1080, 90))
        assertEquals(1080 to 1920, UniversalMediaFormatRegistry.effectiveDisplaySize(1920, 1080, 270))
        assertEquals(1920 to 1080, UniversalMediaFormatRegistry.effectiveDisplaySize(1920, 1080, 180))
        assertEquals(0 to 0, UniversalMediaFormatRegistry.effectiveDisplaySize(0, 1080, 90))

        assertTrue(UniversalMediaFormatRegistry.needsHdrToSdrToneMap("smpte2084", "hevc"))
        assertTrue(UniversalMediaFormatRegistry.needsHdrToSdrToneMap("arib-std-b67", "hevc"))
        assertTrue(UniversalMediaFormatRegistry.needsHdrToSdrToneMap("bt709", "dvhe.08.06"))
        assertTrue(UniversalMediaFormatRegistry.needsHdrToSdrToneMap(null, "dvh1"))
        assertTrue(UniversalMediaFormatRegistry.needsHdrToSdrToneMap(null, "dav1"))
        assertFalse(UniversalMediaFormatRegistry.needsHdrToSdrToneMap("bt709", "h264"))

        val mimes = UniversalMediaFormatRegistry.buildDocumentPickerMimeTypes().toSet()
        for (req in listOf("video/*", "video/x-matroska", "application/x-matroska", "application/octet-stream")) {
            assertTrue("Missing MIME $req", req in mimes)
        }
    }

    private fun ftypHeader(major: String, compat: String = "isom"): ByteArray {
        val boxLen = 20
        val out = ByteArray(boxLen)
        out[3] = boxLen.toByte()
        "ftyp".toByteArray(Charsets.US_ASCII).copyInto(out, 4)
        major.toByteArray(Charsets.US_ASCII).copyInto(out, 8)
        compat.toByteArray(Charsets.US_ASCII).copyInto(out, 16)
        return out
    }
}
