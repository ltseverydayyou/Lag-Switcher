package com.vyperia.lagswitch;

import android.app.Activity;
import android.content.Intent;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;

public class VpnPermissionActivity extends Activity {
    private static final int REQ_VPN = 2001;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Errors.init(this);
        if (savedInstanceState == null) requestVpnPermission();
    }

    private void requestVpnPermission() {
        try {
            Errors.event(this, "Requesting VPN permission from floating button or notification");
            Intent prepare = VpnService.prepare(this);
            if (prepare == null) {
                toggleLagSwitch();
                finish();
                return;
            }
            startActivityForResult(prepare, REQ_VPN);
        } catch (RuntimeException e) {
            Errors.report(this, "Android could not open VPN permission. Open the app and try again.", e);
            finish();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_VPN) return;
        if (resultCode == RESULT_OK) {
            Errors.event(this, "VPN permission granted from permission screen");
            toggleLagSwitch();
        } else {
            Errors.event(this, "VPN permission denied from permission screen");
            Errors.report(this, "VPN permission is required for the lag switch.", null);
        }
        finish();
    }

    private void toggleLagSwitch() {
        try {
            Intent intent = new Intent(this, LagSwitchService.class).setAction(LagSwitchService.ACTION_TOGGLE);
            startForegroundService(intent);
        } catch (RuntimeException e) {
            Errors.report(this, "Android blocked the service start. Open the app and try again.", e);
        }
    }
}
