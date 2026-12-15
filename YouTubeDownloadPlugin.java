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

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

@CapacitorPlugin(name = "YouTubeDownload")
public class YouTubeDownloadPlugin extends Plugin {

    private static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";

    private static final Object INIT_LOCK = new Object();
    private static volatile boolean inited = false;

    /* Downloads ativos (servico em primeiro plano so cai quando zerar) */
    private static final AtomicInteger ACTIVE = new AtomicInteger(0);
    private static final Set<String> ACTIVE_VIDS =
            Collections.synchronizedSet(new HashSet<String>());
    /* Fila persistente: registra/retoma downloads mesmo com o app fechado */
    private static final Object QUEUE_LOCK = new Object();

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
     * - baixa em8 faixas paralelas (Range) e volta pra1 conexao se falhar
     * - roda com servico em primeiro plano (notificacao + wake lock)
     * - persiste a fila em queue.json pra registrar/retomar com o app fechado
     * Emite o evento "progress" (percent/loaded/total) durante o download.
     */
    @PluginMethod
    public void download(final PluginCall call) {
        final String url = call.getString("url");
        if (url == null || url.trim().isEmpty()) {
            call.reject("Link ausente");
            return;
        }

        final Context ctx = getContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                File part = null;
                String vid = null;
                boolean counted = false;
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

                    vid = (info.getId() != null && !info.getId().isEmpty())
                            ? info.getId()
                            : ("yt" + System.currentTimeMillis());
                    String ext = "m4a";
                    try {
                        if (best.getFormat() != null && best.getFormat().getSuffix() != null) {
                            ext = best.getFormat().getSuffix();
                        }
                    } catch (Exception ignored) { }

                    String title = info.getName();
                    String uploader = info.getUploaderName();
                    long duration = info.getDuration();
                    String thumb = bestThumb(info);

                    File dir = new File(ctx.getFilesDir(), "music");
                    if (!dir.exists()) {
                        dir.mkdirs();
                    }
                    File out = new File(dir, vid + "." + ext);
                    part = new File(dir, vid + "." + ext + ".part");
                    part.delete();

                    queuePut(ctx, vid, url.trim(), title, uploader, duration, thumb, ext);
                    ACTIVE_VIDS.add(vid);
                    counted = true;
                    if (ACTIVE.getAndIncrement() == 0) {
                        DownloadService.begin(ctx, title);
                    }

                    final String fTitle = title;
                    final AtomicLong lastPct = new AtomicLong(-1);
                    ProgressCb cb = new ProgressCb() {
                        @Override
                        public void onProgress(long loaded, long total) {
                            if (total <= 0) return;
                            long pct = loaded * 100 / total;
                            if (pct == lastPct.getAndSet(pct)) return;
                            DownloadService.tick(fTitle, (int) pct);
                            JSObject p = new JSObject();
                            p.put("percent", pct);
                            p.put("loaded", loaded);
                            p.put("total", total);
                            notifyListeners("progress", p);
                        }
                    };

                    boolean ok = downloadAudio(content, part, cb);
                    if (!ok || !part.exists() || part.length() == 0) {
                        part.delete();
                        queueFail(ctx, vid);
                        call.reject("Falha no download");
                        return;
                    }
                    if (out.exists()) {
                        out.delete();
                    }
                    if (!part.renameTo(out)) {
                        part.delete();
                        queueFail(ctx, vid);
                        call.reject("Falha ao salvar o arquivo");
                        return;
                    }

                    JSObject ret = new JSObject();
                    ret.put("id", info.getId());
                    ret.put("title", title);
                    ret.put("uploader", uploader);
                    ret.put("duration", duration);
                    ret.put("path", out.getAbsolutePath());
                    ret.put("size", out.length());
                    ret.put("thumb", thumb);
                    call.resolve(ret);
                } catch (Exception e) {
                    if (part != null && part.exists()) {
                        part.delete();
                    }
                    if (vid != null) {
                        queueFail(ctx, vid);
                    }
                    String msg = e.getMessage();
                    call.reject("Erro ao baixar: "
                            + (msg != null ? msg : e.getClass().getSimpleName()));
                } finally {
                    if (counted) {
                        if (vid != null) ACTIVE_VIDS.remove(vid);
                        if (ACTIVE.decrementAndGet() <= 0) {
                            ACTIVE.set(0);
                            DownloadService.end();
                        }
                    }
                }
            }
        }, "yt-download").start();
    }

    /**
     * Devolve os downloads da fila que o app ainda nao registrou:
     * state=done (arquivo pronto, so importar) ou state=todo (refazer).
     * Tambem descarta entradas que ja falharam3 vezes.
     */
    @PluginMethod
    public void pending(final PluginCall call) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Context ctx = getContext();
                    JSONObject root = readQueue(ctx);
                    File dir = new File(ctx.getFilesDir(), "music");
                    JSONArray arr = new JSONArray();
                    Iterator<String> it = root.keys();
                    List<String> drop = new ArrayList<String>();
                    while (it.hasNext()) {
                        String v = it.next();
                        JSONObject o = root.optJSONObject(v);
                        if (o == null) { drop.add(v); continue; }
                        String ext = o.optString("ext", "m4a");
                        File f = new File(dir, v + "." + ext);
                        JSObject j = new JSObject();
                        j.put("vid", v);
                        j.put("title", o.optString("title"));
                        j.put("uploader", o.optString("uploader"));
                        j.put("duration", o.optLong("duration", 0));
                        j.put("thumb", o.optString("thumb"));
                        j.put("url", o.optString("url"));
                        if (f.exists() && f.length() > 0) {
                            j.put("state", "done");
                            j.put("path", f.getAbsolutePath());
                        } else if (o.optInt("fails", 0) >= 3 || ACTIVE_VIDS.contains(v)) {
                            if (o.optInt("fails", 0) >= 3) { drop.add(v); continue; }
                            continue;   /* baixando agora: nao mexe */
                        } else {
                            j.put("state", "todo");
                        }
                        arr.put(j);
                    }
                    for (int i = 0; i < drop.size(); i++) {
                        root.remove(drop.get(i));
                    }
                    if (!drop.isEmpty()) writeQueue(ctx, root);

                    JSObject ret = new JSObject();
                    ret.put("items", arr);
                    call.resolve(ret);
                } catch (Exception e) {
                    String msg = e.getMessage();
                    call.reject("pending: " + (msg != null ? msg : e.getClass().getSimpleName()));
                }
            }
        }, "yt-pending").start();
    }

    /** Confirma que o JS ja registrou a musica: tira da fila persistente. */
    @PluginMethod
    public void ack(final PluginCall call) {
        String vid = call.getString("vid");
        if (vid != null && !vid.isEmpty()) {
            queueAck(getContext(), vid);
        }
        JSObject ret = new JSObject();
        ret.put("ok", true);
        call.resolve(ret);
    }

    /* ===== Download:8 faixas paralelas com fallback pra1 conexao ===== */

    private interface ProgressCb { void onProgress(long loaded, long total); }

    private static HttpURLConnection openConn(String content) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(content).openConnection();
        c.setConnectTimeout(20000);
        c.setReadTimeout(30000);
        c.setRequestProperty("User-Agent", UA);
        c.setRequestProperty("Accept-Encoding", "identity");
        c.setInstanceFollowRedirects(true);
        return c;
    }

    /**
     * O CDN do YouTube limita a velocidade POR CONEXAO: com8 faixas (Range)
     * o download costuma ficar de5 a10x mais rapido. Se o servidor nao
     * aceitar Range ou algo falhar, cai no stream unico de sempre.
     */
    private boolean downloadAudio(String content, File out, ProgressCb cb) throws Exception {
        long total = -1;
        boolean canRange = false;
        try {
            HttpURLConnection p = openConn(content);
            p.setRequestProperty("Range", "bytes=0-0");
            int pc = p.getResponseCode();
            String cr = p.getHeaderField("Content-Range");
            if (pc == 206 && cr != null) {
                int sl = cr.lastIndexOf('/');
                if (sl >= 0) {
                    total = Long.parseLong(cr.substring(sl + 1).trim());
                    canRange = total > 0;
                }
            } else if (pc >= 200 && pc < 300) {
                total = p.getContentLengthLong();
            }
            p.disconnect();
        } catch (Exception ignored) { }

        if (canRange && total > 512 * 1024) {
            try {
                if (parallelRanges(content, out, total, cb)) return true;
            } catch (Throwable ignored) { }
            out.delete();
        }
        return singleStream(content, out, cb);
    }

    private boolean parallelRanges(String content, final File out, final long total,
                                   final ProgressCb cb) throws Exception {
        final int N = 8;
        final RandomAccessFile raf = new RandomAccessFile(out, "rw");
        raf.setLength(total);
        final AtomicLong loaded = new AtomicLong(0);
        final AtomicBoolean failed = new AtomicBoolean(false);
        ExecutorService ex = Executors.newFixedThreadPool(N);
        List<Future<?>> jobs = new ArrayList<Future<?>>();
        long seg = (total + N - 1) / N;
        for (int i = 0; i < N; i++) {
            final long start = i * seg;
            final long end = Math.min(total - 1, (i + 1) * seg - 1);
            if (start > end) break;
            jobs.add(ex.submit(new Runnable() {
                @Override
                public void run() {
                    HttpURLConnection c = null;
                    InputStream in = null;
                    try {
                        c = openConn(content);
                        c.setRequestProperty("Range", "bytes=" + start + "-" + end);
                        if (c.getResponseCode() != 206) throw new IOException("sem Range");
                        in = c.getInputStream();
                        byte[] buf = new byte[262144];
                        long pos = start;
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            synchronized (raf) { raf.seek(pos); raf.write(buf, 0, n); }
                            pos += n;
                            cb.onProgress(loaded.addAndGet(n), total);
                        }
                        if (pos <= end) throw new IOException("segmento incompleto");
                    } catch (Exception e) {
                        failed.set(true);
                    } finally {
                        try { if (in != null) in.close(); } catch (Exception ignored) { }
                        if (c != null) c.disconnect();
                    }
                }
            }));
        }
        ex.shutdown();
        for (Future<?> f : jobs) {
            try { f.get(); } catch (Exception ignored) { }
        }
        try { raf.close(); } catch (Exception ignored) { }
        return !failed.get() && out.length() == total;
    }

    private boolean singleStream(String content, File out, ProgressCb cb) throws Exception {
        HttpURLConnection conn = openConn(content);
        int code = conn.getResponseCode();
        if (code < 200 || code >= 300) {
            conn.disconnect();
            return false;
        }
        long total = conn.getContentLengthLong();
        long loaded = 0;
        try {
            InputStream in = conn.getInputStream();
            try {
                FileOutputStream fos = new FileOutputStream(out);
                try {
                    byte[] buf = new byte[262144];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        fos.write(buf, 0, n);
                        loaded += n;
                        cb.onProgress(loaded, total);
                    }
                } finally { fos.close(); }
            } finally { in.close(); }
        } finally { conn.disconnect(); }
        return out.length() > 0;
    }

    /* ===== Fila persistente (queue.json em files/music) ===== */

    private static File queueFile(Context c) {
        return new File(new File(c.getFilesDir(), "music"), "queue.json");
    }

    private static JSONObject readQueue(Context c) {
        synchronized (QUEUE_LOCK) {
            try {
                File f = queueFile(c);
                if (!f.exists()) return new JSONObject();
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                InputStream in = new java.io.FileInputStream(f);
                try {
                    byte[] b = new byte[4096];
                    int n;
                    while ((n = in.read(b)) > 0) bos.write(b, 0, n);
                } finally { in.close(); }
                return new JSONObject(bos.toString("UTF-8"));
            } catch (Exception e) {
                return new JSONObject();
            }
        }
    }

    private static void writeQueue(Context c, JSONObject root) {
        synchronized (QUEUE_LOCK) {
            try {
                File f = queueFile(c);
                FileOutputStream o = new FileOutputStream(f);
                try { o.write(root.toString().getBytes("UTF-8")); } finally { o.close(); }
            } catch (Exception ignored) { }
        }
    }

    private static void queuePut(Context c, String vid, String url, String title,
                                 String up, long dur, String thumb, String ext) {
        synchronized (QUEUE_LOCK) {
            try {
                JSONObject root = readQueue(c);
                JSONObject old = root.optJSONObject(vid);
                JSONObject o = new JSONObject();
                o.put("url", url);
                o.put("title", title == null ? "" : title);
                o.put("uploader", up == null ? "" : up);
                o.put("duration", dur);
                o.put("thumb", thumb == null ? "" : thumb);
                o.put("ext", ext);
                o.put("fails", old != null ? old.optInt("fails", 0) : 0);
                root.put(vid, o);
                writeQueue(c, root);
            } catch (Exception ignored) { }
        }
    }

    private static void queueFail(Context c, String vid) {
        synchronized (QUEUE_LOCK) {
            try {
                JSONObject root = readQueue(c);
                JSONObject o = root.optJSONObject(vid);
                if (o == null) return;
                o.put("fails", o.optInt("fails", 0) + 1);
                root.put(vid, o);
                writeQueue(c, root);
            } catch (Exception ignored) { }
        }
    }

    private static void queueAck(Context c, String vid) {
        synchronized (QUEUE_LOCK) {
            try {
                JSONObject root = readQueue(c);
                root.remove(vid);
                writeQueue(c, root);
            } catch (Exception ignored) { }
        }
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
