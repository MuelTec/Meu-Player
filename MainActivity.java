package com.meuplayer.app;

import android.os.Bundle;
import android.webkit.ValueCallback;
import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {
    @Override
    public void onCreate(Bundle savedInstanceState) {
        registerPlugin(MusicLibraryPlugin.class);
        registerPlugin(YouTubeDownloadPlugin.class);
        registerPlugin(MediaNotificationPlugin.class);
        super.onCreate(savedInstanceState);
    }

    /* Botao/gesto de voltar do Android: navega dentro do app (fecha sheet,
       player, painel, busca ou visao) antes de fechar a activity. */
    @Override
    public void onBackPressed() {
        try {
            if (getBridge() != null && getBridge().getWebView() != null) {
                getBridge().getWebView().evaluateJavascript(
                    "window.__back?window.__back():'0'",
                    new ValueCallback<String>() {
                        @Override
                        public void onReceiveValue(String v) {
                            if (!"\"1\"".equals(v)) {
                                reallyBack();
                            }
                        }
                    }
                );
                return;
            }
        } catch (Exception ignored) { }
        super.onBackPressed();
    }

    private void reallyBack() {
        super.onBackPressed();
    }
}
