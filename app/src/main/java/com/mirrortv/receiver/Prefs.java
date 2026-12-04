package com.mirrortv.receiver;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import java.security.SecureRandom;

final class Prefs {
    static final String[] RESOLUTION_LABELS = {"Match TV (recommended)", "4K  ·  3840 × 2160", "1440p  ·  2560 × 1440", "1080p  ·  1920 × 1080", "720p  ·  1280 × 720"};
    static final int[][] RESOLUTIONS = {null, {3840, 2160}, {2560, 1440}, {1920, 1080}, {1280, 720}};
    static final String[] FPS_LABELS = {"60 fps (smooth)", "30 fps (saves bandwidth)"};
    static final int[] FPS = {60, 30};

    private final SharedPreferences sp;

    Prefs(Context c) {
        sp = c.getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    String name() {
        String model = Build.MODEL == null ? "" : Build.MODEL.trim();
        return sp.getString("name", model.isEmpty() ? "Android TV" : model);
    }

    void setName(String n) {
        sp.edit().putString("name", n).apply();
    }

    int resolutionIndex() {
        return sp.getInt("res", 0);
    }

    void setResolutionIndex(int i) {
        sp.edit().putInt("res", i).apply();
    }

    int fpsIndex() {
        return sp.getInt("fps", 0);
    }

    void setFpsIndex(int i) {
        sp.edit().putInt("fps", i).apply();
    }

    /** Random but stable locally-administered MAC used as the AirPlay device id. */
    String deviceId() {
        String id = sp.getString("deviceid", null);
        if (id == null) {
            byte[] b = new byte[6];
            new SecureRandom().nextBytes(b);
            b[0] = (byte) ((b[0] & 0xFC) | 0x02);
            StringBuilder s = new StringBuilder();
            for (int i = 0; i < 6; i++) s.append(String.format("%02X", b[i])).append(i < 5 ? ":" : "");
            id = s.toString();
            sp.edit().putString("deviceid", id).apply();
        }
        return id;
    }
}
