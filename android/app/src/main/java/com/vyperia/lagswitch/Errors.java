package com.vyperia.lagswitch;

import android.Manifest;
import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.app.NotificationManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.VpnService;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.UserManager;
import android.provider.Settings;
import android.util.Log;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

final class Errors {
    private static final int LIMIT = 65536;
    private static boolean installed;

    static synchronized void init(Context context) {
        if (installed) return;
        installed = true;
        Context app = context.getApplicationContext();
        Thread.UncaughtExceptionHandler old = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            try {
                saveCrash(app, thread.getName(), error);
            } catch (Throwable ignored) {
            } finally {
                if (old != null) old.uncaughtException(thread, error);
                else {
                    android.os.Process.killProcess(android.os.Process.myPid());
                    System.exit(1);
                }
            }
        });
    }

    static void report(Context context, String message, Throwable error) {
        String cause = cause(error);
        String trace = trace(error);
        prefs(context).edit()
                .putString("last_error", message + (error == null ? "" : "\n" + cause))
                .putString("last_trace", trace)
                .apply();
        saveReport(context, "error", message, error);
        Log.e("VyperiaLagSwitch", message, error);
        new Handler(Looper.getMainLooper()).post(() ->
                Toast.makeText(context.getApplicationContext(), message, Toast.LENGTH_LONG).show());
    }

    static void saveCrash(Context context, String thread, Throwable error) {
        String cause = cause(error);
        saveReport(context, "crash", "Uncaught exception on thread " + thread, error);
        prefs(context).edit()
                .putString("last_error", "The app crashed: " + cause + "\nOpen Diagnostics for the saved report.")
                .putString("last_trace", trace(error))
                .putBoolean("runtime_service", false)
                .putBoolean("runtime_requested", false)
                .putBoolean("runtime_active", false)
                .putBoolean("runtime_paused", false)
                .commit();
    }

    static void clear(Context context) {
        prefs(context).edit().remove("last_error").remove("last_trace").apply();
    }

    static void event(Context context, String stage) {
        prefs(context).edit().putString("last_stage", stage).apply();
        synchronized (Errors.class) {
            try {
                File file = new File(dir(context), "events.log");
                String log = read(file, 32768);
                String line = stamp(System.currentTimeMillis()) + "  " + stage + "\n";
                log += line;
                if (log.length() > 32768) {
                    log = log.substring(log.length() - 24576);
                    int cut = log.indexOf('\n');
                    if (cut >= 0) log = log.substring(cut + 1);
                }
                write(file, log.getBytes(StandardCharsets.UTF_8));
            } catch (IOException | RuntimeException e) {
                Log.w("VyperiaLagSwitch", "Could not save event", e);
            }
        }
    }

    static String cause(Throwable error) {
        if (error == null) return "No exception was provided";
        Throwable root = error;
        for (int i = 0; i < 32; i++) {
            Throwable next = root.getCause();
            if (next == null || next == root || next == error) break;
            root = next;
        }
        return root.getClass().getName() + ": " + String.valueOf(root.getMessage());
    }

    private static String trace(Throwable error) {
        if (error == null) return "";
        StringWriter text = new StringWriter();
        error.printStackTrace(new PrintWriter(text));
        String value = text.toString();
        return value.length() > LIMIT ? value.substring(0, LIMIT) + "\n[Trace truncated]" : value;
    }

    private static synchronized void saveReport(Context context, String kind, String message, Throwable error) {
        try {
            String report = "Report: " + kind + "\nTime: " + stamp(System.currentTimeMillis())
                    + "\nMessage: " + message + "\nRoot cause: " + cause(error)
                    + "\nStage: " + prefs(context).getString("last_stage", "Unknown")
                    + "\n\n" + checks(context) + "\n\nStack trace\n" + trace(error)
                    + "\n\nEvents before this report\n" + read(new File(dir(context), "events.log"), 32768);
            File file = new File(dir(context), kind + "-" + System.currentTimeMillis() + ".txt");
            write(file, report.getBytes(StandardCharsets.UTF_8));
            trim(context, kind + "-", 5);
        } catch (IOException | RuntimeException e) {
            Log.w("VyperiaLagSwitch", "Could not save report", e);
        }
    }

    static String checks(Context context) {
        SharedPreferences prefs = prefs(context);
        String version = "unknown";
        try {
            android.content.pm.PackageInfo pkg = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            version = pkg.versionName + " (" + (Build.VERSION.SDK_INT >= 28 ? pkg.getLongVersionCode() : pkg.versionCode) + ")";
        } catch (PackageManager.NameNotFoundException ignored) {
        }
        StringBuilder text = new StringBuilder("Vyperia Lag Switch ").append(version)
                .append("\nPackage: ").append(context.getPackageName())
                .append("\nDevice: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append("\nAndroid: ").append(Build.VERSION.RELEASE).append(" (SDK ").append(Build.VERSION.SDK_INT).append(')')
                .append("\nABIs: ").append(Arrays.toString(Build.SUPPORTED_ABIS))
                .append("\nTarget app: ").append(prefs.getString("target_package", "").isEmpty()
                        ? "Whole System" : prefs.getString("target_package", ""))
                .append("\nService / requested / active / paused: ")
                .append(prefs.getBoolean("runtime_service", false)).append(" / ")
                .append(prefs.getBoolean("runtime_requested", false)).append(" / ")
                .append(prefs.getBoolean("runtime_active", false)).append(" / ")
                .append(prefs.getBoolean("runtime_paused", false))
                .append("\nOverlay requested: ").append(prefs.getBoolean("overlay_enabled", false))
                .append("\nAnti-timeout / reactivate: ").append(prefs.getBoolean("anti_timeout", false))
                .append(" / ").append(prefs.getBoolean("reactivate", false))
                .append("\nCycle active / pause seconds: ").append(prefs.getFloat("active_time", 9.8f))
                .append(" / ").append(prefs.getFloat("pause_time", 0.2f))
                .append("\nLast stage: ").append(prefs.getString("last_stage", "None"));
        try {
            text.append("\nVPN permission ready: ").append(VpnService.prepare(context) == null)
                    .append("\nOverlay permission: ").append(Settings.canDrawOverlays(context));
            NotificationManager notes = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            text.append("\nNotifications enabled: ").append(notes.areNotificationsEnabled());
            if (Build.VERSION.SDK_INT >= 33) {
                text.append("\nNotification permission: ").append(context.checkSelfPermission(
                        Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED);
            }
            PowerManager power = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
            text.append("\nBattery optimization excluded: ").append(power.isIgnoringBatteryOptimizations(context.getPackageName()));
            ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
            if (Build.VERSION.SDK_INT >= 28) text.append("\nBackground restricted: ").append(am.isBackgroundRestricted());
            UserManager users = (UserManager) context.getSystemService(Context.USER_SERVICE);
            text.append("\nVPN configuration restricted by device policy: ").append(users.hasUserRestriction(UserManager.DISALLOW_CONFIG_VPN));
            if (Build.VERSION.SDK_INT >= 29 && context instanceof VpnService) {
                VpnService vpn = (VpnService) context;
                text.append("\nThis VPN always-on / lockdown: ").append(vpn.isAlwaysOn()).append(" / ").append(vpn.isLockdownEnabled());
            }
        } catch (RuntimeException e) {
            text.append("\nPermission checks unavailable: ").append(cause(e));
        }
        try {
            ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
            NetworkCapabilities net = cm.getNetworkCapabilities(cm.getActiveNetwork());
            text.append("\nActive network: ").append(net == null ? "None" :
                    "Wi-Fi=" + net.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    + ", cellular=" + net.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                    + ", VPN=" + net.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                    + ", internet=" + net.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET));
            boolean vpn = false;
            for (Network network : cm.getAllNetworks()) {
                NetworkCapabilities cap = cm.getNetworkCapabilities(network);
                if (cap != null && cap.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) vpn = true;
            }
            text.append("\nVPN network visible to this app: ").append(vpn);
        } catch (RuntimeException e) {
            text.append("\nNetwork checks unavailable: ").append(cause(e));
        }
        return text.toString();
    }

    static void collectExits(Context context) {
        if (Build.VERSION.SDK_INT < 30) return;
        try {
            ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
            List<ApplicationExitInfo> exits = am.getHistoricalProcessExitReasons(context.getPackageName(), 0, 5);
            StringBuilder history = new StringBuilder();
            long seen = prefs(context).getLong("exit_seen", 0);
            long hidden = prefs(context).getLong("exit_hide_before", 0);
            long newest = seen;
            for (ApplicationExitInfo exit : exits) {
                if (exit.getTimestamp() <= hidden) continue;
                history.append(stamp(exit.getTimestamp())).append("  ").append(reason(exit.getReason()))
                        .append("  status=").append(exit.getStatus()).append("\n")
                        .append("Description: ").append(exit.getDescription()).append("\n")
                        .append("Process: ").append(exit.getProcessName()).append("\n")
                        .append("PSS / RSS KiB: ").append(exit.getPss()).append(" / ").append(exit.getRss()).append("\n\n");
                newest = Math.max(newest, exit.getTimestamp());
                if (exit.getTimestamp() <= seen || (exit.getReason() != ApplicationExitInfo.REASON_ANR
                        && exit.getReason() != ApplicationExitInfo.REASON_CRASH_NATIVE)) continue;
                try (InputStream input = exit.getTraceInputStream()) {
                    if (input != null) {
                        String ext = exit.getReason() == ApplicationExitInfo.REASON_CRASH_NATIVE ? ".pb" : ".txt";
                        File file = new File(dir(context), "system-trace-" + exit.getTimestamp() + ext);
                        byte[] raw = bytes(input, 1048577);
                        if (raw.length <= 1048576) write(file, raw);
                        else history.append("System trace exceeds 1 MiB and was not saved.\n");
                    }
                }
            }
            synchronized (Errors.class) {
                if (history.length() > 0) write(new File(dir(context), "system-exits.txt"),
                        history.toString().getBytes(StandardCharsets.UTF_8));
                trim(context, "system-trace-", 3);
            }
            prefs(context).edit().putLong("exit_seen", newest).apply();
        } catch (IOException | RuntimeException e) {
            Log.w("VyperiaLagSwitch", "Could not collect system exit records", e);
        }
    }

    private static String reason(int reason) {
        switch (reason) {
            case ApplicationExitInfo.REASON_CRASH: return "Java crash";
            case ApplicationExitInfo.REASON_CRASH_NATIVE: return "Native crash";
            case ApplicationExitInfo.REASON_ANR: return "App not responding";
            case ApplicationExitInfo.REASON_LOW_MEMORY: return "Low-memory kill";
            case ApplicationExitInfo.REASON_INITIALIZATION_FAILURE: return "Startup failure";
            case ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE: return "Excessive resource usage";
            case ApplicationExitInfo.REASON_SIGNALED: return "Killed by signal";
            case ApplicationExitInfo.REASON_USER_REQUESTED: return "User or system requested stop";
            case ApplicationExitInfo.REASON_EXIT_SELF: return "App exited";
            default: return "System exit reason " + reason;
        }
    }

    static synchronized String info(Context context) {
        StringBuilder text = new StringBuilder(checks(context))
                .append("\n\nCurrent error\n").append(prefs(context).getString("last_error", "None"));
        File[] files = dir(context).listFiles((folder, name) -> name.endsWith(".txt") && !name.startsWith("system-trace-"));
        if (files != null) {
            Arrays.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
            java.util.Set<String> shown = new java.util.HashSet<>();
            for (File file : files) {
                String kind = file.getName().startsWith("crash-") ? "crash"
                        : file.getName().startsWith("error-") ? "error" : file.getName();
                if (!shown.add(kind)) continue;
                text.append("\n\n===== ").append(file.getName()).append(" =====\n");
                try {
                    text.append(read(file, 131072));
                } catch (IOException e) {
                    text.append("Could not read report: ").append(e.getMessage());
                }
            }
        }
        try {
            text.append("\n\n===== Recent events =====\n").append(read(new File(dir(context), "events.log"), 32768));
        } catch (IOException ignored) {
        }
        return text.toString();
    }

    static synchronized void bundle(Context context, OutputStream output) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(output)) {
            zip.putNextEntry(new ZipEntry("diagnostics.txt"));
            zip.write(info(context).getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            File[] files = dir(context).listFiles();
            if (files == null) return;
            for (File file : files) {
                if (!file.isFile()) continue;
                zip.putNextEntry(new ZipEntry(file.getName()));
                try (FileInputStream input = new FileInputStream(file)) {
                    zip.write(bytes(input, 1048576));
                }
                zip.closeEntry();
            }
        }
    }

    static synchronized void clearReports(Context context) {
        File[] files = dir(context).listFiles();
        if (files != null) for (File file : files) {
            if (file.isFile() && !file.delete()) Log.w("VyperiaLagSwitch", "Could not delete " + file.getName());
        }
        clear(context);
        prefs(context).edit().putLong("exit_hide_before", System.currentTimeMillis()).apply();
    }

    private static void trim(Context context, String prefix, int count) {
        File[] files = dir(context).listFiles((folder, name) -> name.startsWith(prefix));
        if (files == null || files.length <= count) return;
        Arrays.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        for (int i = count; i < files.length; i++) {
            if (!files[i].delete()) Log.w("VyperiaLagSwitch", "Could not rotate " + files[i].getName());
        }
    }

    private static File dir(Context context) {
        File dir = new File(context.getNoBackupFilesDir(), "diagnostics");
        if (!dir.exists() && !dir.mkdirs()) Log.w("VyperiaLagSwitch", "Could not create diagnostics folder");
        return dir;
    }

    private static void write(File file, byte[] data) throws IOException {
        try (FileOutputStream output = new FileOutputStream(file)) {
            output.write(data);
        }
    }

    private static String read(File file, int limit) throws IOException {
        if (!file.isFile()) return "";
        try (FileInputStream input = new FileInputStream(file)) {
            return new String(bytes(input, limit), StandardCharsets.UTF_8);
        }
    }

    private static byte[] bytes(InputStream input, int limit) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int total = 0;
        while (total < limit) {
            int read = input.read(buffer, 0, Math.min(buffer.length, limit - total));
            if (read < 0) break;
            output.write(buffer, 0, read);
            total += read;
        }
        return output.toByteArray();
    }

    private static String stamp(long time) {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.US).format(new Date(time));
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    private Errors() {
    }
}
