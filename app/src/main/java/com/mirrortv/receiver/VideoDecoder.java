package com.mirrortv.receiver;

import android.media.MediaCodec;
import android.media.MediaFormat;
import android.os.Build;
import android.util.Log;
import android.view.Surface;

import com.github.serezhka.airplay.protocol.mirror.H264SpsDimensions;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Decodes the Annex-B H.264 mirror stream straight onto a Surface with MediaCodec. */
final class VideoDecoder {

    interface Listener {
        void onFirstFrame();

        void onVideoSize(int width, int height);
    }

    private static final String TAG = "VideoDecoder";
    private static final String MIME = MediaFormat.MIMETYPE_VIDEO_AVC;

    private final LinkedBlockingQueue<byte[]> queue = new LinkedBlockingQueue<>();
    private final Listener listener;
    private final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();

    private volatile Surface surface;
    private volatile boolean running;
    private volatile boolean resetRequested;
    private Thread thread;

    private MediaCodec codec;
    private byte[] sps;
    private byte[] pps;
    private boolean gotFrame;
    private boolean waitingForKeyFrame = true;

    VideoDecoder(Listener listener) {
        this.listener = listener;
    }

    synchronized void setSurface(Surface surface) {
        this.surface = surface;
        resetRequested = true; // decoder must be re-created against the new surface
    }

    synchronized void start() {
        if (running) return;
        running = true;
        thread = new Thread(this::loop, "video-decoder");
        thread.setPriority(Thread.MAX_PRIORITY);
        thread.start();
    }

    synchronized void stop() {
        running = false;
        if (thread != null) {
            thread.interrupt();
            thread = null;
        }
        queue.clear();
    }

    void submit(byte[] annexB) {
        if (!running) return;
        // If the decoder falls far behind (should not happen), drop backlog until next IDR.
        if (queue.size() > 90) {
            queue.clear();
            waitingForKeyFrame = true;
        }
        queue.offer(annexB);
    }

    private void loop() {
        try {
            while (running) {
                byte[] data = queue.poll(5, TimeUnit.MILLISECONDS);
                if (resetRequested) {
                    resetRequested = false;
                    release();
                }
                if (data != null) {
                    handle(data);
                }
                drain();
            }
        } catch (InterruptedException ignored) {
        } catch (Exception e) {
            Log.e(TAG, "decoder loop failed", e);
        } finally {
            release();
            sps = null;
            pps = null;
        }
    }

    private void handle(byte[] data) {
        List<int[]> nals = splitNals(data);
        boolean config = false;
        boolean idr = false;
        byte[] newSps = null;
        byte[] newPps = null;
        for (int[] n : nals) {
            int type = data[n[0]] & 0x1F;
            if (type == 7) {
                newSps = Arrays.copyOfRange(data, n[0], n[1]);
                config = true;
            } else if (type == 8) {
                newPps = Arrays.copyOfRange(data, n[0], n[1]);
                config = true;
            } else if (type == 5) {
                idr = true;
            }
        }
        if (newSps != null && newPps != null) {
            if (codec == null || !Arrays.equals(newSps, sps) || !Arrays.equals(newPps, pps)) {
                sps = newSps;
                pps = newPps;
                release();
                configure();
            }
        }
        if (config && !idr) {
            return; // csd already handed over at configure time
        }
        if (codec == null) {
            if (sps != null && pps != null) configure();
            if (codec == null) return;
        }
        if (waitingForKeyFrame) {
            if (!idr) return;
            waitingForKeyFrame = false;
        }
        try {
            // Wait for the decoder rather than drop: a dropped P-frame means waiting for the
            // next IDR, and AirPlay senders send those rarely.
            int index = -1;
            long deadline = System.nanoTime() + 1_000_000_000L;
            while (running && codec != null && System.nanoTime() < deadline) {
                index = codec.dequeueInputBuffer(10_000);
                if (index >= 0) break;
                drain();
            }
            if (codec == null) return;
            if (index < 0) {
                Log.w(TAG, "no input buffer, dropping frame");
                waitingForKeyFrame = true;
                return;
            }
            ByteBuffer buf = codec.getInputBuffer(index);
            if (buf == null) return;
            buf.clear();
            if (data.length > buf.capacity()) {
                Log.w(TAG, "frame too large " + data.length);
                codec.queueInputBuffer(index, 0, 0, 0, 0);
                return;
            }
            buf.put(data);
            codec.queueInputBuffer(index, 0, data.length, System.nanoTime() / 1000, 0);
        } catch (IllegalStateException e) {
            Log.e(TAG, "queue failed, resetting", e);
            release();
        }
    }

    private void drain() {
        if (codec == null) return;
        try {
            while (true) {
                int index = codec.dequeueOutputBuffer(info, 0);
                if (index >= 0) {
                    codec.releaseOutputBuffer(index, true);
                    if (!gotFrame) {
                        gotFrame = true;
                        listener.onFirstFrame();
                    }
                } else if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    reportSize(codec.getOutputFormat());
                } else {
                    break;
                }
            }
        } catch (IllegalStateException e) {
            Log.e(TAG, "drain failed, resetting", e);
            release();
        }
    }

    private void configure() {
        Surface s = surface;
        if (s == null || !s.isValid() || sps == null || pps == null) return;
        int width = 1920;
        int height = 1080;
        var dims = H264SpsDimensions.parse(sps);
        if (dims.isPresent()) {
            width = dims.get().width();
            height = dims.get().height();
        }
        try {
            MediaFormat format = MediaFormat.createVideoFormat(MIME, width, height);
            format.setByteBuffer("csd-0", startCode(sps));
            format.setByteBuffer("csd-1", startCode(pps));
            format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, Math.max(2 * 1024 * 1024, width * height));
            format.setInteger(MediaFormat.KEY_PRIORITY, 0); // realtime
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1);
            }
            codec = MediaCodec.createDecoderByType(MIME);
            try {
                codec.configure(format, s, null, 0);
            } catch (Exception e) {
                // Some decoders reject the low-latency / priority keys.
                codec.release();
                format = MediaFormat.createVideoFormat(MIME, width, height);
                format.setByteBuffer("csd-0", startCode(sps));
                format.setByteBuffer("csd-1", startCode(pps));
                format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, Math.max(2 * 1024 * 1024, width * height));
                codec = MediaCodec.createDecoderByType(MIME);
                codec.configure(format, s, null, 0);
            }
            codec.setVideoScalingMode(MediaCodec.VIDEO_SCALING_MODE_SCALE_TO_FIT);
            codec.start();
            waitingForKeyFrame = true;
            Log.i(TAG, "decoder started " + width + "x" + height + " (" + codec.getName() + ")");
            listener.onVideoSize(width, height);
        } catch (Exception e) {
            Log.e(TAG, "configure failed", e);
            release();
        }
    }

    private void reportSize(MediaFormat f) {
        int w = f.getInteger(MediaFormat.KEY_WIDTH);
        int h = f.getInteger(MediaFormat.KEY_HEIGHT);
        if (f.containsKey("crop-right") && f.containsKey("crop-left")) {
            w = f.getInteger("crop-right") - f.getInteger("crop-left") + 1;
        }
        if (f.containsKey("crop-bottom") && f.containsKey("crop-top")) {
            h = f.getInteger("crop-bottom") - f.getInteger("crop-top") + 1;
        }
        listener.onVideoSize(w, h);
    }

    private void release() {
        if (codec != null) {
            try {
                codec.stop();
            } catch (Exception ignored) {
            }
            try {
                codec.release();
            } catch (Exception ignored) {
            }
            codec = null;
        }
        gotFrame = false;
        waitingForKeyFrame = true;
    }

    private static ByteBuffer startCode(byte[] nal) {
        ByteBuffer b = ByteBuffer.allocate(nal.length + 4);
        b.put(new byte[]{0, 0, 0, 1}).put(nal).flip();
        return b;
    }

    /** @return [start, end) of every NAL payload (without start code). */
    private static List<int[]> splitNals(byte[] d) {
        List<int[]> out = new ArrayList<>();
        int i = 0;
        int start = -1;
        while (i + 3 <= d.length) {
            boolean sc3 = d[i] == 0 && d[i + 1] == 0 && d[i + 2] == 1;
            boolean sc4 = i + 4 <= d.length && d[i] == 0 && d[i + 1] == 0 && d[i + 2] == 0 && d[i + 3] == 1;
            if (sc3 || sc4) {
                if (start >= 0) out.add(new int[]{start, i});
                i += sc4 ? 4 : 3;
                start = i;
            } else {
                i++;
            }
        }
        if (start >= 0 && start < d.length) out.add(new int[]{start, d.length});
        return out;
    }
}
