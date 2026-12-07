package com.vyperia.lagswitch;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.net.VpnService;
import android.os.ParcelFileDescriptor;
import android.view.WindowManager;
import android.widget.Button;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowVpnService;
import org.robolectric.util.ReflectionHelpers;

import java.lang.reflect.Proxy;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {28, 34, 35}, shadows = StartupTest.BuilderShadow.class)
public class StartupTest {
    private ServiceController<LagSwitchService> ctrl;
    private LagSwitchService service;
    private SharedPreferences prefs;

    @Before
    public void setup() {
        prefs = RuntimeEnvironment.getApplication().getSharedPreferences("settings", Context.MODE_PRIVATE);
        prefs.edit().clear().commit();
        BuilderShadow.failure = null;
        BuilderShadow.attempts = 0;
        ShadowVpnService.setPrepareResult(null);
        ctrl = Robolectric.buildService(LagSwitchService.class).create();
        service = ctrl.get();
    }

    @After
    public void cleanup() {
        ctrl.destroy();
        ShadowLooper.idleMainLooper();
    }

    private void toggle() {
        service.onStartCommand(new Intent(LagSwitchService.ACTION_TOGGLE), 0, 1);
    }

    @Test
    public void rejectedVpnDoesNotCrashOrLeaveActiveState() {
        BuilderShadow.failure = new SecurityException("VPN denied by device policy");
        toggle();
        assertFalse(prefs.getBoolean("runtime_requested", true));
        assertFalse(prefs.getBoolean("runtime_active", true));
        assertTrue(prefs.getString("last_trace", "").contains("VPN denied by device policy"));
    }

    @Test
    public void unsupportedVpnConfigurationIsReported() {
        BuilderShadow.failure = new IllegalStateException("Cannot create interface");
        toggle();
        assertFalse(prefs.getBoolean("runtime_active", true));
        assertTrue(prefs.getString("last_trace", "").contains("Cannot create interface"));
    }

    @Test
    public void revokedPermissionNeverEstablishesTunnel() {
        ShadowVpnService.setPrepareResult(new Intent("vpn.permission"));
        toggle();
        assertEquals(0, BuilderShadow.attempts);
        assertFalse(prefs.getBoolean("runtime_requested", true));
        assertTrue(prefs.getString("last_error", "").contains("permission"));
    }

    @Test
    public void missingTargetNeverFallsBackToWholeDevice() {
        prefs.edit().putString("target_package", "missing.test.app").commit();
        toggle();
        assertEquals(0, BuilderShadow.attempts);
        assertFalse(prefs.getBoolean("runtime_active", true));
        assertTrue(prefs.getString("last_error", "").contains("no longer installed"));
    }

    @Test
    public void nullInterfaceReturnsOffAndReportsReason() {
        toggle();
        assertEquals(1, BuilderShadow.attempts);
        assertFalse(prefs.getBoolean("runtime_active", true));
        assertFalse(prefs.getBoolean("runtime_service", true));
        assertTrue(prefs.getString("last_error", "").contains("did not create"));
    }

    @Test
    public void settingsChangedDuringPauseStillResumeCycle() {
        prefs.edit().putBoolean("anti_timeout", true).putBoolean("reactivate", true)
                .putFloat("pause_time", 0.1f).commit();
        ReflectionHelpers.setField(service, "requestedActive", true);
        ReflectionHelpers.setField(service, "paused", true);
        service.onStartCommand(new Intent(LagSwitchService.ACTION_RELOAD), 0, 1);
        assertTrue(prefs.getBoolean("runtime_requested", false));
        ShadowLooper.idleMainLooper(150, java.util.concurrent.TimeUnit.MILLISECONDS);
        assertEquals(1, BuilderShadow.attempts);
        assertFalse(prefs.getBoolean("runtime_requested", true));
    }

    @Test
    @Config(sdk = {34, 35})
    public void displayQueryFailureUsesFallbackBounds() {
        WindowManager wm = (WindowManager) Proxy.newProxyInstance(WindowManager.class.getClassLoader(),
                new Class<?>[]{WindowManager.class}, (proxy, method, args) -> {
                    if (method.getName().equals("getCurrentWindowMetrics")) {
                        throw new UnsupportedOperationException("No visual context");
                    }
                    return null;
                });
        WindowManager.LayoutParams pos = new WindowManager.LayoutParams();
        pos.x = Integer.MAX_VALUE;
        pos.y = Integer.MAX_VALUE;
        ReflectionHelpers.setField(service, "windowManager", wm);
        ReflectionHelpers.setField(service, "overlay", new Button(service));
        ReflectionHelpers.setField(service, "overlayParams", pos);
        ReflectionHelpers.callInstanceMethod(service, "clampOverlayCoordinates");
        assertTrue(pos.x < RuntimeEnvironment.getApplication().getResources().getDisplayMetrics().widthPixels);
        assertTrue(pos.y < RuntimeEnvironment.getApplication().getResources().getDisplayMetrics().heightPixels);
    }

    @Test
    public void vpnPermissionScreenStaysAliveForResult() throws Exception {
        ActivityInfo info = service.getPackageManager().getActivityInfo(
                new android.content.ComponentName(service, VpnPermissionActivity.class), 0);
        assertEquals(0, info.flags & ActivityInfo.FLAG_NO_HISTORY);
    }

    @Test
    public void appearanceChangesDoNotRestartActiveVpn() {
        ReflectionHelpers.setField(service, "requestedActive", true);
        ReflectionHelpers.setField(service, "tunnelActive", true);
        service.onStartCommand(new Intent(LagSwitchService.ACTION_STYLE), 0, 1);
        assertEquals(0, BuilderShadow.attempts);
        assertTrue(prefs.getBoolean("runtime_active", false));
    }

    @Test
    public void openingSettingsKeepsOpacityAndFloatingPosition() throws Exception {
        prefs.edit().putBoolean("overlay_transparent", true).putInt("overlay_opacity", 27)
                .putInt("overlay_x", 123).putInt("overlay_y", 321)
                .putString("target_package", "missing.test.app").putString("target_label", "Saved app").commit();
        org.robolectric.android.controller.ActivityController<MainActivity> activity =
                Robolectric.buildActivity(MainActivity.class).create().start().resume().visible();
        try {
            java.util.concurrent.ExecutorService worker = ReflectionHelpers.getField(activity.get(), "appWorker");
            worker.submit(() -> {}).get(5, java.util.concurrent.TimeUnit.SECONDS);
            ShadowLooper.idleMainLooper();
            assertEquals(27, prefs.getInt("overlay_opacity", 0));
            assertEquals(123, prefs.getInt("overlay_x", 0));
            assertEquals(321, prefs.getInt("overlay_y", 0));
            assertEquals("missing.test.app", prefs.getString("target_package", ""));
        } finally {
            activity.pause().stop().destroy();
        }
    }

    @Implements(VpnService.Builder.class)
    public static class BuilderShadow {
        @org.robolectric.annotation.RealObject
        VpnService.Builder real;
        static RuntimeException failure;
        static int attempts;

        @Implementation
        protected VpnService.Builder addAddress(String address, int prefix) {
            return real;
        }

        @Implementation
        protected VpnService.Builder addRoute(String address, int prefix) {
            return real;
        }

        @Implementation
        protected VpnService.Builder addDisallowedApplication(String pkg) {
            return real;
        }

        @Implementation
        protected VpnService.Builder addAllowedApplication(String pkg) throws PackageManager.NameNotFoundException {
            throw new PackageManager.NameNotFoundException(pkg);
        }

        @Implementation
        protected ParcelFileDescriptor establish() {
            attempts++;
            if (failure != null) throw failure;
            return null;
        }
    }
}
