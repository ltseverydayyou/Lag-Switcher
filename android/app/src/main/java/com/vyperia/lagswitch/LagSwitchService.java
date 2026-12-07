package com.vyperia.lagswitch;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.res.Configuration;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.graphics.drawable.GradientDrawable;
import android.net.VpnService;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.Settings;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.WindowMetrics;
import android.util.DisplayMetrics;
import android.widget.Button;
import android.widget.LinearLayout;

import java.io.FileInputStream;
import java.io.IOException;
import java.util.Locale;

public class LagSwitchService extends VpnService {
    public static final String ACTION_TOGGLE = "com.vyperia.lagswitch.TOGGLE";
    public static final String ACTION_ENABLE_OVERLAY = "com.vyperia.lagswitch.ENABLE_OVERLAY";
    public static final String ACTION_DISABLE_OVERLAY = "com.vyperia.lagswitch.DISABLE_OVERLAY";
    public static final String ACTION_RELOAD = "com.vyperia.lagswitch.RELOAD";
    public static final String ACTION_STYLE = "com.vyperia.lagswitch.STYLE";
    public static final String ACTION_STATE = "com.vyperia.lagswitch.STATE";
    public static final String[] COLOR_NAMES = {"Green", "Red", "Purple", "Blue", "Cyan", "Orange", "Yellow", "Pink", "White", "Gray"};

    private static final String PREFS = "settings";
    private static final int NOTIFICATION_ID = 3108;
    private static final String CHANNEL_ID = "vyperia_lag_switch";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;
    private Tunnel tunnel;
    private boolean ready;
    private Context uiCtx;
    private boolean requestedActive;
    private boolean tunnelActive;
    private boolean paused;
    private WindowManager windowManager;
    private Button overlay;
    private WindowManager.LayoutParams overlayParams;
    private LinearLayout overlayEditor;
    private WindowManager.LayoutParams editorParams;

    private final Runnable activeTimeout = new Runnable() {
        @Override
        public void run() {
            if (!requestedActive || !prefs.getBoolean("anti_timeout", false)) return;
            closeTunnel();
            paused = true;
            broadcastState();
            updateOverlay();
            updateNotification();
            if (prefs.getBoolean("reactivate", false)) {
                long pauseMs = Math.max(100L, Math.round(prefs.getFloat("pause_time", 0.2f) * 1000f));
                handler.postDelayed(pauseFinished, pauseMs);
            } else {
                requestedActive = false;
                paused = false;
                broadcastState();
                updateOverlay();
                updateNotification();
                maybeStop();
            }
        }
    };

    private final Runnable pauseFinished = new Runnable() {
        @Override
        public void run() {
            if (!requestedActive) return;
            paused = false;
            if (openTunnel()) {
                broadcastState();
                updateOverlay();
                updateNotification();
                scheduleActiveTimeout();
            } else {
                requestedActive = false;
                broadcastState();
                updateOverlay();
                updateNotification();
                maybeStop();
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        Errors.init(this);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        Errors.event(this, "Service creation and foreground promotion");
        try {
            createChannel();
            startForeground(NOTIFICATION_ID, buildNotification());
            ready = true;
        } catch (RuntimeException e) {
            Errors.report(this, "Android could not start the lag-switch service. Reopen the app and try again.", e);
            broadcastState();
            stopSelf();
            return;
        }
        broadcastState();
        if (prefs.getBoolean("overlay_enabled", false) && Settings.canDrawOverlays(this)) {
            showOverlay();
        }
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        handler.postDelayed(this::clampOverlayToScreen, 80L);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!ready) return START_NOT_STICKY;
        String action = intent == null ? null : intent.getAction();
        Errors.event(this, "Service action: " + action);
        if (ACTION_TOGGLE.equals(action)) {
            toggleRequestedState();
        } else if (ACTION_ENABLE_OVERLAY.equals(action)) {
            prefs.edit().putBoolean("overlay_enabled", true).apply();
            showOverlay();
            updateOverlay();
        } else if (ACTION_DISABLE_OVERLAY.equals(action)) {
            prefs.edit().putBoolean("overlay_enabled", false).apply();
            removeOverlay();
            maybeStop();
        } else if (ACTION_RELOAD.equals(action)) {
            reloadSettings();
        } else if (ACTION_STYLE.equals(action)) {
            reloadOverlay();
            maybeStop();
        }
        broadcastState();
        updateNotification();
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        Errors.event(this, "Service destroyed");
        handler.removeCallbacksAndMessages(null);
        requestedActive = false;
        paused = false;
        ready = false;
        closeTunnel();
        removeOverlay();
        broadcastState();
        prefs.edit()
                .putBoolean("runtime_service", false)
                .putBoolean("runtime_requested", false)
                .putBoolean("runtime_active", false)
                .putBoolean("runtime_paused", false)
                .apply();
        super.onDestroy();
    }

    @Override
    public void onRevoke() {
        handler.post(() -> {
            Errors.event(this, "VPN revoked by Android");
            stopRequestedState();
            stopSelf();
        });
    }

    @Override
    public IBinder onBind(Intent intent) {
        return super.onBind(intent);
    }

    private void toggleRequestedState() {
        if (requestedActive) stopRequestedState(); else startRequestedState();
    }

    private void startRequestedState() {
        Errors.clear(this);
        Errors.event(this, "VPN enable requested");
        cancelCycle();
        requestedActive = true;
        paused = false;
        if (!openTunnel()) {
            requestedActive = false;
            tunnelActive = false;
        } else {
            scheduleActiveTimeout();
        }
        broadcastState();
        updateOverlay();
        updateNotification();
        maybeStop();
    }

    private void stopRequestedState() {
        Errors.event(this, "VPN disable requested");
        requestedActive = false;
        paused = false;
        cancelCycle();
        closeTunnel();
        broadcastState();
        updateOverlay();
        updateNotification();
        maybeStop();
    }

    private void reloadOverlay() {
        if (prefs.getBoolean("overlay_enabled", false) && Settings.canDrawOverlays(this)) {
            if (overlay == null) showOverlay();
            applyInitialOverlayPositionIfUnset();
            updateOverlay();
        } else {
            removeOverlay();
        }
    }

    private void reloadSettings() {
        reloadOverlay();
        if (requestedActive) {
            cancelCycle();
            if (!paused) {
                closeTunnel();
                if (!openTunnel()) requestedActive = false;
            }
            if (requestedActive) {
                if (paused) {
                    long pauseMs = Math.max(100L, Math.round(prefs.getFloat("pause_time", 0.2f) * 1000f));
                    handler.postDelayed(pauseFinished, pauseMs);
                } else {
                    scheduleActiveTimeout();
                }
            }
        }
        broadcastState();
        updateNotification();
        maybeStop();
    }

    private boolean openTunnel() {
        closeTunnel();
        try {
            Errors.event(this, "Checking VPN permission");
            if (VpnService.prepare(this) != null) {
                Errors.report(this, "VPN permission is required. Open the app and tap Turn On to allow it.", null);
                return false;
            }
            Errors.event(this, "Configuring VPN addresses and routes");
            Builder builder = new Builder()
                    .setSession("Vyperia Lag Switch")
                    .setMtu(1500)
                    .addAddress("10.254.0.1", 32)
                    .addRoute("0.0.0.0", 0)
                    .addAddress("fd00:56:79::1", 128)
                    .addRoute("::", 0)
                    .setBlocking(false);
            Errors.event(this, "Configuring VPN target application");
            String target = prefs.getString("target_package", "");
            if (target != null && !target.isEmpty()) {
                builder.addAllowedApplication(target);
            } else {
                builder.addDisallowedApplication(getPackageName());
            }
            if (Build.VERSION.SDK_INT >= 29) builder.setMetered(false);
            Errors.event(this, "Establishing VPN interface");
            ParcelFileDescriptor fd = builder.establish();
            if (fd == null) {
                Errors.report(this, "Android did not create the VPN. Check VPN permission and any always-on VPN settings.", null);
                return false;
            }
            tunnel = new Tunnel(fd);
            startDiscardLoop(tunnel);
            tunnelActive = true;
            Errors.event(this, "VPN active; packet reader started");
            return true;
        } catch (android.content.pm.PackageManager.NameNotFoundException e) {
            Errors.report(this, "The selected app is no longer installed. Refresh Apps and select it again.", e);
        } catch (RuntimeException e) {
            Errors.report(this, "Android could not enable the VPN. Check VPN permission and any always-on VPN settings.", e);
        }
        closeTunnel();
        return false;
    }

    private void startDiscardLoop(Tunnel cur) {
        cur.thread = new Thread(() -> {
            byte[] buffer = new byte[32767];
            StructPollfd poll = new StructPollfd();
            poll.events = (short) OsConstants.POLLIN;
            try (FileInputStream input = new FileInputStream(cur.fd.getFileDescriptor())) {
                poll.fd = cur.fd.getFileDescriptor();
                while (cur.running) {
                    Os.poll(new StructPollfd[]{poll}, 200);
                    if (!cur.running) break;
                    if ((poll.revents & (OsConstants.POLLERR | OsConstants.POLLHUP | OsConstants.POLLNVAL)) != 0) {
                        throw new IOException("VPN packet interface closed");
                    }
                    if ((poll.revents & OsConstants.POLLIN) != 0 && input.read(buffer) < 0) {
                        throw new IOException("VPN packet interface ended");
                    }
                }
            } catch (IOException | ErrnoException | RuntimeException e) {
                if (cur.running) {
                    handler.post(() -> {
                        if (tunnel != cur) return;
                        Errors.report(this, "The VPN stopped reading packets. Tap Turn On to retry.", e);
                        stopRequestedState();
                    });
                }
            } finally {
                cur.running = false;
                closeFd(cur.fd);
            }
        }, "VyperiaPacketDropper");
        cur.thread.start();
    }

    private void closeTunnel() {
        tunnelActive = false;
        Tunnel cur = tunnel;
        tunnel = null;
        if (cur == null) return;
        Errors.event(this, "Closing VPN interface and packet reader");
        cur.running = false;
        closeFd(cur.fd);
        if (cur.thread != null) cur.thread.interrupt();
    }

    private static void closeFd(ParcelFileDescriptor fd) {
        synchronized (fd) {
            try {
                fd.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static final class Tunnel {
        final ParcelFileDescriptor fd;
        volatile boolean running = true;
        Thread thread;

        Tunnel(ParcelFileDescriptor fd) {
            this.fd = fd;
        }
    }

    private void scheduleActiveTimeout() {
        handler.removeCallbacks(activeTimeout);
        handler.removeCallbacks(pauseFinished);
        if (!requestedActive || !prefs.getBoolean("anti_timeout", false)) return;
        long activeMs = Math.max(500L, Math.round(prefs.getFloat("active_time", 9.8f) * 1000f));
        handler.postDelayed(activeTimeout, activeMs);
    }

    private void cancelCycle() {
        handler.removeCallbacks(activeTimeout);
        handler.removeCallbacks(pauseFinished);
    }

    private void showOverlay() {
        if (overlay != null || !Settings.canDrawOverlays(this)) return;
        Errors.event(this, "Creating floating button window");
        try {
            uiCtx = this;
            if (Build.VERSION.SDK_INT >= 30) {
                DisplayManager displays = (DisplayManager) getSystemService(DISPLAY_SERVICE);
                Display display = displays.getDisplay(Display.DEFAULT_DISPLAY);
                if (display == null) throw new IllegalStateException("No display is available");
                uiCtx = createDisplayContext(display).createWindowContext(
                        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null);
            }
            windowManager = (WindowManager) uiCtx.getSystemService(WINDOW_SERVICE);
            overlay = new Button(uiCtx);
        } catch (RuntimeException e) {
            prefs.edit().putBoolean("overlay_enabled", false).apply();
            Errors.report(this, "Android could not create the floating button. Check Display over other apps permission.", e);
            maybeStop();
            return;
        }
        overlay.setAllCaps(false);

        overlayParams = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY : WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT
        );
        overlayParams.gravity = Gravity.TOP | Gravity.START;
        applyInitialOverlayPositionIfUnset();

        overlay.setOnTouchListener(new View.OnTouchListener() {
            float startTouchX;
            float startTouchY;
            int startX;
            int startY;
            long downAt;
            boolean moved;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        startTouchX = event.getRawX();
                        startTouchY = event.getRawY();
                        startX = overlayParams.x;
                        startY = overlayParams.y;
                        downAt = System.currentTimeMillis();
                        moved = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        if (prefs.getBoolean("overlay_freeze_position", false)) return true;
                        float dx = event.getRawX() - startTouchX;
                        float dy = event.getRawY() - startTouchY;
                        if (Math.abs(dx) > dp(5) || Math.abs(dy) > dp(5)) moved = true;
                        if (moved) {
                            overlayParams.x = startX + Math.round(dx);
                            overlayParams.y = startY + Math.round(dy);
                            clampOverlayCoordinates();
                            try { windowManager.updateViewLayout(overlay, overlayParams); } catch (Exception ignored) {}
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        long held = System.currentTimeMillis() - downAt;
                        if (moved) {
                            prefs.edit().putInt("overlay_x", overlayParams.x).putInt("overlay_y", overlayParams.y).apply();
                        } else if (held >= 650) {
                            toggleOverlayEditor();
                        } else {
                            requestToggleFromOverlay();
                        }
                        return true;
                }
                return false;
            }
        });

        try {
            windowManager.addView(overlay, overlayParams);
            overlay.post(this::clampOverlayToScreen);
        } catch (RuntimeException e) {
            overlay = null;
            overlayParams = null;
            prefs.edit().putBoolean("overlay_enabled", false).apply();
            Errors.report(this, "Android could not show the floating button. Check Display over other apps permission.", e);
            maybeStop();
        }
        updateOverlay();
    }

    private void applyInitialOverlayPositionIfUnset() {
        if (overlayParams == null) return;
        if (prefs.contains("overlay_x") && prefs.contains("overlay_y")) {
            overlayParams.x = prefs.getInt("overlay_x", dp(16));
            overlayParams.y = prefs.getInt("overlay_y", dp(120));
            return;
        }
        int width = getResources().getDisplayMetrics().widthPixels;
        int height = getResources().getDisplayMetrics().heightPixels;
        String position = prefs.getString("overlay_initial_position", "Top Center");
        int margin = dp(18);
        switch (position) {
            case "Top Left": overlayParams.x = margin; overlayParams.y = margin + dp(50); break;
            case "Top Right": overlayParams.x = width - dp(130); overlayParams.y = margin + dp(50); break;
            case "Bottom Left": overlayParams.x = margin; overlayParams.y = height - dp(150); break;
            case "Bottom Right": overlayParams.x = width - dp(130); overlayParams.y = height - dp(150); break;
            case "Bottom Center": overlayParams.x = width / 2 - dp(55); overlayParams.y = height - dp(150); break;
            default: overlayParams.x = width / 2 - dp(55); overlayParams.y = margin + dp(50); break;
        }
    }

    private void updateOverlay() {
        if (overlay == null) return;
        boolean compact = prefs.getBoolean("overlay_compact", false);
        String target = prefs.getString("target_label", "Whole System");
        String text;
        if (paused) text = compact ? "PAUSE" : "Lag PAUSE";
        else if (tunnelActive) text = compact ? "ON" : "Lag ON";
        else text = compact ? "OFF" : "Lag OFF";
        if (!compact && target != null && !target.isEmpty() && !"Whole System".equals(target)) {
            text += "\n" + target;
        }
        overlay.setText(text);
        overlay.setTextSize(prefs.getInt("overlay_text_size", 18));
        overlay.setTextColor(colorFor(prefs.getString("overlay_text_color", "White")));
        int padX = prefs.getInt("overlay_padding_x", 14);
        int padY = prefs.getInt("overlay_padding_y", 8);
        overlay.setPadding(dp(padX), dp(padY), dp(padX), dp(padY));
        String colorName = tunnelActive ? prefs.getString("overlay_on_color", "Green") : prefs.getString("overlay_off_color", "Red");
        if (paused) colorName = "Yellow";
        int baseColor = colorFor(colorName);
        int opacity = Math.max(20, Math.min(100, prefs.getInt("overlay_opacity", prefs.getBoolean("overlay_transparent", false) ? 35 : 100)));
        int backgroundColor = Color.argb(Math.round(255f * opacity / 100f), Color.red(baseColor), Color.green(baseColor), Color.blue(baseColor));
        GradientDrawable background = new GradientDrawable();
        background.setColor(backgroundColor);
        background.setCornerRadius(dp(prefs.getInt("overlay_corner_radius", 14)));
        int borderWidth = Math.max(0, prefs.getInt("overlay_border_width", 0));
        if (borderWidth > 0) background.setStroke(dp(borderWidth), colorFor(prefs.getString("overlay_border_color", "White")));
        overlay.setBackground(background);
        if (windowManager != null && overlayParams != null) {
            overlay.post(this::clampOverlayToScreen);
        }
    }

    private void toggleOverlayEditor() {
        if (overlayEditor != null) {
            removeOverlayEditor();
            return;
        }
        if (windowManager == null || !Settings.canDrawOverlays(this)) return;

        overlayEditor = new LinearLayout(uiCtx);
        overlayEditor.setOrientation(LinearLayout.VERTICAL);
        overlayEditor.setPadding(dp(10), dp(10), dp(10), dp(10));
        GradientDrawable panel = new GradientDrawable();
        panel.setColor(Color.argb(238, 24, 18, 31));
        panel.setCornerRadius(dp(16));
        panel.setStroke(dp(1), Color.rgb(168, 85, 247));
        overlayEditor.setBackground(panel);

        overlayEditor.addView(editorButton("Text -", () -> adjustIntPref("overlay_text_size", -1, 12, 36)));
        overlayEditor.addView(editorButton("Text +", () -> adjustIntPref("overlay_text_size", 1, 12, 36)));
        overlayEditor.addView(editorButton("Opacity -", () -> adjustIntPref("overlay_opacity", -10, 20, 100)));
        overlayEditor.addView(editorButton("Opacity +", () -> adjustIntPref("overlay_opacity", 10, 20, 100)));
        overlayEditor.addView(editorButton("Roundness -", () -> adjustIntPref("overlay_corner_radius", -4, 0, 40)));
        overlayEditor.addView(editorButton("Roundness +", () -> adjustIntPref("overlay_corner_radius", 4, 0, 40)));
        overlayEditor.addView(editorButton("Cycle ON color", () -> cycleColorPref("overlay_on_color", "Green")));
        overlayEditor.addView(editorButton("Cycle OFF color", () -> cycleColorPref("overlay_off_color", "Red")));
        overlayEditor.addView(editorButton("Cycle text color", () -> cycleColorPref("overlay_text_color", "White")));
        overlayEditor.addView(editorButton("Open full settings", () -> {
            removeOverlayEditor();
            Intent open = new Intent(LagSwitchService.this, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(open);
        }));
        overlayEditor.addView(editorButton("Close", this::removeOverlayEditor));

        editorParams = new WindowManager.LayoutParams(
                dp(190), WindowManager.LayoutParams.WRAP_CONTENT,
                Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY : WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT);
        editorParams.gravity = Gravity.TOP | Gravity.START;
        editorParams.x = overlayParams == null ? dp(16) : overlayParams.x;
        editorParams.y = overlayParams == null ? dp(120) : overlayParams.y + dp(60);
        try { windowManager.addView(overlayEditor, editorParams); } catch (Exception e) { overlayEditor = null; editorParams = null; }
    }

    private Button editorButton(String label, Runnable action) {
        Button button = new Button(uiCtx);
        button.setAllCaps(false);
        button.setText(label);
        button.setTextColor(Color.WHITE);
        button.setTextSize(13);
        button.setOnClickListener(v -> action.run());
        return button;
    }

    private void adjustIntPref(String key, int delta, int min, int max) {
        int value = Math.max(min, Math.min(max, prefs.getInt(key, min) + delta));
        prefs.edit().putInt(key, value).putBoolean("overlay_transparent", "overlay_opacity".equals(key) && value <= 35).apply();
        updateOverlay();
    }

    private void cycleColorPref(String key, String fallback) {
        String current = prefs.getString(key, fallback);
        int index = 0;
        for (int i = 0; i < COLOR_NAMES.length; i++) if (COLOR_NAMES[i].equalsIgnoreCase(current)) { index = i; break; }
        prefs.edit().putString(key, COLOR_NAMES[(index + 1) % COLOR_NAMES.length]).apply();
        updateOverlay();
    }

    private void removeOverlayEditor() {
        if (overlayEditor != null && windowManager != null) {
            try { windowManager.removeView(overlayEditor); } catch (Exception ignored) {}
        }
        overlayEditor = null;
        editorParams = null;
    }

    private void requestToggleFromOverlay() {
        if (requestedActive) {
            stopRequestedState();
            return;
        }
        try {
            Intent prepare = VpnService.prepare(this);
            if (prepare != null) {
                Intent permission = new Intent(this, VpnPermissionActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
                startActivity(permission);
            } else {
                toggleRequestedState();
            }
        } catch (RuntimeException e) {
            Errors.report(this, "Android could not open VPN permission. Open the app and tap Turn On.", e);
            broadcastState();
        }
    }

    private void clampOverlayToScreen() {
        if (overlay == null || overlayParams == null || windowManager == null) return;
        clampOverlayCoordinates();
        try { windowManager.updateViewLayout(overlay, overlayParams); } catch (Exception ignored) {}
        prefs.edit().putInt("overlay_x", overlayParams.x).putInt("overlay_y", overlayParams.y).apply();
    }

    private void clampOverlayCoordinates() {
        if (overlay == null || overlayParams == null || windowManager == null) return;
        int screenWidth;
        int screenHeight;
        DisplayMetrics fallback = getResources().getDisplayMetrics();
        screenWidth = fallback.widthPixels;
        screenHeight = fallback.heightPixels;
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                WindowMetrics metrics = windowManager.getCurrentWindowMetrics();
                screenWidth = metrics.getBounds().width();
                screenHeight = metrics.getBounds().height();
            } else {
                DisplayMetrics metrics = new DisplayMetrics();
                windowManager.getDefaultDisplay().getRealMetrics(metrics);
                screenWidth = metrics.widthPixels;
                screenHeight = metrics.heightPixels;
            }
        } catch (RuntimeException e) {
            android.util.Log.w("VyperiaLagSwitch", "Using fallback display bounds", e);
        }
        int width = overlay.getWidth() > 0 ? overlay.getWidth() : dp(120);
        int height = overlay.getHeight() > 0 ? overlay.getHeight() : dp(56);
        int margin = dp(4);
        int maxX = Math.max(margin, screenWidth - width - margin);
        int maxY = Math.max(margin, screenHeight - height - margin);
        overlayParams.x = Math.max(margin, Math.min(overlayParams.x, maxX));
        overlayParams.y = Math.max(margin, Math.min(overlayParams.y, maxY));
    }

    private void removeOverlay() {
        removeOverlayEditor();
        if (overlay != null && windowManager != null) {
            try { windowManager.removeView(overlay); } catch (Exception ignored) {}
        }
        overlay = null;
        overlayParams = null;
    }

    private void broadcastState() {
        prefs.edit()
                .putBoolean("runtime_requested", requestedActive)
                .putBoolean("runtime_active", tunnelActive)
                .putBoolean("runtime_paused", paused)
                .putBoolean("runtime_service", ready)
                .apply();
        Intent state = new Intent(ACTION_STATE)
                .setPackage(getPackageName())
                .putExtra("requested", requestedActive)
                .putExtra("active", tunnelActive)
                .putExtra("paused", paused);
        sendBroadcast(state);
    }

    private void maybeStop() {
        boolean overlayEnabled = prefs.getBoolean("overlay_enabled", false) && Settings.canDrawOverlays(this);
        if (!requestedActive && !overlayEnabled) {
            ready = false;
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
        }
    }

    private void createChannel() {
        NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        NotificationChannel channel = new NotificationChannel(CHANNEL_ID, "Vyperia Lag Switch", NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("Lag switch and floating overlay controller");
        manager.createNotificationChannel(channel);
    }

    private Notification buildNotification() {
        Intent openIntent = new Intent(this, MainActivity.class);
        PendingIntent openPending = PendingIntent.getActivity(this, 1, openIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent togglePending;
        if (!requestedActive) {
            Intent permissionIntent = new Intent(this, VpnPermissionActivity.class);
            togglePending = PendingIntent.getActivity(this, 2, permissionIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        } else {
            Intent toggleIntent = new Intent(this, LagSwitchService.class).setAction(ACTION_TOGGLE);
            togglePending = PendingIntent.getForegroundService(this, 2, toggleIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        }
        String target = prefs == null ? "Whole System" : prefs.getString("target_label", "Whole System");
        String state = paused ? "Cycle pause" : tunnelActive ? "Lag ON" : "Lag OFF";
        return new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_warning)
                .setContentTitle("Vyperia Lag Switch — " + state)
                .setContentText(target)
                .setContentIntent(openPending)
                .setOngoing(requestedActive || (prefs != null && prefs.getBoolean("overlay_enabled", false)))
                .addAction(new Notification.Action.Builder(android.R.drawable.ic_media_pause, requestedActive ? "Turn Off" : "Turn On", togglePending).build())
                .build();
    }

    private void updateNotification() {
        if (!ready) return;
        try {
            NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            manager.notify(NOTIFICATION_ID, buildNotification());
        } catch (RuntimeException e) {
            android.util.Log.w("VyperiaLagSwitch", "Could not update notification", e);
        }
    }

    public static int colorFor(String name) {
        if (name == null) name = "Purple";
        switch (name.toLowerCase(Locale.ROOT)) {
            case "green": return Color.rgb(34, 197, 94);
            case "red": return Color.rgb(225, 29, 72);
            case "blue": return Color.rgb(37, 99, 235);
            case "cyan": return Color.rgb(6, 182, 212);
            case "orange": return Color.rgb(234, 88, 12);
            case "yellow": return Color.rgb(202, 138, 4);
            case "pink": return Color.rgb(219, 39, 119);
            case "white": return Color.rgb(226, 232, 240);
            case "gray": return Color.rgb(100, 116, 139);
            default: return Color.rgb(147, 51, 234);
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
