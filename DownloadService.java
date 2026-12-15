package com.meuplayer.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.net.wifi.WifiManager;

/**
 * Servico em primeiro plano que mantem o download vivo com a tela bloqueada
 * ou o app em segundo plano: mostra a notificacao "Baixando X — 35%",
 * segura wake lock + wifi lock e impede o Android de matar o processo.
 */
public class DownloadService extends Service {

    private static final int ID = 7331;
    private static final String CH = "downloads";

    private static volatile DownloadService inst;
    private static volatile String sTitle = "Baixando…";
    private static volatile int sPct = -1;

    private NotificationManager nm;
    private PowerManager.WakeLock wl;
    private WifiManager.WifiLock wifi;

    @Override
    public void onCreate() {
        super.onCreate();
        inst = this;
        nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26 && nm != null) {
            nm.createNotificationChannel(new NotificationChannel(CH, "Downloads", NotificationManager.IMPORTANCE_LOW));
        }
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null) {
                wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MeuPlayer:download");
                wl.acquire();
            }
        } catch (Exception ignored) { }
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
            if (wm != null) {
                wifi = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "MeuPlayer:dl");
                wifi.acquire();
            }
        } catch (Exception ignored) { }
        startAsForeground();
    }

    private void startAsForeground() {
        Notification n = build();
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(ID, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(ID, n);
            }
        } catch (Exception e) {
            try { startForeground(ID, n); } catch (Exception ignored) { }
        }
    }

    private Notification build() {
        Intent i = new Intent(this, MainActivity.class);
        i.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int fl = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) fl |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pi = PendingIntent.getActivity(this, 0, i, fl);

        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            b = new Notification.Builder(this, CH);
        } else {
            b = new Notification.Builder(this);
        }
        String t = sTitle;
        int p = sPct;
        String txt = p >= 0 ? (t + " — " + p + "%") : t;
        b.setSmallIcon(R.mipmap.ic_launcher)
         .setContentTitle("Meu Player")
         .setContentText(txt)
         .setStyle(new Notification.BigTextStyle().bigText(txt))
         .setOngoing(true)
         .setOnlyAlertOnce(true)
         .setContentIntent(pi)
         .setProgress(100, Math.max(p, 0), p < 0);
        return b.build();
    }

    /** Chamado pelo plugin quando um download comeca. */
    public static void begin(Context c, String title) {
        if (title != null && !title.isEmpty()) sTitle = title;
        sPct = -1;
        try {
            c.startForegroundService(new Intent(c, DownloadService.class));
        } catch (Exception e) {
            try { c.startService(new Intent(c, DownloadService.class)); } catch (Exception ignored) { }
        }
    }

    /** Atualiza notificacao (titulo + porcentagem). Chamado da thread do download. */
    public static void tick(String title, int pct) {
        if (title != null && !title.isEmpty()) sTitle = title;
        if (pct >= 0 && pct <= 100) sPct = pct;
        DownloadService s = inst;
        if (s != null && s.nm != null) {
            try { s.nm.notify(ID, s.build()); } catch (Exception ignored) { }
        }
    }

    /** Nenhum download ativo: derruba o servico e libera as locks. */
    public static void end() {
        DownloadService s = inst;
        if (s == null) return;
        try { s.stopForeground(true); } catch (Exception ignored) { }
        try { s.stopSelf(); } catch (Exception ignored) { }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        inst = this;
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        inst = null;
        try { if (wl != null && wl.isHeld()) wl.release(); } catch (Exception ignored) { }
        try { if (wifi != null && wifi.isHeld()) wifi.release(); } catch (Exception ignored) { }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
