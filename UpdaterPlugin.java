package com.meuplayer.app;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.util.Base64;

import androidx.core.content.FileProvider;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/* Atualizador do app:
   - download(): baixa o APK em NATIVO (sem CORS - o fetch do WebView nao
     consegue ler a resposta do GitHub, que nao manda Access-Control-Allow-Origin)
   - install(): salva/usa o APK do cache e abre o instalador via FileProvider */
@CapacitorPlugin(name = "Updater")
public class UpdaterPlugin extends Plugin {

    private static final String UA =
            "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36";

    /** Baixa o APK para cacheDir/update.apk com evento de progresso. */
    @PluginMethod
    public void download(final PluginCall call) {
        final String url = call.getString("url");
        if (url == null || url.trim().isEmpty()) {
            call.reject("Link ausente");
            return;
        }

        new Thread(new Runnable() {
            @Override
            public void run() {
                HttpURLConnection conn = null;
                InputStream in = null;
                FileOutputStream fos = null;
                try {
                    Context ctx = getContext();
                    File f = new File(ctx.getCacheDir(), "update.apk");
                    if (f.exists()) f.delete();

                    conn = (HttpURLConnection) new URL(url.trim()).openConnection();
                    conn.setConnectTimeout(20000);
                    conn.setReadTimeout(60000);
                    conn.setRequestProperty("User-Agent", UA);
                    conn.setInstanceFollowRedirects(true);

                    int code = conn.getResponseCode();
                    if (code < 200 || code >= 300) {
                        call.reject("Falha no download (HTTP " + code + ")");
                        return;
                    }

                    long total = conn.getContentLengthLong();
                    long loaded = 0;
                    int lastPct = -1;
                    in = conn.getInputStream();
                    fos = new FileOutputStream(f);
                    byte[] buf = new byte[262144];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        fos.write(buf, 0, n);
                        loaded += n;
                        if (total > 0) {
                            int pct = (int) (loaded * 100 / total);
                            if (pct != lastPct) {
                                lastPct = pct;
                                JSObject p = new JSObject();
                                p.put("percent", pct);
                                p.put("loaded", loaded);
                                p.put("total", total);
                                notifyListeners("progress", p);
                            }
                        }
                    }
                    fos.close();
                    fos = null;
                    in.close();
                    in = null;
                    conn.disconnect();
                    conn = null;

                    if (f.length() == 0) {
                        f.delete();
                        call.reject("Download vazio");
                        return;
                    }

                    JSObject ret = new JSObject();
                    ret.put("path", f.getAbsolutePath());
                    ret.put("size", f.length());
                    call.resolve(ret);
                } catch (Exception e) {
                    try {
                        if (fos != null) fos.close();
                        if (in != null) in.close();
                        if (conn != null) conn.disconnect();
                    } catch (Exception ignored) { }
                    File f = new File(getContext().getCacheDir(), "update.apk");
                    if (f.exists()) f.delete();
                    String msg = e.getMessage();
                    call.reject("Erro ao baixar: "
                            + (msg != null ? msg : e.getClass().getSimpleName()));
                }
            }
        }, "updater-dl").start();
    }

    /**
     * Abre o instalador do Android para o APK baixado.
     * Aceita {b64} (legado/teste) ou nenhum parametro (usa cacheDir/update.apk).
     */
    @PluginMethod
    public void install(PluginCall call) {
        String b64 = call.getString("b64");
        File f;
        try {
            Context ctx = getContext();
            f = new File(ctx.getCacheDir(), "update.apk");
            if (b64 != null && !b64.isEmpty()) {
                byte[] data = Base64.decode(b64, Base64.DEFAULT);
                FileOutputStream out = new FileOutputStream(f);
                try {
                    out.write(data);
                } finally {
                    out.close();
                }
            } else if (!f.exists() || f.length() == 0) {
                call.reject("APK ainda nao foi baixado");
                return;
            }

            Uri uri = FileProvider.getUriForFile(ctx, ctx.getPackageName() + ".fileprovider", f);
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);

            JSObject r = new JSObject();
            r.put("path", f.getAbsolutePath());
            r.put("size", f.length());
            call.resolve(r);
        } catch (Exception e) {
            call.reject("instalar: " + e.getMessage());
        }
    }
}
