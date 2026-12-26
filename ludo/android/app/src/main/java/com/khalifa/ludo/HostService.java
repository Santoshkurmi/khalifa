package com.khalifa.ludo;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.os.IBinder;

/** Only active while this phone is hosting a LAN room. Never auto-start a paused save. */
public final class HostService extends Service {
    @Override public int onStartCommand(Intent intent, int flags, int id) {
        String channel = "rooms";
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(channel, "Wi-Fi games", NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, channel)
                .setSmallIcon(R.drawable.ic_grid)
                .setContentTitle("Hosting Ludo 3D")
                .setContentText("Tap to return to your Wi-Fi room.")
                .setContentIntent(open).setOngoing(true).build();
        LudoApp app = (LudoApp) getApplication();
        try {
            startForeground(1, n);
        } catch (RuntimeException denied) {
            if (app.screen != null) app.screen.message("Keep the game open while hosting.");
            stopSelf();
            return START_NOT_STICKY;
        }
        if (app.room == null) stopSelf();
        return START_NOT_STICKY;
    }

    @Override public void onTaskRemoved(Intent rootIntent) {
        ((LudoApp) getApplication()).leave();
        stopSelf();
    }
    @Override public IBinder onBind(Intent intent) { return null; }
}
