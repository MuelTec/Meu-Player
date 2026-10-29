package com.meuplayer.app;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import org.schabi.newpipe.extractor.Image;
import org.schabi.newpipe.extractor.InfoItem;
import org.schabi.newpipe.extractor.NewPipe;
import org.schabi.newpipe.extractor.ServiceList;
import org.schabi.newpipe.extractor.StreamingService;
import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.downloader.Request;
import org.schabi.newpipe.extractor.downloader.Response;
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException;
import org.schabi.newpipe.extractor.search.SearchExtractor;
import org.schabi.newpipe.extractor.search.SearchInfo;
import org.schabi.newpipe.extractor.stream.AudioStream;
import org.schabi.newpipe.extractor.stream.DeliveryMethod;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;

import com.getcapacitor.JSArray;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

@CapacitorPlugin(name = "YouTubeDownload")
public class YouTubeDownloadPlugin extends Plugin {

    private static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";

    private static final Object INIT_LOCK = new Object();
    private static volatile boolean inited = false;

    private static void ensureInit() {
        if (!inited) {
            synchronized (INIT_LOCK) {
                if (!inited) {
                    NewPipe.init(new HttpDownloader());
                    inited = true;
                }
            }
        }
    }

    /**
     * Resolve o link e baixa o melhor stream de audio para o armazenamento
     * interno do app (files/music/<videoId>.<ext>).
     * Emite o evento "progress" (percent/loaded/total) durante o download.
     */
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
                File out = null;
                try {
                    ensureInit();

                    StreamInfo info = StreamInfo.getInfo(url.trim());
                    AudioStream best = pickAudio(info.getAudioStreams());
                    if (best == null) {
                        call.reject("Nenhum audio disponivel para este link");
                        return;
                    }
                    String content = best.getContent();
                    if (content == null || content.isEmpty()) {
                        call.reject("URL do audio indisponivel");
                        return;
                    }

                    String vid = (info.getId() != null && !info.getId().isEmpty())
                            ? info.getId()
                            : ("yt" + System.currentTimeMillis());
                    String ext = "m4a";
                    try {
                        if (best.getFormat() != null && best.getFormat().getSuffix() != null) {
                            ext = best.getFormat().getSuffix();
                        }
                    } catch (Exception ignored) { }

                    File dir = new File(getContext().getFilesDir(), "music");
                    if (!dir.exists()) {
                        dir.mkdirs();
                    }
                    out = new File(dir, vid + "." + ext);
                    if (out.exists()) {
                        out.delete();
                    }

                    HttpURLConnection conn = (HttpURLConnection) new URL(content).openConnection();
                    conn.setConnectTimeout(20000);
                    conn.setReadTimeout(30000);
                    conn.setRequestProperty("User-Agent", UA);
                    conn.setInstanceFollowRedirects(true);

                    int code = conn.getResponseCode();
                    if (code < 200 || code >= 300) {
                        conn.disconnect();
                        call.reject("Falha no download (HTTP " + code + ")");
                        return;
                    }

                    long total = conn.getContentLengthLong();
                    long loaded = 0;
                    int lastPct = -1;
                    try {
                        InputStream in = conn.getInputStream();
                        try {
                            FileOutputStream fos = new FileOutputStream(out);
                            try {
                                byte[] buf = new byte[65536];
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
                            } finally {
                                fos.close();
                            }
                        } finally {
                            in.close();
                        }
                    } finally {
                        conn.disconnect();
                    }

                    if (out.length() == 0) {
                        out.delete();
                        call.reject("Download vazio");
                        return;
                    }

                    JSObject ret = new JSObject();
                    ret.put("id", info.getId());
                    ret.put("title", info.getName());
                    ret.put("uploader", info.getUploaderName());
                    ret.put("duration", info.getDuration());
                    ret.put("path", out.getAbsolutePath());
                    ret.put("size", out.length());
                    ret.put("thumb", bestThumb(info));
                    call.resolve(ret);
                } catch (Exception e) {
                    if (out != null && out.exists() && out.length() == 0) {
                        out.delete();
                    }
                    String msg = e.getMessage();
                    call.reject("Erro ao baixar: "
                            + (msg != null ? msg : e.getClass().getSimpleName()));
                }
            }
        }, "yt-download").start();
    }

    /**
     * Resolve o link e devolve a URL direta do melhor stream de audio
     * SEM baixar o arquivo - usado para tocar musicas do YouTube direto
     * no <audio> do app (funciona em segundo plano).
     * Retorna: {url, id, title, duration}
     */
    @PluginMethod
    public void resolve(final PluginCall call) {
        final String url = call.getString("url");
        if (url == null || url.trim().isEmpty()) {
            call.reject("Link ausente");
            return;
        }

        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    ensureInit();

                    StreamInfo info = StreamInfo.getInfo(url.trim());
                    AudioStream best = pickAudio(info.getAudioStreams());
                    if (best == null) {
                        call.reject("Nenhum audio disponivel para este link");
                        return;
                    }
                    String content = best.getContent();
                    if (content == null || content.isEmpty()) {
                        call.reject("URL do audio indisponivel");
                        return;
                    }

                    JSObject ret = new JSObject();
                    ret.put("url", content);
                    ret.put("id", info.getId());
                    ret.put("title", info.getName());
                    ret.put("duration", info.getDuration());
                    call.resolve(ret);
                } catch (Exception e) {
                    String msg = e.getMessage();
                    call.reject("Erro ao resolver: "
                            + (msg != null ? msg : e.getClass().getSimpleName()));
                }
            }
        }, "yt-resolve").start();
    }

    /** Busca no YouTube e retorna itens (titulo, url, canal, duracao, thumb). */
    @PluginMethod
    public void search(final PluginCall call) {
        final String q = call.getString("query");
        if (q == null || q.trim().isEmpty()) {
            call.reject("Busca vazia");
            return;
        }

        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    ensureInit();

                    StreamingService service = ServiceList.YouTube;
                    SearchExtractor extractor = service.getSearchExtractor(q.trim());
                    extractor.fetchPage();
                    SearchInfo info = SearchInfo.getInfo(extractor);

                    JSArray arr = new JSArray();
                    List<InfoItem> items = info.getRelatedItems();
                    if (items != null) {
                        for (InfoItem it : items) {
                            if (it == null || it.getUrl() == null) {
                                continue;
                            }
                            JSObject o = new JSObject();
                            o.put("title", it.getName());
                            o.put("url", it.getUrl());
                            o.put("kind", "other");
                            try {
                                List<Image> th = it.getThumbnails();
                                if (th != null && !th.isEmpty()) {
                                    Image img = th.get(th.size() - 1);
                                    if (img != null) {
                                        o.put("thumb", img.getUrl());
                                    }
                                }
                            } catch (Exception ignored) { }
                            if (it instanceof StreamInfoItem) {
                                StreamInfoItem s = (StreamInfoItem) it;
                                o.put("kind", "video");
                                o.put("uploader", s.getUploaderName());
                                o.put("duration", s.getDuration());
                            }
                            arr.put(o);
                        }
                    }

                    JSObject ret = new JSObject();
                    ret.put("items", arr);
                    call.resolve(ret);
                } catch (Exception e) {
                    String msg = e.getMessage();
                    call.reject("Erro na busca: "
                            + (msg != null ? msg : e.getClass().getSimpleName()));
                }
            }
        }, "yt-search").start();
    }

    /** Maior thumbnail disponivel do stream (ou string vazia). */
    private static String bestThumb(StreamInfo info) {
        try {
            List<Image> th = info.getThumbnails();
            if (th != null && !th.isEmpty()) {
                Image img = th.get(th.size() - 1);
                if (img != null && img.getUrl() != null && !img.getUrl().isEmpty()) {
                    return img.getUrl();
                }
            }
        } catch (Exception ignored) { }
        return "";
    }

    /** Escolhe o melhor audio: progressivo, maior bitrate, prefere m4a sobre webm. */
    private static AudioStream pickAudio(List<AudioStream> streams) {
        if (streams == null || streams.isEmpty()) {
            return null;
        }
        AudioStream best = null;
        long bestScore = -1;
        for (AudioStream s : streams) {
            if (s == null) {
                continue;
            }
            try {
                if (s.getDeliveryMethod() != DeliveryMethod.PROGRESSIVE_HTTP) {
                    continue;
                }
            } catch (Exception ignored) { }
            String c;
            try {
                c = s.getContent();
            } catch (Exception e) {
                continue;
            }
            if (c == null || c.isEmpty()) {
                continue;
            }
            long score = s.getAverageBitrate();
            try {
                if (s.getFormat() != null
                        && "audio/mp4".equals(s.getFormat().getMimeType())) {
                    score += 50000;
                }
            } catch (Exception ignored) { }
            if (score > bestScore) {
                bestScore = score;
                best = s;
            }
        }
        return best;
    }

    /** Implementacao minima de Downloader (a lib nao traz uma pronta). */
    private static class HttpDownloader extends Downloader {
        @Override
        public Response execute(Request request) throws IOException, ReCaptchaException {
            HttpURLConnection conn = (HttpURLConnection) new URL(request.url()).openConnection();
            conn.setConnectTimeout(20000);
            conn.setReadTimeout(30000);
            conn.setRequestMethod(request.httpMethod());

            boolean hasUA = false;
            for (Map.Entry<String, List<String>> e : request.headers().entrySet()) {
                if (e.getKey() == null || e.getValue() == null || e.getValue().isEmpty()) {
                    continue;
                }
                if ("User-Agent".equalsIgnoreCase(e.getKey())) {
                    hasUA = true;
                }
                conn.setRequestProperty(e.getKey(), e.getValue().get(0));
            }
            if (!hasUA) {
                conn.setRequestProperty("User-Agent", UA);
            }

            byte[] data = request.dataToSend();
            if (data != null && data.length > 0) {
                conn.setDoOutput(true);
                OutputStream os = conn.getOutputStream();
                try {
                    os.write(data);
                } finally {
                    os.close();
                }
            }

            int code = conn.getResponseCode();
            InputStream stream = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            String body = "";
            if (stream != null) {
                try {
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = stream.read(buf)) > 0) {
                        bos.write(buf, 0, n);
                    }
                    body = bos.toString(StandardCharsets.UTF_8.name());
                } finally {
                    stream.close();
                }
            }
            String latest = (conn.getURL() != null) ? conn.getURL().toString() : request.url();
            return new Response(code, conn.getResponseMessage(), conn.getHeaderFields(), body, latest);
        }
    }
}
