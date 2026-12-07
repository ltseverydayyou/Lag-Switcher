package com.vyperia.lagswitch;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class DiagnosticsActivity extends Activity {
    private static final int SAVE_TEXT = 4001;
    private static final int SAVE_ZIP = 4002;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private TextView report;
    private String current = "";
    private int refreshId;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.rgb(16, 11, 22));
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(18), dp(18), dp(32));
        scroll.addView(root);
        TextView title = text("Diagnostics", 26);
        title.setTypeface(title.getTypeface(), Typeface.BOLD);
        root.addView(title);
        root.addView(text("Saved crashes, VPN errors and device checks. Reports stay on this device until you copy or export them.", 14));
        addButton(root, "Refresh checks", this::refresh);
        addButton(root, "Copy diagnostics", () -> {
            String value = current.isEmpty() ? "Diagnostics are still loading." : current;
            if (value.length() > 90000) value = value.substring(0, 90000)
                    + "\n[Copy shortened. Export the ZIP for all saved reports.]";
            try {
                ClipboardManager clip = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                clip.setPrimaryClip(ClipData.newPlainText("Lag Switch diagnostics", value));
                toast("Diagnostics copied.");
            } catch (RuntimeException e) {
                toast("Could not copy. Export the report instead.");
            }
        });
        addButton(root, "Save text report", () -> save(false));
        addButton(root, "Export diagnostic ZIP", () -> save(true));
        root.addView(text("The ZIP includes recent crash reports, VPN failures, events and any native crash or ANR traces supplied by Android. The deepest exception and the last operation appear near the top of each report.", 13));
        addButton(root, "Open VPN settings", () -> openSettings(android.provider.Settings.ACTION_VPN_SETTINGS));
        addButton(root, "App settings", () -> {
            try {
                startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.parse("package:" + getPackageName())));
            } catch (RuntimeException e) {
                toast("App settings are unavailable on this device.");
            }
        });
        addButton(root, "Clear saved reports", () -> new AlertDialog.Builder(this)
                .setTitle("Clear saved reports?")
                .setMessage("This removes saved crashes, VPN errors and the recent event log from this app.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Clear", (dialog, which) -> worker.execute(() -> {
                    Errors.clearReports(this);
                    runOnUiThread(this::refresh);
                })).show());
        report = text("Loading diagnostics...", 12);
        report.setTypeface(Typeface.MONOSPACE);
        report.setTextIsSelectable(true);
        report.setPadding(0, dp(18), 0, 0);
        root.addView(report);
        setContentView(scroll);
        Insets.apply(scroll, root, 18, 32);
        refresh();
    }

    private void refresh() {
        int id = ++refreshId;
        worker.execute(() -> {
            Errors.collectExits(this);
            String value = Errors.info(this);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || id != refreshId) return;
                current = value;
                report.setText(value.length() > 48000 ? value.substring(0, 48000)
                        + "\n[Preview shortened. Export the report for the full text.]" : value);
            });
        });
    }

    private void save(boolean zip) {
        String time = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
        Intent save = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType(zip ? "application/zip" : "text/plain")
                .putExtra(Intent.EXTRA_TITLE, "VyperiaLagSwitch-diagnostics-" + time + (zip ? ".zip" : ".txt"));
        try {
            startActivityForResult(save, zip ? SAVE_ZIP : SAVE_TEXT);
        } catch (RuntimeException e) {
            toast("No file picker is available. Use Copy diagnostics instead.");
        }
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if ((request != SAVE_TEXT && request != SAVE_ZIP) || result != RESULT_OK || data == null || data.getData() == null) return;
        android.net.Uri uri = data.getData();
        worker.execute(() -> {
            try (OutputStream output = getContentResolver().openOutputStream(uri, "wt")) {
                if (output == null) throw new IOException("The selected location is not writable");
                if (request == SAVE_ZIP) Errors.bundle(this, output);
                else output.write(Errors.info(this).getBytes(StandardCharsets.UTF_8));
                runOnUiThread(() -> toast("Diagnostic report saved."));
            } catch (IOException | RuntimeException e) {
                runOnUiThread(() -> toast("Could not save report: " + e.getMessage()));
            }
        });
    }

    private void openSettings(String action) {
        try {
            startActivity(new Intent(action));
        } catch (RuntimeException e) {
            toast("These settings are unavailable on this device.");
        }
    }

    private void addButton(LinearLayout root, String label, Runnable action) {
        Button button = new Button(this);
        button.setAllCaps(false);
        button.setText(label);
        button.setTextColor(Color.WHITE);
        button.setBackgroundTintList(android.content.res.ColorStateList.valueOf(Color.rgb(147, 51, 234)));
        button.setOnClickListener(v -> action.run());
        LinearLayout.LayoutParams pos = new LinearLayout.LayoutParams(-1, dp(44));
        pos.topMargin = dp(8);
        root.addView(button, pos);
    }

    private TextView text(String value, int size) {
        TextView text = new TextView(this);
        text.setText(value);
        text.setTextSize(size);
        text.setTextColor(Color.rgb(244, 238, 250));
        return text;
    }

    private void toast(String message) {
        if (!isFinishing() && !isDestroyed()) Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }
}
