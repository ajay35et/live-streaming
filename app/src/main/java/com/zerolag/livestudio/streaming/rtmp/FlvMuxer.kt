package com.zerolag.livestudio.streaming.rtmp

import java.io.ByteArrayOutputStream

class FlvMuxer {

    fun stripStartCode(data: ByteArray): ByteArray {
        var offset = 0
        if (data.size >= 4 && data[0] == 0.toByte() && data[1] == 0.toByte() && data[2] == 0.toByte() && data[3] == 1.toByte()) {
            offset = 4
        } else if (data.size >= 3 && data[0] == 0.toByte() && data[1] == 0.toByte() && data[2] == 1.toByte()) {
            offset = 3
        }
        return if (offset > 0) data.copyOfRange(offset, data.size) else data
    }

    fun createAvcSequenceHeader(rawSps: ByteArray, rawPps: ByteArray): ByteArray {
        val sps = stripStartCode(rawSps)
        val pps = stripStartCode(rawPps)

        val baos = ByteArrayOutputStream()
        baos.write(0x17) // Keyframe (1), AVC (7)
        baos.write(0x00) // AVC sequence header (0)
        baos.write(0x00) // Composition time (0, 0, 0)
        baos.write(0x00)
        baos.write(0x00)

        // AVCDecoderConfigurationRecord
        baos.write(0x01) // Configuration version
        baos.write(if (sps.size > 1) sps[1].toInt() else 0x42) // Profile Indication
        baos.write(if (sps.size > 2) sps[2].toInt() else 0x00) // Profile compatibility
        baos.write(if (sps.size > 3) sps[3].toInt() else 0x1F) // Level Indication
        baos.write(0xFF) // NALU size length - 1 (3 -> 4 bytes length)

        // SPS
        baos.write(0xE1) // Number of SPS = 1
        baos.write((sps.size shr 8) and 0xFF)
        baos.write(sps.size and 0xFF)
        baos.write(sps)

        // PPS
        baos.write(0x01) // Number of PPS = 1
        baos.write((pps.size shr 8) and 0xFF)
        baos.write(pps.size and 0xFF)
        baos.write(pps)

        return baos.toByteArray()
    }

    fun convertAnnexBToAvcc(annexB: ByteArray): ByteArray {
        val baos = ByteArrayOutputStream()
        var i = 0
        val len = annexB.size

        while (i < len) {
            // Find next start code offset
            if (i + 3 < len && annexB[i] == 0.toByte() && annexB[i + 1] == 0.toByte() && annexB[i + 2] == 0.toByte() && annexB[i + 3] == 1.toByte()) {
                i += 4
            } else if (i + 2 < len && annexB[i] == 0.toByte() && annexB[i + 1] == 0.toByte() && annexB[i + 2] == 1.toByte()) {
                i += 3
            }

            var naluEnd = len
            for (j in i until len - 2) {
                if (annexB[j] == 0.toByte() && annexB[j + 1] == 0.toByte()) {
                    if (annexB[j + 2] == 1.toByte() || (j + 3 < len && annexB[j + 2] == 0.toByte() && annexB[j + 3] == 1.toByte())) {
                        naluEnd = j
                        break
                    }
                }
            }

            val naluSize = naluEnd - i
            if (naluSize > 0) {
                baos.write((naluSize shr 24) and 0xFF)
                baos.write((naluSize shr 16) and 0xFF)
                baos.write((naluSize shr 8) and 0xFF)
                baos.write(naluSize and 0xFF)
                baos.write(annexB, i, naluSize)
            }

            i = naluEnd
        }

        return if (baos.size() > 0) baos.toByteArray() else annexB
    }

    fun createAvcNaluPacket(rawNalu: ByteArray, isKeyframe: Boolean, compositionTimeOffsetMs: Int = 0): ByteArray {
        val avccData = convertAnnexBToAvcc(rawNalu)
        val baos = ByteArrayOutputStream()
        val frameTypeAndCodec = if (isKeyframe) 0x17 else 0x27 // 1=Keyframe, 2=Interframe; 7=AVC
        baos.write(frameTypeAndCodec)
        baos.write(0x01) // AVC NALU

        // Composition time offset (3 bytes signed 24-bit integer)
        baos.write((compositionTimeOffsetMs shr 16) and 0xFF)
        baos.write((compositionTimeOffsetMs shr 8) and 0xFF)
        baos.write(compositionTimeOffsetMs and 0xFF)

        // AVCC NALU payload
        baos.write(avccData)

        return baos.toByteArray()
    }

    fun createAacAudioHeader(sampleRateHz: Int, channelCount: Int): ByteArray {
        val baos = ByteArrayOutputStream()
        baos.write(0xAF) // AAC, 44kHz, 16bit, Stereo
        baos.write(0x00) // AAC sequence header

        val profile = 2 // AAC LC
        val sampleRateIndex = getSampleRateIndex(sampleRateHz)
        val config1 = (profile shl 3) or (sampleRateIndex shr 1)
        val config2 = ((sampleRateIndex and 0x01) shl 7) or (channelCount shl 3)

        baos.write(config1)
        baos.write(config2)

        return baos.toByteArray()
    }

    fun createAacAudioPacket(aacData: ByteArray): ByteArray {
        val baos = ByteArrayOutputStream()
        baos.write(0xAF) // AAC, 44kHz, 16bit, Stereo
        baos.write(0x01) // AAC raw data
        baos.write(aacData)
        return baos.toByteArray()
    }

    private fun getSampleRateIndex(sampleRateHz: Int): Int {
        return when (sampleRateHz) {
            96000 -> 0
            88200 -> 1
            64000 -> 2
            48000 -> 3
            44100 -> 4
            32000 -> 5
            24000 -> 6
            22050 -> 7
            16000 -> 8
            12000 -> 9
            11025 -> 10
            8000 -> 11
            7350 -> 12
            else -> 4
        }
    }
}
