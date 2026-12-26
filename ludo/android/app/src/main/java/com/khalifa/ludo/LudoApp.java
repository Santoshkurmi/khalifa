package com.khalifa.ludo;

import android.app.Application;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Keep the room independent of Activity and WebView recreation. */
public final class LudoApp extends Application {
    final Handler main = new Handler(Looper.getMainLooper());
    final ExecutorService disk = Executors.newSingleThreadExecutor();
    GameStore store;
    private Lan lan;
    Room room;
    Room.View latest;
    Room.Listener screen;
    String endpoint;
    private boolean foreground;
    private int generation;

    @Override public void onCreate() {
        super.onCreate();
        store = new GameStore(new File(getNoBackupFilesDir(), "games"));
        lan = new Lan(this);
    }

    Room start(boolean wifiHost, String address) {
        leave();
        endpoint = address;
        int session = generation;
        room = new Room(store, new Room.Listener() {
            private void deliver(Runnable callback) {
                main.post(() -> {
                    if (session == generation) callback.run();
                });
            }
            @Override public void changed(Room.View v) {
                deliver(() -> {
                    latest = v;
                    if (v.lost) stopHosting();
                    else if (v.hosting() && v.port > 0) lan.advertise(v.game, v.port);
                    if (screen != null) screen.changed(v);
                });
            }
            @Override public void message(String text) {
                deliver(() -> { if (screen != null) screen.message(text); });
            }
            @Override public void signal(Room.Signal s) {
                deliver(() -> { if (screen != null) screen.signal(s); });
            }
        });
        if (wifiHost) {
            try {
                startForegroundService(new Intent(this, HostService.class));
                foreground = true;
            } catch (RuntimeException denied) {
                if (screen != null) screen.message("Keep Ludo open while hosting. Background hosting is unavailable.");
            }
        }
        return room;
    }

    private void stopHosting() {
        lan.stop();
        if (foreground) stopService(new Intent(this, HostService.class));
        foreground = false;
    }

    void leave() {
        generation++;
        if (room != null) room.close();
        room = null;
        latest = null;
        endpoint = null;
        stopHosting();
    }
}
