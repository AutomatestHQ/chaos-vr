// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import java.util.Locale

enum class ContainerFormat {
    UNKNOWN,
    MP4,
    MOV,
    THREE_GP,
    MKV,
    WEBM,
    AVI,
    MPEG_TS,
    MPEG_PS,
    FLV,
    ASF,
    OGG,
    REALMEDIA,
    MXF,
    INSV,
    CAM_360,
}

enum class StereoProjectionHint(val projectionTag: String) {
    MONO_2D("FLAT_2D"),
    SBS_LEFT_FIRST("FULL_SBS"),
    SBS_RIGHT_FIRST("FULL_SBS"),
    OU_LEFT_FIRST("FULL_OU"),
    OU_RIGHT_FIRST("FULL_OU"),
    CHECKERBOARD_RIGHT_FIRST("CHECKERBOARD"),
    CHECKERBOARD_LEFT_FIRST("CHECKERBOARD"),
    ROW_INTERLEAVED_RIGHT_FIRST("ROW_INTERLEAVED"),
    ROW_INTERLEAVED_LEFT_FIRST("ROW_INTERLEAVED"),
    COL_INTERLEAVED_RIGHT_FIRST("COL_INTERLEAVED"),
    COL_INTERLEAVED_LEFT_FIRST("COL_INTERLEAVED"),
    ANAGLYPH_CYAN_RED("ANAGLYPH_RC"),
    ANAGLYPH_GREEN_MAGENTA("ANAGLYPH_GM"),
    FRAME_PACKED_LEFT_FIRST("FRAME_PACKED"),
    FRAME_PACKED_RIGHT_FIRST("FRAME_PACKED"),
    VR360_MONO("VR360_MONO"),
    VR360_SBS("VR360_SBS"),
    VR360_OU("VR360_OU"),
    VR180_SBS("VR180_SBS"),
}

object UniversalMediaFormatRegistry {
    val VIDEO_EXTENSIONS: Set<String> = linkedSetOf(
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

    val SUBTITLE_EXTENSIONS: Set<String> = linkedSetOf(
        "srt", "ass", "ssa", "vtt", "sub", "idx",
    )

    private val EBML_MAGIC = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte())
    private val MPEG_PS_MAGIC = byteArrayOf(0x00, 0x00, 0x01, 0xBA.toByte())
    private val FLV_MAGIC = byteArrayOf(0x46, 0x4C, 0x56, 0x01)
    private val OGG_MAGIC = byteArrayOf(0x4F, 0x67, 0x67, 0x53)
    private val RMF_MAGIC = byteArrayOf(0x2E, 0x52, 0x4D, 0x46)
    private val ASF_GUID = byteArrayOf(
        0x30, 0x26, 0xB2.toByte(), 0x75,
        0x8E.toByte(), 0x66, 0xCF.toByte(), 0x11,
        0xA6.toByte(), 0xD9.toByte(), 0x00, 0xAA.toByte(),
        0x00, 0x62, 0xCE.toByte(), 0x6C,
    )
    private val MXF_PARTITION_PREFIX = byteArrayOf(
        0x06, 0x0E, 0x2B, 0x34, 0x02, 0x05, 0x01, 0x01, 0x0D, 0x01, 0x02,
    )
    private val FTYP_MAGIC = byteArrayOf('f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte())
    private val RIFF_MAGIC = byteArrayOf('R'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 'F'.code.toByte())
    private val AVI_MAGIC = byteArrayOf('A'.code.toByte(), 'V'.code.toByte(), 'I'.code.toByte(), ' '.code.toByte())

    private val HDR_TRANSFERS = setOf("smpte2084", "pq", "hdr10", "hdr10+", "arib-std-b67", "hlg")
    private val DOVI_CODEC_PREFIXES = listOf("dvhe", "dvh1", "dav1", "dva1", "dvav")

    private fun normalizeExtension(ext: String): String =
        ext.trim().removePrefix(".").lowercase(Locale.ROOT)

    fun isSupportedVideoExtension(ext: String): Boolean =
        normalizeExtension(ext) in VIDEO_EXTENSIONS

    fun isSupportedSubtitleExtension(ext: String): Boolean =
        normalizeExtension(ext) in SUBTITLE_EXTENSIONS

    fun buildDocumentPickerMimeTypes(): Array<String> = arrayOf(
        "video/*",
        "video/x-matroska",
        "application/x-matroska",
        "video/mp2t",
        "video/quicktime",
        "video/webm",
        "video/3gpp",
        "video/x-msvideo",
        "application/octet-stream",
    )

    fun sniffContainer(headerBytes: ByteArray): ContainerFormat {
        if (headerBytes.isEmpty()) return ContainerFormat.UNKNOWN

        if (startsWith(headerBytes, EBML_MAGIC)) {
            return sniffEbmlDocType(headerBytes)
        }
        if (headerBytes.size >= 12 && matchesAt(headerBytes, 4, FTYP_MAGIC)) {
            return sniffIsoBmffBrand(headerBytes)
        }
        if (headerBytes.size >= 12 && matchesAt(headerBytes, 0, RIFF_MAGIC) && matchesAt(headerBytes, 8, AVI_MAGIC)) {
            return ContainerFormat.AVI
        }
        if (startsWith(headerBytes, MPEG_PS_MAGIC)) return ContainerFormat.MPEG_PS
        if (startsWith(headerBytes, FLV_MAGIC)) return ContainerFormat.FLV
        if (startsWith(headerBytes, ASF_GUID)) return ContainerFormat.ASF
        if (startsWith(headerBytes, OGG_MAGIC)) return ContainerFormat.OGG
        if (startsWith(headerBytes, RMF_MAGIC)) return ContainerFormat.REALMEDIA
        if (startsWith(headerBytes, MXF_PARTITION_PREFIX)) return ContainerFormat.MXF

        if (headerBytes[0] == 0x47.toByte() && (headerBytes.size < 189 || headerBytes[188] == 0x47.toByte())) {
            return ContainerFormat.MPEG_TS
        }
        if (headerBytes.size >= 197 && headerBytes[4] == 0x47.toByte() && headerBytes[196] == 0x47.toByte()) {
            return ContainerFormat.MPEG_TS
        }

        return ContainerFormat.UNKNOWN
    }

    fun mapMatroskaStereoMode(stereoMode: Int): StereoProjectionHint = when (stereoMode) {
        0 -> StereoProjectionHint.MONO_2D
        1 -> StereoProjectionHint.SBS_LEFT_FIRST
        2 -> StereoProjectionHint.OU_RIGHT_FIRST
        3 -> StereoProjectionHint.OU_LEFT_FIRST
        4 -> StereoProjectionHint.CHECKERBOARD_RIGHT_FIRST
        5 -> StereoProjectionHint.CHECKERBOARD_LEFT_FIRST
        6 -> StereoProjectionHint.ROW_INTERLEAVED_RIGHT_FIRST
        7 -> StereoProjectionHint.ROW_INTERLEAVED_LEFT_FIRST
        8 -> StereoProjectionHint.COL_INTERLEAVED_RIGHT_FIRST
        9 -> StereoProjectionHint.COL_INTERLEAVED_LEFT_FIRST
        10 -> StereoProjectionHint.ANAGLYPH_CYAN_RED
        11 -> StereoProjectionHint.SBS_RIGHT_FIRST
        12 -> StereoProjectionHint.ANAGLYPH_GREEN_MAGENTA
        13 -> StereoProjectionHint.FRAME_PACKED_LEFT_FIRST
        14 -> StereoProjectionHint.FRAME_PACKED_RIGHT_FIRST
        else -> StereoProjectionHint.MONO_2D
    }

    fun mapMp4SpatialBoxes(st3dMode: Int?, sv3dProjection: String?): StereoProjectionHint {
        val proj = sv3dProjection?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val is180 = proj.contains("vr180") || proj.contains("half_equirect") || proj == "mshp"
        val is360 = !is180 && (
            proj.contains("equirect") || proj == "equi" || proj == "prhd" || proj.contains("sv3d")
        )
        return when {
            is180 && st3dMode == 2 -> StereoProjectionHint.VR180_SBS
            is360 && st3dMode == 1 -> StereoProjectionHint.VR360_OU
            is360 && st3dMode == 2 -> StereoProjectionHint.VR360_SBS
            is360 || is180 -> StereoProjectionHint.VR360_MONO
            st3dMode == 1 -> StereoProjectionHint.OU_LEFT_FIRST
            st3dMode == 2 -> StereoProjectionHint.SBS_LEFT_FIRST
            else -> StereoProjectionHint.MONO_2D
        }
    }

    fun normalizeRotationDeg(deg: Int): Int {
        val mod = ((deg % 360) + 360) % 360
        return (((mod + 45) / 90) * 90) % 360
    }

    fun effectiveDisplaySize(width: Int, height: Int, rotationDeg: Int): Pair<Int, Int> {
        if (width <= 0 || height <= 0) return 0 to 0
        return when (normalizeRotationDeg(rotationDeg)) {
            90, 270 -> height to width
            else -> width to height
        }
    }

    fun needsHdrToSdrToneMap(colorTransfer: String?, codec: String?): Boolean {
        val transfer = colorTransfer?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (transfer in HDR_TRANSFERS) return true
        val normCodec = codec?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (DOVI_CODEC_PREFIXES.any { normCodec.startsWith(it) }) return true
        return normCodec.contains("dolbyvision") || normCodec.contains("dolby_vision") || normCodec.contains("dovi")
    }

    private fun sniffEbmlDocType(headerBytes: ByteArray): ContainerFormat {
        val limit = minOf(headerBytes.size - 3, 64)
        for (i in 4 until limit) {
            if (headerBytes[i] == 0x42.toByte() && headerBytes[i + 1] == 0x82.toByte()) {
                val rawLen = headerBytes[i + 2].toInt() and 0x7F
                val start = i + 3
                val end = minOf(start + rawLen, headerBytes.size)
                if (end > start) {
                    val docType = headerBytes.copyOfRange(start, end)
                        .toString(Charsets.US_ASCII)
                        .lowercase(Locale.ROOT)
                    if (docType.startsWith("webm")) return ContainerFormat.WEBM
                    if (docType.startsWith("matroska")) return ContainerFormat.MKV
                }
                break
            }
        }
        return ContainerFormat.MKV
    }

    private fun sniffIsoBmffBrand(headerBytes: ByteArray): ContainerFormat {
        val boxSize = ((headerBytes[0].toInt() and 0xFF) shl 24) or
            ((headerBytes[1].toInt() and 0xFF) shl 16) or
            ((headerBytes[2].toInt() and 0xFF) shl 8) or
            (headerBytes[3].toInt() and 0xFF)
        val scanEnd = if (boxSize >= 12) minOf(boxSize, headerBytes.size, 64) else minOf(headerBytes.size, 64)

        val majorBrand = asciiAt(headerBytes, 8, 4).lowercase(Locale.ROOT)
        classifyBrand(majorBrand)?.let { return it }

        var offset = 16
        while (offset + 4 <= scanEnd) {
            val compat = asciiAt(headerBytes, offset, 4).lowercase(Locale.ROOT)
            classifyBrand(compat)?.let { return it }
            offset += 4
        }
        return ContainerFormat.MP4
    }

    private fun classifyBrand(brand: String): ContainerFormat? = when {
        brand == "insv" || brand == "in36" -> ContainerFormat.INSV
        brand == "360 " || brand == "gp36" || brand == "cam3" -> ContainerFormat.CAM_360
        brand == "qt  " -> ContainerFormat.MOV
        brand.startsWith("3gp") || brand.startsWith("3g2") -> ContainerFormat.THREE_GP
        else -> null
    }

    private fun asciiAt(bytes: ByteArray, offset: Int, len: Int): String =
        bytes.copyOfRange(offset, offset + len).toString(Charsets.US_ASCII)

    private fun startsWith(haystack: ByteArray, prefix: ByteArray): Boolean =
        matchesAt(haystack, 0, prefix)

    private fun matchesAt(haystack: ByteArray, offset: Int, needle: ByteArray): Boolean {
        if (offset < 0 || offset + needle.size > haystack.size) return false
        for (i in needle.indices) {
            if (haystack[offset + i] != needle[i]) return false
        }
        return true
    }
}
