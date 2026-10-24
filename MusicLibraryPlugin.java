package com.meuplayer.app;

import android.content.ContentUris;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.PermissionState;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.HashMap;

@CapacitorPlugin(
    name = "MusicLibrary",
    permissions = {
        @Permission(alias = "audio13", strings = { "android.permission.READ_MEDIA_AUDIO" }),
        @Permission(alias = "audioOld", strings = { "android.permission.READ_EXTERNAL_STORAGE" })
    }
)
public class MusicLibraryPlugin extends Plugin {

    /** Cache de albumId -> arquivo de capa ja extraido (evita repetir IO). */
    private final HashMap<Long, String> artCache = new HashMap<Long, String>();

    private String permAlias() {
        return Build.VERSION.SDK_INT >= 33 ? "audio13" : "audioOld";
    }

    @PluginMethod
    public void scan(PluginCall call) {
        if (getPermissionState(permAlias()) != PermissionState.GRANTED) {
            requestPermissionForAlias(permAlias(), call, "permResult");
        } else {
            doScan(call);
        }
    }

    @PermissionCallback
    private void permResult(PluginCall call) {
        if (getPermissionState(permAlias()) == PermissionState.GRANTED) {
            doScan(call);
        } else {
            call.reject("Permissão negada");
        }
    }

    private void doScan(PluginCall call) {
        JSArray items = new JSArray();
        String[] proj = {
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.DATA,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.ALBUM_ID
        };
        String sel = MediaStore.Audio.Media.DURATION + " > 30000 AND " + MediaStore.Audio.Media.IS_RINGTONE + " = 0 AND " + MediaStore.Audio.Media.IS_NOTIFICATION + " = 0 AND " + MediaStore.Audio.Media.IS_ALARM + " = 0";
        try (Cursor c = getContext().getContentResolver().query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, proj, sel, null,
                MediaStore.Audio.Media.TITLE + " ASC")) {
            if (c != null) {
                while (c.moveToNext()) {
                    JSObject o = new JSObject();
                    o.put("id", c.getLong(0));
                    o.put("title", c.getString(1));
                    o.put("artist", c.getString(2));
                    o.put("duration", c.getLong(3));
                    o.put("path", c.getString(4));
                    o.put("album", c.getString(5));
                    o.put("art", albumArt(c.getLong(6)));
                    items.put(o);
                }
            }
        } catch (Exception e) {
            call.reject("Erro ao ler músicas: " + e.getMessage());
            return;
        }
        JSObject ret = new JSObject();
        ret.put("items", items);
        call.resolve(ret);
    }

    /**
     * Extrai a capa de um album (MediaStore) para files/art/&lt;albumId&gt;.jpg.
     * Redimensiona para 512px (JPEG) para nao estourar memoria em bibliotecas
     * grandes. Retorna null quando o album nao tem capa.
     */
    private String albumArt(long albumId) {
        if (albumId <= 0) {
            return null;
        }
        if (artCache.containsKey(albumId)) {
            return artCache.get(albumId);
        }
        String out = null;
        try {
            File dir = new File(getContext().getFilesDir(), "art");
            if (!dir.exists()) {
                dir.mkdirs();
            }
            File dst = new File(dir, albumId + ".jpg");
            if (dst.exists() && dst.length() > 0) {
                out = dst.getAbsolutePath();
            } else {
                Uri uri = ContentUris.withAppendedId(
                        MediaStore.Audio.Albums.EXTERNAL_CONTENT_URI, albumId);
                Bitmap bmp = decodeScaled(uri, 512);
                if (bmp != null) {
                    FileOutputStream fos = new FileOutputStream(dst);
                    try {
                        bmp.compress(Bitmap.CompressFormat.JPEG, 86, fos);
                    } finally {
                        fos.close();
                    }
                    bmp.recycle();
                    out = dst.getAbsolutePath();
                }
            }
        } catch (Throwable ignored) {
            out = null;
        }
        artCache.put(albumId, out);
        return out;
    }

    /** Decodifica a capa ja reduzida (inSampleSize) para no maximo ~max px. */
    private Bitmap decodeScaled(Uri uri, int max) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            InputStream in = getContext().getContentResolver().openInputStream(uri);
            if (in == null) {
                return null;
            }
            BitmapFactory.decodeStream(in, null, o);
            in.close();
            int sample = 1;
            while (o.outWidth / sample > max || o.outHeight / sample > max) {
                sample *= 2;
            }
            BitmapFactory.Options o2 = new BitmapFactory.Options();
            o2.inSampleSize = sample;
            InputStream in2 = getContext().getContentResolver().openInputStream(uri);
            if (in2 == null) {
                return null;
            }
            Bitmap bmp = BitmapFactory.decodeStream(in2, null, o2);
            in2.close();
            return bmp;
        } catch (Throwable ignored) {
            return null;
        }
    }
}
