package com.vybe.music.data.audio

import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Pure-Kotlin, zero-dependency metadata & cover art embedder for offline downloaded audio files.
 * - For MP4/M4A containers: embeds `©nam` (title), `©ART` (artist), `©alb` (album), and `covr` (JPEG/PNG)
 *   inside `moov -> udta -> meta -> ilst`, shifting `stco` / `co64` chunk offsets whenever `moov` precedes `mdat`.
 * - For MP3 files: prepends/replaces an ID3v2.3 tag with `TIT2`, `TPE1`, `TALB`, and `APIC`.
 */
object AudioMetadataEmbedder {
    private const val TAG = "AudioMetadataEmbedder"

    fun embedMetadata(
        audioFile: File,
        title: String,
        artist: String,
        album: String,
        coverBytes: ByteArray?,
        mimeType: String = "audio/mp4"
    ): Boolean {
        if (!audioFile.exists() || audioFile.length() < 1024L) return false
        return try {
            val header = ByteArray(12)
            RandomAccessFile(audioFile, "r").use { raf ->
                if (raf.read(header) < 8) return false
            }
            val isMp4 = header.size >= 8 &&
                header[4] == 'f'.code.toByte() &&
                header[5] == 't'.code.toByte() &&
                header[6] == 'y'.code.toByte() &&
                header[7] == 'p'.code.toByte()

            if (isMp4) {
                embedIntoMp4(audioFile, title, artist, album, coverBytes)
            } else if (mimeType.contains("mpeg", ignoreCase = true) ||
                (header[0] == 'I'.code.toByte() && header[1] == 'D'.code.toByte() && header[2] == '3'.code.toByte()) ||
                (header[0] == 0xFF.toByte() && (header[1].toInt() and 0xE0) == 0xE0)
            ) {
                embedIntoMp3(audioFile, title, artist, album, coverBytes)
            } else {
                false
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to embed metadata into ${audioFile.name}: ${e.message}")
            false
        }
    }

    private data class Mp4Box(
        val type: String,
        val offset: Long,
        val size: Long,
        val headerSize: Int
    )

    private fun readTopLevelBoxes(bytes: ByteArray): List<Mp4Box> {
        val boxes = mutableListOf<Mp4Box>()
        var pos = 0L
        val len = bytes.size.toLong()
        while (pos + 8 <= len) {
            val size32 = readUInt32(bytes, pos.toInt())
            val type = String(bytes, pos.toInt() + 4, 4, Charsets.ISO_8859_1)
            var headerSize = 8
            val actualSize = when {
                size32 == 1L && pos + 16 <= len -> {
                    headerSize = 16
                    readUInt64(bytes, pos.toInt() + 8)
                }
                size32 == 0L -> len - pos
                else -> size32
            }
            if (actualSize < headerSize || pos + actualSize > len) break
            boxes.add(Mp4Box(type, pos, actualSize, headerSize))
            pos += actualSize
        }
        return boxes
    }

    private fun embedIntoMp4(
        file: File,
        title: String,
        artist: String,
        album: String,
        coverBytes: ByteArray?
    ): Boolean {
        val original = file.readBytes()
        val topBoxes = readTopLevelBoxes(original)
        val moovBox = topBoxes.firstOrNull { it.type == "moov" } ?: return false
        val mdatBox = topBoxes.firstOrNull { it.type == "mdat" } ?: return false

        val moovStart = moovBox.offset.toInt()
        val moovEnd = (moovBox.offset + moovBox.size).toInt()
        val moovPayload = original.copyOfRange(moovStart + moovBox.headerSize, moovEnd)

        // Filter out existing `udta` inside `moov` so we write a clean `udta -> meta -> ilst`
        val childBoxes = readTopLevelBoxes(moovPayload)
        val keptMoovChildren = ByteArrayOutputStream()
        for (child in childBoxes) {
            if (child.type != "udta") {
                keptMoovChildren.write(moovPayload, child.offset.toInt(), child.size.toInt())
            }
        }

        val udtaBoxBytes = buildUdtaBox(title, artist, album, coverBytes)
        keptMoovChildren.write(udtaBoxBytes)

        val newMoovPayload = keptMoovChildren.toByteArray()
        val newMoovBytes = wrapBox("moov", newMoovPayload)
        val delta = newMoovBytes.size - moovBox.size.toInt()

        // If `moov` appears before `mdat`, shift all `stco` / `co64` chunk offsets by `delta`
        if (moovBox.offset < mdatBox.offset && delta != 0) {
            shiftChunkOffsetsInMoov(newMoovBytes, 8, newMoovBytes.size, delta.toLong())
        }

        val tmpOut = File(file.parentFile, "${file.name}.tagtmp")
        tmpOut.outputStream().use { out ->
            out.write(original, 0, moovStart)
            out.write(newMoovBytes)
            if (moovEnd < original.size) {
                out.write(original, moovEnd, original.size - moovEnd)
            }
        }
        if (tmpOut.exists() && tmpOut.length() > 1024L) {
            if (!tmpOut.renameTo(file)) {
                tmpOut.copyTo(file, overwrite = true)
                tmpOut.delete()
            }
            return true
        }
        tmpOut.delete()
        return false
    }

    private fun shiftChunkOffsetsInMoov(buf: ByteArray, start: Int, end: Int, delta: Long) {
        var pos = start
        while (pos + 8 <= end) {
            val size = readUInt32(buf, pos).toInt()
            if (size < 8 || pos + size > end) break
            val type = String(buf, pos + 4, 4, Charsets.ISO_8859_1)
            when (type) {
                "trak", "mdia", "minf", "stbl" -> {
                    shiftChunkOffsetsInMoov(buf, pos + 8, pos + size, delta)
                }
                "stco" -> {
                    if (pos + 16 <= end) {
                        val count = readUInt32(buf, pos + 12).toInt()
                        var entryPos = pos + 16
                        for (i in 0 until count) {
                            if (entryPos + 4 > pos + size) break
                            val oldVal = readUInt32(buf, entryPos)
                            writeUInt32(buf, entryPos, oldVal + delta)
                            entryPos += 4
                        }
                    }
                }
                "co64" -> {
                    if (pos + 16 <= end) {
                        val count = readUInt32(buf, pos + 12).toInt()
                        var entryPos = pos + 16
                        for (i in 0 until count) {
                            if (entryPos + 8 > pos + size) break
                            val oldVal = readUInt64(buf, entryPos)
                            writeUInt64(buf, entryPos, oldVal + delta)
                            entryPos += 8
                        }
                    }
                }
            }
            pos += size
        }
    }

    private fun buildUdtaBox(title: String, artist: String, album: String, coverBytes: ByteArray?): ByteArray {
        val ilstContent = ByteArrayOutputStream()
        if (title.isNotBlank()) ilstContent.write(buildTextMetaItem("\u00A9nam", title))
        if (artist.isNotBlank()) ilstContent.write(buildTextMetaItem("\u00A9ART", artist))
        if (album.isNotBlank()) ilstContent.write(buildTextMetaItem("\u00A9alb", album))
        if (coverBytes != null && coverBytes.size > 128) {
            val isPng = coverBytes.size >= 4 &&
                coverBytes[0] == 0x89.toByte() &&
                coverBytes[1] == 'P'.code.toByte() &&
                coverBytes[2] == 'N'.code.toByte() &&
                coverBytes[3] == 'G'.code.toByte()
            val dataTypeFlag = if (isPng) 14 else 13 // 14 = PNG, 13 = JPEG
            ilstContent.write(buildDataMetaItem("covr", dataTypeFlag, coverBytes))
        }

        val hdlrPayload = ByteArrayOutputStream().apply {
            write(ByteArray(4)) // version + flags
            write(ByteArray(4)) // pre_defined
            write("mdir".toByteArray(Charsets.ISO_8859_1))
            write("appl".toByteArray(Charsets.ISO_8859_1))
            write(ByteArray(12)) // reserved
            write(byteArrayOf(0)) // null-terminated name
        }.toByteArray()

        val metaPayload = ByteArrayOutputStream().apply {
            write(ByteArray(4)) // FullBox version + flags
            write(wrapBox("hdlr", hdlrPayload))
            write(wrapBox("ilst", ilstContent.toByteArray()))
        }.toByteArray()

        return wrapBox("udta", wrapBox("meta", metaPayload))
    }

    private fun buildTextMetaItem(atomName: String, value: String): ByteArray {
        return buildDataMetaItem(atomName, 1, value.toByteArray(Charsets.UTF_8))
    }

    private fun buildDataMetaItem(atomName: String, typeIndicator: Int, payload: ByteArray): ByteArray {
        val dataPayload = ByteArrayOutputStream().apply {
            write(
                ByteBuffer.allocate(8)
                    .order(ByteOrder.BIG_ENDIAN)
                    .putInt(typeIndicator)
                    .putInt(0)
                    .array()
            )
            write(payload)
        }.toByteArray()
        return wrapBox(atomName, wrapBox("data", dataPayload))
    }

    private fun wrapBox(type: String, payload: ByteArray): ByteArray {
        val totalSize = 8 + payload.size
        return ByteBuffer.allocate(totalSize)
            .order(ByteOrder.BIG_ENDIAN)
            .putInt(totalSize)
            .put(type.toByteArray(Charsets.ISO_8859_1).copyOf(4))
            .put(payload)
            .array()
    }

    private fun embedIntoMp3(
        file: File,
        title: String,
        artist: String,
        album: String,
        coverBytes: ByteArray?
    ): Boolean {
        val original = file.readBytes()
        var audioStart = 0
        if (original.size >= 10 &&
            original[0] == 'I'.code.toByte() &&
            original[1] == 'D'.code.toByte() &&
            original[2] == '3'.code.toByte()
        ) {
            val tagSize = ((original[6].toInt() and 0x7F) shl 21) or
                ((original[7].toInt() and 0x7F) shl 14) or
                ((original[8].toInt() and 0x7F) shl 7) or
                (original[9].toInt() and 0x7F)
            audioStart = minOf(original.size, 10 + tagSize)
        }

        val frames = ByteArrayOutputStream()
        if (title.isNotBlank()) frames.write(buildId3TextFrame("TIT2", title))
        if (artist.isNotBlank()) frames.write(buildId3TextFrame("TPE1", artist))
        if (album.isNotBlank()) frames.write(buildId3TextFrame("TALB", album))
        if (coverBytes != null && coverBytes.size > 128) {
            val isPng = coverBytes.size >= 4 &&
                coverBytes[0] == 0x89.toByte() &&
                coverBytes[1] == 'P'.code.toByte()
            val mime = if (isPng) "image/png" else "image/jpeg"
            val apicPayload = ByteArrayOutputStream().apply {
                write(0) // ISO-8859-1 encoding
                write(mime.toByteArray(Charsets.ISO_8859_1))
                write(0) // null terminator
                write(3) // Cover (front)
                write(0) // empty description
                write(coverBytes)
            }.toByteArray()
            frames.write(buildId3Frame("APIC", apicPayload))
        }

        val frameBytes = frames.toByteArray()
        val syncSafeSize = encodeSyncSafeInt(frameBytes.size)
        val header = byteArrayOf(
            'I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(),
            3, 0, // ID3v2.3
            0,
            syncSafeSize[0], syncSafeSize[1], syncSafeSize[2], syncSafeSize[3]
        )

        val tmpOut = File(file.parentFile, "${file.name}.tagtmp")
        tmpOut.outputStream().use { out ->
            out.write(header)
            out.write(frameBytes)
            out.write(original, audioStart, original.size - audioStart)
        }
        if (tmpOut.exists() && tmpOut.length() > 1024L) {
            if (!tmpOut.renameTo(file)) {
                tmpOut.copyTo(file, overwrite = true)
                tmpOut.delete()
            }
            return true
        }
        tmpOut.delete()
        return false
    }

    private fun buildId3TextFrame(frameId: String, text: String): ByteArray {
        val textBytes = text.toByteArray(Charsets.UTF_8)
        val payload = ByteArray(1 + textBytes.size)
        payload[0] = 3 // UTF-8
        System.arraycopy(textBytes, 0, payload, 1, textBytes.size)
        return buildId3Frame(frameId, payload)
    }

    private fun buildId3Frame(frameId: String, payload: ByteArray): ByteArray {
        return ByteBuffer.allocate(10 + payload.size)
            .order(ByteOrder.BIG_ENDIAN)
            .put(frameId.toByteArray(Charsets.ISO_8859_1).copyOf(4))
            .putInt(payload.size)
            .putShort(0)
            .put(payload)
            .array()
    }

    private fun encodeSyncSafeInt(value: Int): ByteArray {
        return byteArrayOf(
            ((value ushr 21) and 0x7F).toByte(),
            ((value ushr 14) and 0x7F).toByte(),
            ((value ushr 7) and 0x7F).toByte(),
            (value and 0x7F).toByte()
        )
    }

    private fun readUInt32(buf: ByteArray, offset: Int): Long {
        return ((buf[offset].toLong() and 0xFF) shl 24) or
            ((buf[offset + 1].toLong() and 0xFF) shl 16) or
            ((buf[offset + 2].toLong() and 0xFF) shl 8) or
            (buf[offset + 3].toLong() and 0xFF)
    }

    private fun writeUInt32(buf: ByteArray, offset: Int, value: Long) {
        buf[offset] = ((value ushr 24) and 0xFF).toByte()
        buf[offset + 1] = ((value ushr 16) and 0xFF).toByte()
        buf[offset + 2] = ((value ushr 8) and 0xFF).toByte()
        buf[offset + 3] = (value and 0xFF).toByte()
    }

    private fun readUInt64(buf: ByteArray, offset: Int): Long {
        return ByteBuffer.wrap(buf, offset, 8).order(ByteOrder.BIG_ENDIAN).long
    }

    private fun writeUInt64(buf: ByteArray, offset: Int, value: Long) {
        ByteBuffer.wrap(buf, offset, 8).order(ByteOrder.BIG_ENDIAN).putLong(value)
    }
}
