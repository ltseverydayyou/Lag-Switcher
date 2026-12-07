package com.vyperia.lagswitch;

import android.content.Context;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipInputStream;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {28, 34})
public class DiagnosticsTest {
    private Context app;

    @Before
    public void setup() {
        app = RuntimeEnvironment.getApplication();
        app.getSharedPreferences("settings", 0).edit().clear().commit();
        Errors.clearReports(app);
    }

    @After
    public void cleanup() {
        Errors.clearReports(app);
    }

    @Test
    public void retryKeepsOriginalCrashCauseAndFailureStage() {
        Errors.event(app, "Establishing VPN interface");
        Errors.saveCrash(app, "main", new RuntimeException("Service startup failed",
                new SecurityException("VPN permission was revoked")));
        Errors.clear(app);
        String report = Errors.info(app);
        assertTrue(report.contains("Root cause: java.lang.SecurityException: VPN permission was revoked"));
        assertTrue(report.contains("Stage: Establishing VPN interface"));
        assertTrue(report.contains("Uncaught exception on thread main"));
        assertFalse(app.getSharedPreferences("settings", 0).getBoolean("runtime_active", true));
    }

    @Test
    public void uncaughtHandlerSavesReportAndDelegatesToAndroid() {
        Thread.UncaughtExceptionHandler old = Thread.getDefaultUncaughtExceptionHandler();
        AtomicInteger calls = new AtomicInteger();
        try {
            Thread.setDefaultUncaughtExceptionHandler((thread, error) -> calls.incrementAndGet());
            ReflectionHelpers.setStaticField(Errors.class, "installed", false);
            Errors.init(app);
            Thread.getDefaultUncaughtExceptionHandler().uncaughtException(Thread.currentThread(),
                    new IllegalStateException("test startup exception"));
            assertEquals(1, calls.get());
            assertTrue(Errors.info(app).contains("test startup exception"));
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(old);
            ReflectionHelpers.setStaticField(Errors.class, "installed", true);
        }
    }

    @Test
    public void exportedBundleContainsReportAndEventHistory() throws Exception {
        Errors.event(app, "Requesting VPN permission");
        Errors.report(app, "Cannot start VPN", new IllegalStateException("interface rejected"));
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        Errors.bundle(app, output);
        boolean summary = false, log = false, failure = false;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(output.toByteArray()))) {
            java.util.zip.ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (entry.getName().equals("diagnostics.txt")) summary = true;
                if (entry.getName().equals("events.log")) log = true;
                if (entry.getName().startsWith("error-")) failure = true;
            }
        }
        assertTrue(summary && log && failure);
    }

    @Test
    public void oldReportsAreBoundedAndClearRemovesCrashData() {
        for (int i = 0; i < 12; i++) Errors.saveCrash(app, "worker-" + i, new RuntimeException("failure-" + i));
        File folder = new File(app.getNoBackupFilesDir(), "diagnostics");
        File[] files = folder.listFiles((dir, name) -> name.startsWith("crash-"));
        assertNotNull(files);
        assertTrue(files.length > 0 && files.length <= 5);
        Errors.clearReports(app);
        assertFalse(Errors.info(app).contains("failure-"));
    }
}
