package com.mirrortv.receiver;

import android.util.Log;
import android.view.Surface;

import com.github.serezhka.airplay.protocol.media.AudioStreamInfo;
import com.github.serezhka.airplay.protocol.media.VideoStreamInfo;
import com.github.serezhka.airplay.server.AirPlayConfig;
import com.github.serezhka.airplay.server.AirPlayServer;
import com.github.serezhka.airplay.server.Playback;

/** Owns the AirPlay server and routes its stream callbacks to the decoders and the UI. */
final class AirPlayReceiver implements Playback, VideoDecoder.Listener {

    interface Listener {
        void onServerStarted();

        void onServerFailed(String message);

        void onConnecting();

        void onStreaming();

        void onVideoSize(int width, int height);

        void onIdle();
    }

    private static final String TAG = "AirPlayReceiver";

    private final Listener listener;
    private final VideoDecoder video = new VideoDecoder(this);
    private final AudioDecoder audio = new AudioDecoder();

    private AirPlayServer server;
    private volatile boolean videoActive;

    AirPlayReceiver(Listener listener) {
        this.listener = listener;
    }

    void setSurface(Surface surface) {
        video.setSurface(surface);
    }

    /** Starts (or restarts) the server. Blocking: call from a worker thread. */
    synchronized void start(String name, int width, int height, int fps) {
        stop();
        AirPlayConfig config = new AirPlayConfig();
        config.setServerName(name);
        config.setWidth(width);
        config.setHeight(height);
        config.setFps(fps);
        config.setHlsEnabled(false);
        config.setMdnsLoopback(false);
        config.setTrayEnabled(false);
        try {
            server = new AirPlayServer(config, this);
            server.start();
            Log.i(TAG, "AirPlay server '" + name + "' started " + width + "x" + height + "@" + fps);
            listener.onServerStarted();
        } catch (Throwable t) {
            Log.e(TAG, "server start failed", t);
            server = null;
            listener.onServerFailed(String.valueOf(t.getMessage()));
        }
    }

    synchronized void stop() {
        if (server != null) {
            try {
                server.stop();
            } catch (Throwable t) {
                Log.w(TAG, "server stop", t);
            }
            server = null;
        }
        video.stop();
        audio.stop();
        videoActive = false;
    }

    // ---- Playback ----

    @Override
    public void preparePresentation() {
        listener.onConnecting();
    }

    @Override
    public void onVideoFormat(VideoStreamInfo videoStreamInfo) {
        Log.i(TAG, "video format " + videoStreamInfo);
        videoActive = true;
        video.start();
        listener.onConnecting();
    }

    @Override
    public void onVideo(byte[] bytes) {
        video.submit(bytes);
    }

    @Override
    public void onVideoSrcDisconnect() {
        Log.i(TAG, "video disconnected");
        endVideo();
    }

    @Override
    public void onPresentationEnded() {
        Log.i(TAG, "presentation ended");
        endVideo();
        audio.stop();
    }

    private void endVideo() {
        videoActive = false;
        video.stop();
        listener.onIdle();
    }

    @Override
    public void onAudioFormat(AudioStreamInfo audioStreamInfo) {
        Log.i(TAG, "audio format " + audioStreamInfo.getCompressionType() + " " + audioStreamInfo.getAudioFormat());
        audio.start(audioStreamInfo);
    }

    @Override
    public void onAudio(byte[] bytes) {
        audio.submit(bytes, 0, bytes.length);
    }

    @Override
    public void onAudio(byte[] bytes, int offset, int length) {
        audio.submit(bytes, offset, length);
    }

    @Override
    public void onAudioSrcDisconnect() {
        audio.stop();
    }

    @Override
    public void onVolume(double volumeLinear) {
        audio.setVolume((float) Math.max(0, Math.min(1, volumeLinear)));
    }

    // ---- VideoDecoder.Listener ----

    @Override
    public void onFirstFrame() {
        if (videoActive) listener.onStreaming();
    }

    @Override
    public void onVideoSize(int width, int height) {
        listener.onVideoSize(width, height);
    }
}
