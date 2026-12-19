package com.watchmemo.recorder;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;

/**
 * Encodes 16kHz 16-bit mono PCM directly into a standard .mp4 (AAC-LC) audio file
 * using Android's hardware MediaCodec + MediaMuxer.
 */
public class Mp4AudioWriter {

    public static final int SAMPLE_RATE = 16000;
    public static final int CHANNEL_COUNT = 1;
    public static final int BIT_RATE = 24000; // 24kbps: ~180KB/min, ~10.8MB/hour, crystal clear for speech/AI

    private final MediaCodec codec;
    private final MediaMuxer muxer;
    private final MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();
    private int trackIndex = -1;
    private boolean muxerStarted = false;
    private long totalSamplesWritten = 0;
    private long lastPtsUs = -1;
    private boolean closed = false;

    public Mp4AudioWriter(File outputFile) throws IOException {
        MediaFormat format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, CHANNEL_COUNT);
        format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
        format.setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE);
        format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384);

        codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        codec.start();

        muxer = new MediaMuxer(outputFile.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
    }

    public void writePcm(byte[] pcmBytes, int length) {
        if (closed || length <= 0) return;
        int offset = 0;
        while (offset < length) {
            int inputIndex = codec.dequeueInputBuffer(10000);
            if (inputIndex >= 0) {
                ByteBuffer inputBuffer = codec.getInputBuffer(inputIndex);
                if (inputBuffer != null) {
                    inputBuffer.clear();
                    int toWrite = Math.min(inputBuffer.remaining(), length - offset);
                    inputBuffer.put(pcmBytes, offset, toWrite);
                    long ptsUs = (totalSamplesWritten * 1_000_000L) / SAMPLE_RATE;
                    totalSamplesWritten += (toWrite / 2); // 16-bit mono = 2 bytes per sample
                    codec.queueInputBuffer(inputIndex, 0, toWrite, ptsUs, 0);
                    offset += toWrite;
                }
            }
            drainOutput(false);
        }
    }

    public void close() {
        if (closed) return;
        closed = true;
        try {
            int inputIndex = codec.dequeueInputBuffer(10000);
            if (inputIndex >= 0) {
                long ptsUs = (totalSamplesWritten * 1_000_000L) / SAMPLE_RATE;
                codec.queueInputBuffer(inputIndex, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
            }
            drainOutput(true);
        } catch (Exception ignored) {
        }
        try {
            codec.stop();
        } catch (Exception ignored) {
        }
        try {
            codec.release();
        } catch (Exception ignored) {
        }
        try {
            if (muxerStarted) {
                muxer.stop();
            }
        } catch (Exception ignored) {
        }
        try {
            muxer.release();
        } catch (Exception ignored) {
        }
    }

    private void drainOutput(boolean endOfStream) {
        int eosRetries = 0;
        while (true) {
            int outputIndex = codec.dequeueOutputBuffer(bufferInfo, endOfStream ? 10000 : 0);
            if (outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!endOfStream) break;
                eosRetries++;
                if (eosRetries >= 30) break;
            } else if (outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (!muxerStarted) {
                    MediaFormat newFormat = codec.getOutputFormat();
                    trackIndex = muxer.addTrack(newFormat);
                    muxer.start();
                    muxerStarted = true;
                }
            } else if (outputIndex >= 0) {
                eosRetries = 0;
                ByteBuffer encodedData = codec.getOutputBuffer(outputIndex);
                if (encodedData != null && bufferInfo.size > 0
                        && (bufferInfo.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0
                        && muxerStarted) {
                    if (bufferInfo.presentationTimeUs <= lastPtsUs) {
                        bufferInfo.presentationTimeUs = lastPtsUs + 1;
                    }
                    lastPtsUs = bufferInfo.presentationTimeUs;
                    encodedData.position(bufferInfo.offset);
                    encodedData.limit(bufferInfo.offset + bufferInfo.size);
                    muxer.writeSampleData(trackIndex, encodedData, bufferInfo);
                }
                codec.releaseOutputBuffer(outputIndex, false);
                if ((bufferInfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                    break;
                }
            }
        }
    }
}
