package com.meuplayer.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.AudioAttributes;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Mini player na barra de notificacoes.
 * - show({title, sub, playing, art, pos, dur}): monta a notificacao com MediaStyle + MediaSession
 * - progress({pos, dur, playing}): atualiza a barra de progresso sem reconstruir a notificacao
 * - hide(): remove notificacao/servico
 * - Evento "action" ({act: prev|toggle|next|stop|seek}) vindo dos botoes da notificacao.
 * Tudo com classes do framework (API 21+), sem dependencias extras.
 */
@CapacitorPlugin(name = "MediaNotification")
public class MediaNotificationPlugin extends Plugin {

    static final String CH_ID = "meuplayer_media";
    static final int NOTIF_ID = 101;
    private static final String ACT = "com.meuplayer.action.";

    /** Referencia para o receiver estatico alcancar a instancia ativa. */
    private static volatile MediaNotificationPlugin active;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final BroadcastReceiver receiver = new ActionReceiver();
    private MediaSession session;
    private boolean receiverOn = false;
    private String artKey = null;
    private Bitmap artBmp = null;
    private int artSeq = 0;
    // Estado corrente para progress() atualizar metadata sem re-receber tudo
    private String lastTitle = "Meu Player";
    private String lastSub = "";
    private long lastDur = 0;
    private long lastPos = 0;
    private boolean durChanged = false;

    @Override
    public void load() {
        active = this;
        IntentFilter f = new IntentFilter();
        f.addAction(ACT + "prev");
        f.addAction(ACT + "toggle");
        f.addAction(ACT + "next");
        f.addAction(ACT + "stop");
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                getContext().registerReceiver(receiver, f, Context.RECEIVER_NOT_EXPORTED);
            } else {
                getContext().registerReceiver(receiver, f);
            }
            receiverOn = true;
        } catch (Exception ignored) { }
    }

    @Override
    protected void handleOnDestroy() {
        // Activity morrendo: sem WebView nao ha audio - limpa notificacao/servico
        try { cancelAll(); } catch (Exception ignored) { }
        try {
            if (receiverOn) {
                getContext().unregisterReceiver(receiver);
                receiverOn = false;
            }
        } catch (Exception ignored) { }
        try {
            if (session != null) {
                session.setActive(false);
                session.release();
                session = null;
            }
        } catch (Exception ignored) { }
        active = null;
        super.handleOnDestroy();
    }

    /* ============================== API para o JS ============================== */

    @PluginMethod
    public void show(final PluginCall call) {
        final String title = call.getString("title", "Meu Player");
        final String sub = call.getString("sub", "");
        final String art = call.getString("art", "");
        final Boolean p = call.getBoolean("playing");
        final boolean playing = p != null && p;
        final Double _pos = call.getDouble("pos");
        final Double _dur = call.getDouble("dur");
        final long posMs = (_pos != null && _pos > 0) ? (long) (double) _pos : 0L;
        final long durMs = (_dur != null && _dur > 0) ? (long) (double) _dur : 0L;
        lastTitle = title;
        lastSub = sub;
        lastDur = durMs;
        lastPos = posMs;

        // Android 13+: permissao de notificacao em execucao
        boolean granted = true;
        if (Build.VERSION.SDK_INT >= 33) {
            granted = getContext().checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                    == PackageManager.PERMISSION_GRANTED;
            if (!granted) {
                main.post(new Runnable() {
                    @Override public void run() {
                        try {
                            if (getActivity() != null) {
                                getActivity().requestPermissions(
                                        new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 901);
                            }
                        } catch (Exception ignored) { }
                    }
                });
                JSObject r0 = new JSObject();
                r0.put("granted", false);
                call.resolve(r0);
                return;
            }
        }

        final int seq = ++artSeq;
        if (art == null || art.isEmpty()) {
            artKey = null;
            artBmp = null;
            main.post(new Runnable() {
                @Override public void run() { post(title, sub, playing, null, posMs, durMs); }
            });
        } else if (art.equals(artKey)) {
            final Bitmap cached = artBmp;
            main.post(new Runnable() {
                @Override public void run() { post(title, sub, playing, cached, posMs, durMs); }
            });
        } else {
            new Thread(new Runnable() {
                @Override public void run() {
                    Bitmap bmp = loadArt(getContext(), art);
                    artKey = art;
                    artBmp = bmp;
                    if (seq == artSeq) {
                        main.post(new Runnable() {
                            @Override public void run() { post(title, sub, playing, bmp, posMs, durMs); }
                        });
                    }
                }
            }, "mn-art").start();
        }

        JSObject r = new JSObject();
        r.put("granted", true);
        call.resolve(r);
    }

    /**
     * progress({pos, dur, playing}): atualiza somente a MediaSession (barra de progresso
     * da notificacao). Nao refaz a notificacao nem recarrega a capa - chamado ~1x/s.
     */
    @PluginMethod
    public void progress(final PluginCall call) {
        final Double _pos = call.getDouble("pos");
        final Double _dur = call.getDouble("dur");
        final Boolean p = call.getBoolean("playing");
        final boolean playing = p != null && p;
        if (_pos != null && _pos >= 0) lastPos = (long) (double) _pos;
        if (_dur != null && _dur > 0 && (long) (double) _dur != lastDur) {
            lastDur = (long) (double) _dur;
            durChanged = true;
        }
        final long pos = lastPos;
        main.post(new Runnable() {
            @Override public void run() {
                if (session == null) return;
                try {
                    if (durChanged) {
                        durChanged = false;
                        applyMeta(artBmp);
                    }
                    session.setPlaybackState(buildState(playing, pos));
                } catch (Exception ignored) { }
            }
        });
        call.resolve();
    }

    @PluginMethod
    public void hide(final PluginCall call) {
        main.post(new Runnable() {
            @Override public void run() { cancelAll(); }
        });
        call.resolve();
    }

    /* ============================== Internos ============================== */

    private NotificationManager nm() {
        return (NotificationManager) getContext().getSystemService(Context.NOTIFICATION_SERVICE);
    }

    static void ensureChannel(Context ctx) {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel ch = nm.getNotificationChannel(CH_ID);
        if (ch == null) {
            ch = new NotificationChannel(CH_ID, "Reprodução de música", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Mini player com controles de reprodução");
            ch.setShowBadge(false);
            ch.setSound(null, new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build());
            nm.createNotificationChannel(ch);
        }
    }

    private void post(String title, String sub, boolean playing, Bitmap art, long posMs, long durMs) {
        try {
            ensureChannel(getContext());
            ensureSession(title, sub, playing, art, posMs, durMs);

            int icon = getContext().getApplicationInfo().icon;
            if (icon == 0) icon = android.R.drawable.ic_media_play;

            Notification.Builder b;
            if (Build.VERSION.SDK_INT >= 26) {
                b = new Notification.Builder(getContext(), CH_ID);
            } else {
                b = new Notification.Builder(getContext());
                b.setPriority(Notification.PRIORITY_LOW);
            }
            b.setSmallIcon(icon)
                    .setContentTitle(title)
                    .setContentText(sub)
                    .setColor(0xFF25D0FF)
                    .setVisibility(Notification.VISIBILITY_PUBLIC)
                    .setOngoing(false)
                    .setOnlyAlertOnce(true)
                    .setShowWhen(false)
                    .setContentIntent(launchPI())
                    .setDeleteIntent(actionPI("stop"))
                    .setStyle(new Notification.MediaStyle()
                            .setMediaSession(session.getSessionToken())
                            .setShowActionsInCompactView(0, 1, 2))
                    .addAction(new Notification.Action.Builder(
                            android.R.drawable.ic_media_previous, "Anterior", actionPI("prev")).build())
                    .addAction(new Notification.Action.Builder(
                            playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                            playing ? "Pausar" : "Tocar", actionPI("toggle")).build())
                    .addAction(new Notification.Action.Builder(
                            android.R.drawable.ic_media_next, "Próxima", actionPI("next")).build());
            if (art != null) b.setLargeIcon(art);
            Notification n = b.build();

            nm().notify(NOTIF_ID, n);

            // Foreground service segura o processo vivo com a tela apagada
            if (!PlaybackService.running) {
                Intent si = new Intent(getContext(), PlaybackService.class);
                si.putExtra("notif", n);
                try {
                    if (Build.VERSION.SDK_INT >= 26) getContext().startForegroundService(si);
                    else getContext().startService(si);
                } catch (Exception ignored) { }
            }
        } catch (Exception ignored) { }
    }

    private void ensureSession(String title, String sub, boolean playing, Bitmap art, long posMs, long durMs) {
        lastPos = posMs;
        if (session == null) {
            try {
                session = new MediaSession(getContext(), "MeuPlayer");
                session.setCallback(new MediaSession.Callback() {
                    @Override public void onPlay() { emit("toggle"); }
                    @Override public void onPause() { emit("toggle"); }
                    @Override public void onSkipToNext() { emit("next"); }
                    @Override public void onSkipToPrevious() { emit("prev"); }
                    @Override public void onStop() { emit("stop"); }
                    @Override public void onSeekTo(long pos) {
                        lastPos = pos;
                        JSObject o = new JSObject();
                        o.put("act", "seek");
                        o.put("pos", pos);
                        notifyListeners("action", o);
                    }
                });
            } catch (Exception e) {
                session = null;
                return;
            }
        }
        try {
            applyMeta(art);
            session.setPlaybackState(buildState(playing, posMs));
            if (!session.isActive()) session.setActive(true);
        } catch (Exception ignored) { }
    }

    /** Monta a metadata com titulo/artista/capa e duração (ms) quando conhecida. */
    private void applyMeta(Bitmap art) {
        if (session == null) return;
        MediaMetadata.Builder md = new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, lastTitle)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, lastSub)
                .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, lastTitle);
        if (lastDur > 0) md.putLong(MediaMetadata.METADATA_KEY_DURATION, lastDur);
        if (art != null) md.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art);
        session.setMetadata(md.build());
    }

    /** PlaybackState com posicao real (ms) e acoes completas (inclui seek da barra). */
    private PlaybackState buildState(boolean playing, long posMs) {
        return new PlaybackState.Builder()
                .setState(playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED,
                        posMs, playing ? 1f : 0f)
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                        | PlaybackState.ACTION_PLAY_PAUSE
                        | PlaybackState.ACTION_SKIP_TO_NEXT
                        | PlaybackState.ACTION_SKIP_TO_PREVIOUS
                        | PlaybackState.ACTION_SEEK_TO
                        | PlaybackState.ACTION_STOP)
                .build();
    }

    private void cancelAll() {
        try { nm().cancel(NOTIF_ID); } catch (Exception ignored) { }
        try {
            if (session != null) session.setActive(false);
        } catch (Exception ignored) { }
        try {
            if (PlaybackService.running) {
                getContext().stopService(new Intent(getContext(), PlaybackService.class));
            }
        } catch (Exception ignored) { }
    }

    private PendingIntent launchPI() {
        try {
            Intent li = getContext().getPackageManager()
                    .getLaunchIntentForPackage(getContext().getPackageName());
            if (li != null) {
                li.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                return PendingIntent.getActivity(getContext(), 0, li,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            }
        } catch (Exception ignored) { }
        return null;
    }

    private PendingIntent actionPI(String name) {
        try {
            Intent i = new Intent(ACT + name);
            i.setClass(getContext(), ActionReceiver.class);
            return PendingIntent.getBroadcast(getContext(), name.hashCode(), i,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        } catch (Exception ignored) { }
        return null;
    }

    private void emit(String act) {
        JSObject o = new JSObject();
        o.put("act", act);
        notifyListeners("action", o);
    }

    /** Baixa (URL http), abre (content://) ou le (caminho /...) a capa e reduz para 512px. */
    private static Bitmap loadArt(Context ctx, String a) {
        try {
            if (a.startsWith("content://")) {
                InputStream in = ctx.getContentResolver().openInputStream(Uri.parse(a));
                if (in == null) return null;
                byte[] bytes = readAll(in);
                if (bytes == null || bytes.length > 4 * 1024 * 1024) return null;
                return fit(BitmapFactory.decodeByteArray(bytes, 0, bytes.length));
            }
            if (a.startsWith("http")) {
                HttpURLConnection c = (HttpURLConnection) new URL(a).openConnection();
                c.setConnectTimeout(10000);
                c.setReadTimeout(15000);
                c.setRequestProperty("User-Agent",
                        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/124.0.0.0 Safari/537.36");
                byte[] bytes = readAll(c.getInputStream());
                c.disconnect();
                if (bytes == null || bytes.length > 4 * 1024 * 1024) return null;
                return fit(BitmapFactory.decodeByteArray(bytes, 0, bytes.length));
            }
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(a, o);
            int sample = 1;
            while (o.outWidth / (sample * 2) >= 512 && o.outHeight / (sample * 2) >= 512) sample *= 2;
            BitmapFactory.Options o2 = new BitmapFactory.Options();
            o2.inSampleSize = sample;
            return fit(BitmapFactory.decodeFile(a, o2));
        } catch (Exception e) {
            return null;
        }
    }

    private static byte[] readAll(InputStream in) {
        try {
            try {
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
                return bo.toByteArray();
            } finally {
                in.close();
            }
        } catch (Exception e) {
            return null;
        }
    }

    private static Bitmap fit(Bitmap b) {
        if (b == null) return null;
        int max = 512;
        if (b.getWidth() <= max && b.getHeight() <= max) return b;
        float s = Math.min((float) max / b.getWidth(), (float) max / b.getHeight());
        Matrix m = new Matrix();
        m.postScale(s, s);
        Bitmap r = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
        if (r != b) b.recycle();
        return r;
    }

    /** Botoes da notificacao chegam aqui (PendingIntent explícito -> receiver dinâmico). */
    public static class ActionReceiver extends BroadcastReceiver {
        @Override
        public void onReceive(Context ctx, Intent intent) {
            MediaNotificationPlugin p = active;
            if (p == null || intent == null || intent.getAction() == null) return;
            String a = intent.getAction();
            final String act = a.endsWith("prev") ? "prev"
                    : a.endsWith("next") ? "next"
                    : a.endsWith("stop") ? "stop" : "toggle";
            if ("stop".equals(act)) {
                p.main.post(new Runnable() {
                    @Override public void run() { p.cancelAll(); }
                });
            }
            p.emit(act);
        }
    }
}
