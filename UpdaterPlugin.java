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

/* Atualizador do app: recebe o APK em base64, salva no cache e abre o
   instalador do Android via FileProvider (mesmo caminho de "abrir arquivo"). */
@CapacitorPlugin(name = "Updater")
public class UpdaterPlugin extends Plugin {

    @PluginMethod
    public void install(PluginCall call) {
        String b64 = call.getString("b64");
        if (b64 == null || b64.isEmpty()) {
            call.reject("sem dados do APK");
            return;
        }
        try {
            Context ctx = getContext();
            byte[] data = Base64.decode(b64, Base64.DEFAULT);
            File f = new File(ctx.getCacheDir(), "update.apk");
            FileOutputStream out = new FileOutputStream(f);
            out.write(data);
            out.close();

            Uri uri = FileProvider.getUriForFile(ctx, ctx.getPackageName() + ".fileprovider", f);
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);

            JSObject r = new JSObject();
            r.put("path", f.getAbsolutePath());
            r.put("size", data.length);
            call.resolve(r);
        } catch (Exception e) {
            call.reject("instalar: " + e.getMessage());
        }
    }
}
