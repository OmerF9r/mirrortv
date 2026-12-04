package com.mirrortv.receiver;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Point;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Display;
import android.view.KeyEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Collections;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity implements AirPlayReceiver.Listener {

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();

    private Prefs prefs;
    private AirPlayReceiver receiver;
    private WifiManager.MulticastLock multicastLock;
    private ConnectivityManager connectivity;
    private String advertisedIp;
    private final Runnable restartForNetwork = this::onNetworkChanged;
    private final ConnectivityManager.NetworkCallback networkCallback = new ConnectivityManager.NetworkCallback() {
        @Override
        public void onAvailable(Network network) {
            scheduleNetworkCheck();
        }

        @Override
        public void onLinkPropertiesChanged(Network network, LinkProperties lp) {
            scheduleNetworkCheck();
        }

        @Override
        public void onLost(Network network) {
            scheduleNetworkCheck();
        }
    };

    private SurfaceView surfaceView;
    private View idleView;
    private View pulse;
    private TextView statusText;
    private TextView statusDot;
    private TextView deviceName;
    private TextView stepName;
    private TextView infoText;
    private TextView toast;

    private int videoW = 16;
    private int videoH = 9;
    private boolean streaming;
    private long lastBack;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_main);
        hideSystemUi();

        prefs = new Prefs(this);
        System.setProperty("airplay.deviceid", prefs.deviceId());

        surfaceView = findViewById(R.id.video);
        idleView = findViewById(R.id.idle);
        pulse = findViewById(R.id.pulse);
        statusText = findViewById(R.id.status);
        statusDot = findViewById(R.id.status_dot);
        deviceName = findViewById(R.id.device_name);
        stepName = findViewById(R.id.step3_text);
        infoText = findViewById(R.id.info);
        toast = findViewById(R.id.toast);
        findViewById(R.id.settings).setOnClickListener(v -> showSettings());
        findViewById(R.id.settings).requestFocus();

        receiver = new AirPlayReceiver(this);
        surfaceView.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override
            public void surfaceCreated(SurfaceHolder holder) {
                receiver.setSurface(holder.getSurface());
            }

            @Override
            public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
            }

            @Override
            public void surfaceDestroyed(SurfaceHolder holder) {
                receiver.setSurface(null);
            }
        });
        findViewById(R.id.root).addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l != or - ol || b - t != ob - ot) fitVideo();
        });

        WifiManager wifi = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        multicastLock = wifi.createMulticastLock("airplay-mdns");
        multicastLock.setReferenceCounted(false);
        multicastLock.acquire();

        startPulse();
        refreshLabels();
        startServer();

        // mDNS is bound to the addresses present at start: re-advertise when Wi-Fi/Ethernet
        // comes up later (TV booted before the router) or the IP changes.
        connectivity = getSystemService(ConnectivityManager.class);
        connectivity.registerDefaultNetworkCallback(networkCallback);
    }

    private void scheduleNetworkCheck() {
        ui.removeCallbacks(restartForNetwork);
        ui.postDelayed(restartForNetwork, 2000);
    }

    private void onNetworkChanged() {
        String ip = localIp();
        if (!ip.equals(advertisedIp)) {
            startServer();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        ui.removeCallbacks(restartForNetwork);
        try {
            connectivity.unregisterNetworkCallback(networkCallback);
        } catch (Exception ignored) {
        }
        worker.execute(receiver::stop);
        worker.shutdown();
        if (multicastLock != null && multicastLock.isHeld()) multicastLock.release();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemUi();
    }

    private void hideSystemUi() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    // ---------------------------------------------------------------- server

    private int[] resolution() {
        int[] r = Prefs.RESOLUTIONS[prefs.resolutionIndex()];
        if (r != null) return r;
        Display d = getWindowManager().getDefaultDisplay();
        Display.Mode mode = d.getMode();
        int w = Math.max(mode.getPhysicalWidth(), mode.getPhysicalHeight());
        int h = Math.min(mode.getPhysicalWidth(), mode.getPhysicalHeight());
        if (w <= 0 || h <= 0) {
            Point p = new Point();
            d.getRealSize(p);
            w = Math.max(p.x, p.y);
            h = Math.min(p.x, p.y);
        }
        if (w > 3840) {
            h = h * 3840 / w;
            w = 3840;
        }
        return new int[]{Math.max(w, 1280), Math.max(h, 720)};
    }

    private void startServer() {
        setStatus(getString(R.string.status_starting), R.color.amber);
        int[] r = resolution();
        int fps = Prefs.FPS[prefs.fpsIndex()];
        String name = prefs.name();
        advertisedIp = localIp();
        infoText.setText(getString(R.string.info_format, advertisedIp, r[0], r[1], fps));
        worker.execute(() -> receiver.start(name, r[0], r[1], fps));
    }

    @Override
    public void onServerStarted() {
        ui.post(() -> setStatus(getString(R.string.status_ready), R.color.green));
    }

    @Override
    public void onServerFailed(String message) {
        ui.post(() -> setStatus(getString(R.string.status_failed, message), R.color.red));
    }

    @Override
    public void onConnecting() {
        ui.post(() -> {
            if (!streaming) {
                setStatus(getString(R.string.status_connecting), R.color.amber);
                showToast(getString(R.string.status_connecting));
            }
        });
    }

    @Override
    public void onStreaming() {
        ui.post(() -> {
            streaming = true;
            toast.animate().alpha(0f).setDuration(300).start();
            idleView.animate().alpha(0f).setDuration(350)
                    .withEndAction(() -> idleView.setVisibility(View.GONE)).start();
        });
    }

    @Override
    public void onVideoSize(int width, int height) {
        ui.post(() -> {
            if (width > 0 && height > 0) {
                videoW = width;
                videoH = height;
                fitVideo();
            }
        });
    }

    @Override
    public void onIdle() {
        ui.post(() -> {
            streaming = false;
            idleView.setVisibility(View.VISIBLE);
            idleView.animate().alpha(1f).setDuration(350).start();
            setStatus(getString(R.string.status_ready), R.color.green);
            findViewById(R.id.settings).requestFocus();
        });
    }

    /** Letterbox the SurfaceView to the stream's aspect ratio (phone portrait, landscape, Mac...). */
    private void fitVideo() {
        View root = findViewById(R.id.root);
        int pw = root.getWidth();
        int ph = root.getHeight();
        if (pw == 0 || ph == 0) return;
        int w = pw;
        int h = (int) ((long) pw * videoH / videoW);
        if (h > ph) {
            h = ph;
            w = (int) ((long) ph * videoW / videoH);
        }
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) surfaceView.getLayoutParams();
        if (lp.width != w || lp.height != h) {
            lp.width = w;
            lp.height = h;
            surfaceView.setLayoutParams(lp);
        }
    }

    // ---------------------------------------------------------------- UI

    private void refreshLabels() {
        deviceName.setText(prefs.name());
        stepName.setText(getString(R.string.step3, prefs.name()));
    }

    private void setStatus(String text, int colorRes) {
        statusText.setText(text);
        statusDot.setTextColor(getColor(colorRes));
    }

    private void startPulse() {
        pulse.setScaleX(1f);
        pulse.setScaleY(1f);
        pulse.setAlpha(0.55f);
        pulse.animate().scaleX(1.45f).scaleY(1.45f).alpha(0f).setDuration(1800)
                .withEndAction(() -> {
                    if (!isFinishing()) startPulse();
                }).start();
    }

    private void showToast(String text) {
        toast.setText(text);
        toast.animate().cancel();
        toast.setAlpha(1f);
        toast.animate().alpha(0f).setStartDelay(4000).setDuration(500).start();
    }

    private void showSettings() {
        String[] items = {
                getString(R.string.setting_name, prefs.name()),
                getString(R.string.setting_resolution, Prefs.RESOLUTION_LABELS[prefs.resolutionIndex()]),
                getString(R.string.setting_fps, Prefs.FPS_LABELS[prefs.fpsIndex()]),
        };
        new AlertDialog.Builder(this, R.style.Dialog)
                .setTitle(R.string.settings)
                .setItems(items, (d, which) -> {
                    if (which == 0) editName();
                    else if (which == 1) pickResolution();
                    else pickFps();
                })
                .show();
    }

    private void editName() {
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        input.setText(prefs.name());
        input.setSelectAllOnFocus(true);
        input.setTextColor(getColor(R.color.text));
        int pad = (int) (24 * getResources().getDisplayMetrics().density);
        FrameLayout box = new FrameLayout(this);
        box.setPadding(pad, pad / 2, pad, 0);
        box.addView(input);
        new AlertDialog.Builder(this, R.style.Dialog)
                .setTitle(R.string.setting_name_title)
                .setView(box)
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    String n = input.getText().toString().trim();
                    if (!n.isEmpty() && !n.equals(prefs.name())) {
                        prefs.setName(n);
                        applySettings();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void pickResolution() {
        new AlertDialog.Builder(this, R.style.Dialog)
                .setTitle(R.string.setting_resolution_title)
                .setSingleChoiceItems(Prefs.RESOLUTION_LABELS, prefs.resolutionIndex(), (d, which) -> {
                    d.dismiss();
                    if (which != prefs.resolutionIndex()) {
                        prefs.setResolutionIndex(which);
                        applySettings();
                    }
                })
                .show();
    }

    private void pickFps() {
        new AlertDialog.Builder(this, R.style.Dialog)
                .setTitle(R.string.setting_fps_title)
                .setSingleChoiceItems(Prefs.FPS_LABELS, prefs.fpsIndex(), (d, which) -> {
                    d.dismiss();
                    if (which != prefs.fpsIndex()) {
                        prefs.setFpsIndex(which);
                        applySettings();
                    }
                })
                .show();
    }

    private void applySettings() {
        refreshLabels();
        startServer();
        Toast.makeText(this, R.string.settings_applied, Toast.LENGTH_SHORT).show();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            showSettings();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        long now = System.currentTimeMillis();
        if (streaming && now - lastBack > 2500) {
            lastBack = now;
            showToast(getString(R.string.back_to_exit));
            return;
        }
        super.onBackPressed();
    }

    private static String localIp() {
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address && !a.isLoopbackAddress()) return a.getHostAddress();
                }
            }
        } catch (Exception ignored) {
        }
        return "waiting for network";
    }
}
