package com.meuplayer.app;

import android.app.Notification;
import android.app.Service;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;

/**
 * Foreground service (tipo mediaPlayback) que mantem o processo vivo com a
 * tela apagada, para o audio continuar tocando em segundo plano.
 * Usa a MESMA notificacao (id 101) do MediaNotificationPlugin: os controles
 * continuam funcionando enquanto o servico roda.
 */
public class PlaybackService extends Service {

    public static volatile boolean running = false;

    @Override
    public void onCreate() {
        super.onCreate();
        running = true;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        Notification n = null;
        try {
            if (intent != null) {
                n = intent.getParcelableExtra("notif");
            }
        } catch (Exception ignored) { }

        if (n == null) {
            // Recuperacao defensiva: sempre precisa de uma notificacao valida
            try {
                MediaNotificationPlugin.ensureChannel(this);
                Notification.Builder b;
                if (Build.VERSION.SDK_INT >= 26) {
                    b = new Notification.Builder(this, MediaNotificationPlugin.CH_ID);
                } else {
                    b = new Notification.Builder(this);
                }
                n = b.setSmallIcon(android.R.drawable.ic_media_play)
                        .setContentTitle("Meu Player")
                        .build();
            } catch (Exception e) {
                stopSelf();
                return START_NOT_STICKY;
            }
        }
        try {
            startForeground(MediaNotificationPlugin.NOTIF_ID, n);
        } catch (Exception e) {
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
