package com.mirrortv.receiver;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.util.Log;

import com.github.serezhka.airplay.protocol.media.AudioStreamInfo;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Decodes AirPlay audio (AAC-ELD for mirroring, AAC-LC / ALAC / PCM for music) into an AudioTrack. */
final class AudioDecoder {

    private static final String TAG = "AudioDecoder";

    private final LinkedBlockingQueue<byte[]> queue = new LinkedBlockingQueue<>();
    private final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();

    private volatile boolean running;
    private volatile float volume = 1f;
    private Thread thread;

    private AudioStreamInfo streamInfo;
    private MediaCodec codec;
    private AudioTrack track;
    private int sampleRate = 44100;
    private int channels = 2;
    private byte[] pcm = new byte[0];

    synchronized void start(AudioStreamInfo info) {
        stop();
        streamInfo = info;
        running = true;
        thread = new Thread(this::loop, "audio-decoder");
        thread.setPriority(Thread.MAX_PRIORITY);
        thread.start();
    }

    synchronized void stop() {
        running = false;
        if (thread != null) {
            thread.interrupt();
            try {
                thread.join(500);
            } catch (InterruptedException ignored) {
            }
            thread = null;
        }
        queue.clear();
    }

    void submit(byte[] data, int offset, int length) {
        if (!running || length <= 0) return;
        if (queue.size() > 200) queue.poll(); // never build up latency
        byte[] copy = new byte[length];
        System.arraycopy(data, offset, copy, 0, length);
        queue.offer(copy);
    }

    void setVolume(float v) {
        volume = v;
        AudioTrack t = track;
        if (t != null) t.setVolume(v);
    }

    private void loop() {
        try {
            setup();
            while (running) {
                byte[] data = queue.poll(20, TimeUnit.MILLISECONDS);
                if (data == null) continue;
                if (codec == null) {
                    writePcmBigEndian(data);
                    continue;
                }
                int index = codec.dequeueInputBuffer(10_000);
                if (index >= 0) {
                    ByteBuffer in = codec.getInputBuffer(index);
                    if (in != null && data.length <= in.capacity()) {
                        in.clear();
                        in.put(data);
                        codec.queueInputBuffer(index, 0, data.length, 0, 0);
                    } else {
                        codec.queueInputBuffer(index, 0, 0, 0, 0);
                    }
                }
                drain();
            }
        } catch (InterruptedException ignored) {
        } catch (Exception e) {
            Log.e(TAG, "audio loop failed", e);
        } finally {
            release();
        }
    }

    private void setup() throws Exception {
        AudioStreamInfo.AudioFormat af = streamInfo.getAudioFormat();
        String name = af != null ? af.name() : "";
        sampleRate = name.contains("48000") ? 48000 : name.contains("24000") ? 24000
                : name.contains("16000") ? 16000 : 44100;
        channels = name.endsWith("_1") ? 1 : 2;
        int spf = streamInfo.getSamplesPerFrame() > 0 ? streamInfo.getSamplesPerFrame() : 352;

        MediaFormat format;
        switch (streamInfo.getCompressionType()) {
            case AAC_ELD: {
                format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels);
                format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectELD);
                format.setByteBuffer("csd-0", ByteBuffer.wrap(eldConfig(sampleRate, channels)));
                break;
            }
            case AAC: {
                format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels);
                format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
                int idx = sampleRate == 48000 ? 3 : 4;
                format.setByteBuffer("csd-0", ByteBuffer.wrap(new byte[]{
                        (byte) ((2 << 3) | (idx >> 1)), (byte) (((idx & 1) << 7) | (channels << 3))}));
                break;
            }
            case ALAC: {
                format = MediaFormat.createAudioFormat("audio/alac", sampleRate, channels);
                format.setByteBuffer("csd-0", ByteBuffer.wrap(alacCookie(spf, name.contains("_24_") ? 24 : 16)));
                break;
            }
            case LPCM:
                format = null;
                break;
            default:
                Log.w(TAG, "unsupported audio " + streamInfo.getCompressionType());
                running = false;
                return;
        }
        if (format != null) {
            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME));
            codec.configure(format, null, null, 0);
            codec.start();
        }
        createTrack(sampleRate, channels);
        Log.i(TAG, "audio started " + streamInfo.getCompressionType() + " " + sampleRate + "Hz x" + channels);
    }

    private void drain() {
        while (true) {
            int index = codec.dequeueOutputBuffer(info, 0);
            if (index >= 0) {
                ByteBuffer out = codec.getOutputBuffer(index);
                if (out != null && info.size > 0) {
                    if (pcm.length < info.size) pcm = new byte[info.size];
                    out.position(info.offset);
                    out.get(pcm, 0, info.size);
                    track.write(pcm, 0, info.size);
                }
                codec.releaseOutputBuffer(index, false);
            } else if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                MediaFormat f = codec.getOutputFormat();
                int sr = f.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                int ch = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                if (sr != sampleRate || ch != channels) {
                    sampleRate = sr;
                    channels = ch;
                    createTrack(sr, ch);
                }
            } else {
                break;
            }
        }
    }

    private void writePcmBigEndian(byte[] data) {
        // RAOP LPCM is 16-bit big endian; AudioTrack wants little endian.
        for (int i = 0; i + 1 < data.length; i += 2) {
            byte t = data[i];
            data[i] = data[i + 1];
            data[i + 1] = t;
        }
        track.write(data, 0, data.length - (data.length & 1));
    }

    private void createTrack(int sr, int ch) {
        if (track != null) {
            track.release();
        }
        int mask = ch == 1 ? AudioFormat.CHANNEL_OUT_MONO : AudioFormat.CHANNEL_OUT_STEREO;
        int min = AudioTrack.getMinBufferSize(sr, mask, AudioFormat.ENCODING_PCM_16BIT);
        track = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                        .build())
                .setAudioFormat(new AudioFormat.Builder()
                        .setSampleRate(sr)
                        .setChannelMask(mask)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build())
                .setBufferSizeInBytes(Math.max(min * 2, sr * ch * 2 / 5))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build();
        track.setVolume(volume);
        track.play();
    }

    private void release() {
        if (codec != null) {
            try {
                codec.stop();
            } catch (Exception ignored) {
            }
            codec.release();
            codec = null;
        }
        if (track != null) {
            try {
                track.pause();
                track.flush();
            } catch (Exception ignored) {
            }
            track.release();
            track = null;
        }
    }

    /** AudioSpecificConfig for AAC-ELD, 480 samples per frame (what AirPlay mirroring sends). */
    static byte[] eldConfig(int sampleRate, int channels) {
        int idx = sampleRate == 48000 ? 3 : sampleRate == 24000 ? 6 : sampleRate == 16000 ? 8 : 4;
        // 5 bits escape(31) + 6 bits (39-32) + 4 bits sr idx + 4 bits channels + ELDSpecificConfig
        long bits = 0;
        int n = 0;
        bits = (bits << 5) | 31; n += 5;
        bits = (bits << 6) | 7; n += 6;
        bits = (bits << 4) | idx; n += 4;
        bits = (bits << 4) | channels; n += 4;
        bits = (bits << 1) | 1; n += 1;   // frameLengthFlag: 480
        bits = (bits << 3); n += 3;       // resilience flags
        bits = (bits << 1); n += 1;       // ldSbrPresentFlag
        bits = (bits << 4); n += 4;       // ELDEXT_TERM
        int bytes = (n + 7) / 8;
        bits <<= (bytes * 8 - n);
        byte[] out = new byte[bytes];
        for (int i = bytes - 1; i >= 0; i--) {
            out[i] = (byte) (bits & 0xFF);
            bits >>= 8;
        }
        return out;
    }

    /** ALACSpecificConfig ("magic cookie") for the standard AirPlay ALAC stream. */
    static byte[] alacCookie(int frameLength, int bitDepth) {
        ByteBuffer b = ByteBuffer.allocate(24).order(ByteOrder.BIG_ENDIAN);
        b.putInt(frameLength);
        b.put((byte) 0);          // compatible version
        b.put((byte) bitDepth);
        b.put((byte) 40);         // pb
        b.put((byte) 10);         // mb
        b.put((byte) 14);         // kb
        b.put((byte) 2);          // channels
        b.putShort((short) 255);  // max run
        b.putInt(0);              // max frame bytes
        b.putInt(0);              // avg bitrate
        b.putInt(44100);          // sample rate
        return b.array();
    }
}
