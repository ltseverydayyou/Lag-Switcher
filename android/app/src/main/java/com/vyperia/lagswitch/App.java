package com.vyperia.lagswitch;

import android.app.Application;

public class App extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        Errors.init(this);
        new Thread(() -> Errors.collectExits(this), "VyperiaExitReports").start();
    }
}
