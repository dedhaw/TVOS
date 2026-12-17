package com.halo.tvhome;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * On-demand local Wi-Fi HTTP drop server allowing phones/computers on the LAN
 * to upload APKs for installation or custom app tile icons with live progress.
 */
final class LanDropServer {
    interface Listener {
        void onApkReceived(File apkFile, String fileName);
        void onIconReceived(String pkg, Bitmap bmp, String fileName);
        void onLog(String message);
    }

    private static final int DEFAULT_PORT = 8888;
    private static final int SOCKET_TIMEOUT_MS = 15_000;
    private static final int CHUNK_SIZE = 32 * 1024;
    private static final int MAX_HEADER_BYTES = 16 * 1024;
    private static final long MAX_APK_BYTES = 250L * 1024L * 1024L;
    private static final int MAX_ICON_BYTES = 8 * 1024 * 1024;
    private static final int MAX_ICON_DIM = 1024;

    private final Context ctx;
    private final AppRepo repo;
    private final String fixedIconPkg;
    private final Listener listener;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private volatile boolean running;
    private ServerSocket serverSocket;
    private Thread acceptThread;
    private ExecutorService clientPool;

    LanDropServer(Context ctx, AppRepo repo, String fixedIconPkg, Listener listener) {
        this.ctx = ctx.getApplicationContext();
        this.repo = repo;
        this.fixedIconPkg = fixedIconPkg;
        this.listener = listener;
    }

    synchronized String start() {
        if (isRunning()) {
            String ip = localIpAddress();
            return ip != null ? "http://" + ip + ":" + serverSocket.getLocalPort() : null;
        }
        String ip = localIpAddress();
        if (ip == null) return null;

        try {
            serverSocket = openServerSocket();
        } catch (IOException e) {
            postLog("Failed to start drop server: " + e.getMessage());
            return null;
        }

        running = true;
        clientPool = Executors.newFixedThreadPool(4);
        acceptThread = new Thread(new Runnable() {
            @Override
            public void run() {
                acceptLoop();
            }
        }, "HaloLanDrop");
        acceptThread.setDaemon(true);
        acceptThread.start();

        String url = "http://" + ip + ":" + serverSocket.getLocalPort();
        postLog("Wi-Fi drop listening at " + url);
        return url;
    }

    synchronized void stop() {
        running = false;
        closeQuietly(serverSocket);
        serverSocket = null;
        if (clientPool != null) {
            clientPool.shutdownNow();
            clientPool = null;
        }
        acceptThread = null;
    }

    boolean isRunning() {
        return running && serverSocket != null && !serverSocket.isClosed();
    }

    static String localIpAddress() {
        String preferred = null;
        String fallback = null;
        try {
            Enumeration<NetworkInterface> nifs = NetworkInterface.getNetworkInterfaces();
            if (nifs == null) return null;
            for (NetworkInterface nif : Collections.list(nifs)) {
                if (!nif.isUp() || nif.isLoopback() || nif.isVirtual()) continue;
                String nifName = nif.getName() != null ? nif.getName().toLowerCase(Locale.US) : "";
                boolean isWifiOrEth = nifName.startsWith("wlan") || nifName.startsWith("eth");

                for (InetAddress addr : Collections.list(nif.getInetAddresses())) {
                    if (!(addr instanceof Inet4Address)) continue;
                    if (addr.isLoopbackAddress() || addr.isLinkLocalAddress()) continue;
                    String host = addr.getHostAddress();
                    if (host == null || host.isEmpty()) continue;

                    if (isWifiOrEth && addr.isSiteLocalAddress()) return host;
                    if (isWifiOrEth && preferred == null) preferred = host;
                    else if (addr.isSiteLocalAddress() && fallback == null) fallback = host;
                    else if (fallback == null) fallback = host;
                }
            }
        } catch (Exception ignored) {
        }
        return preferred != null ? preferred : fallback;
    }

    private static ServerSocket openServerSocket() throws IOException {
        try {
            return new ServerSocket(DEFAULT_PORT);
        } catch (IOException ignored) {
            return new ServerSocket(0);
        }
    }

    private void acceptLoop() {
        while (running) {
            final Socket client;
            try {
                ServerSocket ss = serverSocket;
                if (ss == null || ss.isClosed()) break;
                client = ss.accept();
            } catch (IOException ignored) {
                break;
            }
            ExecutorService pool = clientPool;
            if (pool == null || pool.isShutdown()) {
                closeQuietly(client);
                break;
            }
            pool.execute(new Runnable() {
                @Override
                public void run() {
                    handleClient(client);
                }
            });
        }
    }

    private void handleClient(Socket socket) {
        InputStream in = null;
        OutputStream out = null;
        try {
            socket.setSoTimeout(SOCKET_TIMEOUT_MS);
            // Single BufferedInputStream avoids buffering ahead into binary POST bodies separately.
            in = new BufferedInputStream(socket.getInputStream(), CHUNK_SIZE);
            out = socket.getOutputStream();

            String requestLine = readAsciiLine(in);
            if (requestLine == null || requestLine.isEmpty()) return;

            String[] parts = requestLine.split(" ");
            if (parts.length < 2) {
                writeResponse(out, 400, "text/plain; charset=utf-8", "Bad Request");
                return;
            }
            String method = parts[0].toUpperCase(Locale.US);
            String rawTarget = parts[1];

            Map<String, String> headers = new HashMap<>();
            String line;
            while ((line = readAsciiLine(in)) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon > 0) {
                    String key = line.substring(0, colon).trim().toLowerCase(Locale.US);
                    String val = line.substring(colon + 1).trim();
                    headers.put(key, val);
                }
            }

            int qIdx = rawTarget.indexOf('?');
            String path = qIdx >= 0 ? rawTarget.substring(0, qIdx) : rawTarget;
            String query = qIdx >= 0 ? rawTarget.substring(qIdx + 1) : "";

            if ("GET".equals(method) && "/".equals(path)) {
                writeResponse(out, 200, "text/html; charset=utf-8", buildHtmlPage());
            } else if ("POST".equals(method) && "/upload-apk".equals(path)) {
                handleUploadApk(in, out, headers);
            } else if ("POST".equals(method) && "/upload-icon".equals(path)) {
                handleUploadIcon(in, out, query, headers);
            } else {
                writeResponse(out, 404, "text/plain; charset=utf-8", "Not Found");
            }
        } catch (IOException ignored) {
        } finally {
            closeQuietly(out);
            closeQuietly(in);
            closeQuietly(socket);
        }
    }

    private void handleUploadApk(InputStream in, OutputStream out, Map<String, String> headers)
            throws IOException {
        if (fixedIconPkg != null) {
            writeResponse(out, 403, "application/json", "{\"ok\":false,\"error\":\"Icon-only mode\"}");
            return;
        }
        long contentLength = parseContentLength(headers);
        if (contentLength <= 0 || contentLength > MAX_APK_BYTES) {
            writeResponse(out, 400, "application/json", "{\"ok\":false,\"error\":\"Invalid APK size\"}");
            return;
        }

        final String fileName = sanitizeFilename(urlDecode(headers.get("x-filename")), "app.apk");
        final File target = new File(ctx.getCacheDir(), "lan_drop_" + System.currentTimeMillis() + ".apk");
        boolean ok = false;
        FileOutputStream fos = null;
        try {
            fos = new FileOutputStream(target);
            byte[] buf = new byte[CHUNK_SIZE];
            long remaining = contentLength;
            while (remaining > 0) {
                int toRead = (int) Math.min(buf.length, remaining);
                int n = in.read(buf, 0, toRead);
                if (n == -1) throw new IOException("Unexpected EOF during APK upload");
                fos.write(buf, 0, n);
                remaining -= n;
            }
            fos.flush();
            ok = true;
        } finally {
            closeQuietly(fos);
            if (!ok) target.delete();
        }

        writeResponse(out, 200, "application/json", "{\"ok\":true}");
        postLog("Received APK: " + fileName);
        if (listener != null) {
            mainHandler.post(new Runnable() {
                @Override public void run() {
                    listener.onApkReceived(target, fileName);
                }
            });
        }
    }

    private void handleUploadIcon(InputStream in, OutputStream out, String query,
                                  Map<String, String> headers) throws IOException {
        String pkg = fixedIconPkg != null ? fixedIconPkg : queryParam(query, "pkg");
        pkg = pkg != null ? pkg.trim() : "";
        if (pkg.isEmpty() || pkg.contains("..") || pkg.contains("/") || pkg.contains("\\")) {
            writeResponse(out, 400, "application/json", "{\"ok\":false,\"error\":\"Missing package\"}");
            return;
        }

        long contentLength = parseContentLength(headers);
        if (contentLength <= 0 || contentLength > MAX_ICON_BYTES) {
            writeResponse(out, 400, "application/json", "{\"ok\":false,\"error\":\"Invalid image size\"}");
            return;
        }

        ByteArrayOutputStream baos = new ByteArrayOutputStream((int) contentLength);
        byte[] buf = new byte[CHUNK_SIZE];
        long remaining = contentLength;
        while (remaining > 0) {
            int toRead = (int) Math.min(buf.length, remaining);
            int n = in.read(buf, 0, toRead);
            if (n == -1) throw new IOException("Unexpected EOF during icon upload");
            baos.write(buf, 0, n);
            remaining -= n;
        }

        final Bitmap bmp = decodeBoundedBitmap(baos.toByteArray());
        if (bmp == null) {
            writeResponse(out, 400, "application/json", "{\"ok\":false,\"error\":\"Unsupported image\"}");
            return;
        }

        final String finalPkg = pkg;
        final String fileName = sanitizeFilename(urlDecode(headers.get("x-filename")), "icon.png");
        writeResponse(out, 200, "application/json", "{\"ok\":true}");
        postLog("Received icon for " + finalPkg + ": " + fileName);
        if (listener != null) {
            mainHandler.post(new Runnable() {
                @Override public void run() {
                    listener.onIconReceived(finalPkg, bmp, fileName);
                }
            });
        }
    }

    private static Bitmap decodeBoundedBitmap(byte[] bytes) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;

            int sample = 1;
            while ((bounds.outWidth / sample) > MAX_ICON_DIM * 2
                    || (bounds.outHeight / sample) > MAX_ICON_DIM * 2) {
                sample <<= 1;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
            if (raw == null) return null;

            if (raw.getWidth() > MAX_ICON_DIM || raw.getHeight() > MAX_ICON_DIM) {
                float scale = Math.min((float) MAX_ICON_DIM / raw.getWidth(),
                        (float) MAX_ICON_DIM / raw.getHeight());
                int w = Math.max(1, Math.round(raw.getWidth() * scale));
                int h = Math.max(1, Math.round(raw.getHeight() * scale));
                Bitmap scaled = Bitmap.createScaledBitmap(raw, w, h, true);
                if (scaled != raw) raw.recycle();
                raw = scaled;
            }
            if (raw.getConfig() != Bitmap.Config.ARGB_8888) {
                Bitmap copy = raw.copy(Bitmap.Config.ARGB_8888, false);
                if (copy != null) {
                    raw.recycle();
                    raw = copy;
                }
            }
            return raw;
        } catch (Exception ignored) {
            return null;
        }
    }

    private String buildHtmlPage() {
        StringBuilder sb = new StringBuilder(4096);
        sb.append("<!doctype html><html lang='en'><head><meta charset='utf-8'>")
          .append("<meta name='viewport' content='width=device-width,initial-scale=1'>")
          .append("<title>Halo TV Drop</title><style>")
          .append(":root{color-scheme:dark;--bg:#0b0c10;--card:#161821;--line:rgba(255,255,255,.12);--txt:#f5f6fa;--muted:#9aa0b2;--acc:#0a84ff;--ok:#30d158;--err:#ff453a}")
          .append("*{box-sizing:border-box}body{margin:0;padding:24px 16px 40px;font-family:-apple-system,BlinkMacSystemFont,'SF Pro Text',sans-serif;background:radial-gradient(circle at top,#182034,var(--bg) 55%);color:var(--txt);min-height:100vh}")
          .append(".wrap{max-width:460px;margin:0 auto}h1{font-size:24px;font-weight:700;margin:0 0 6px;letter-spacing:-.02em}")
          .append(".sub{color:var(--muted);font-size:14px;margin:0 0 22px}.card{background:var(--card);border:1px solid var(--line);border-radius:18px;padding:18px;margin-bottom:16px;box-shadow:0 16px 40px rgba(0,0,0,.35)}")
          .append(".card h2{font-size:17px;margin:0 0 6px}.hint{font-size:13px;color:var(--muted);margin:0 0 14px}")
          .append("select,input[type=file]{width:100%;padding:11px 12px;border-radius:12px;border:1px solid var(--line);background:#0f1118;color:var(--txt);font-size:14px;margin-bottom:12px}")
          .append("button{width:100%;padding:12px;border:0;border-radius:12px;background:var(--acc);color:#fff;font-size:15px;font-weight:600;cursor:pointer}")
          .append("button:disabled{opacity:.45;cursor:default}.bar{height:6px;border-radius:99px;background:rgba(255,255,255,.1);overflow:hidden;margin-top:12px;display:none}")
          .append(".fill{height:100%;width:0;background:var(--acc);transition:width .12s linear}.msg{font-size:13px;margin-top:10px;min-height:18px}")
          .append(".ok{color:var(--ok)}.err{color:var(--err)}")
          .append("</style></head><body><div class='wrap'>")
          .append("<h1>Halo Home Drop</h1>")
          .append("<p class='sub'>Send files over local Wi-Fi straight to your TV.</p>");

        if (fixedIconPkg == null) {
            sb.append("<div class='card'><h2>Install APK</h2>")
              .append("<p class='hint'>Upload any Android TV or Android APK file to install it directly.</p>")
              .append("<input id='apkFile' type='file' accept='.apk,application/vnd.android.package-archive'>")
              .append("<button id='apkBtn' onclick=\"sendFile('/upload-apk','apkFile','apkBtn','apkBar','apkFill','apkMsg')\">Send &amp; Install APK</button>")
              .append("<div id='apkBar' class='bar'><div id='apkFill' class='fill'></div></div>")
              .append("<div id='apkMsg' class='msg'></div></div>");
        }

        sb.append("<div class='card'><h2>Upload Custom App Icon</h2>");
        if (fixedIconPkg != null) {
            String label = findAppLabel(fixedIconPkg);
            sb.append("<p class='hint'>Updating artwork for <b>").append(escapeHtml(label))
              .append("</b> (<code>").append(escapeHtml(fixedIconPkg)).append("</code>)</p>")
              .append("<input id='iconPkg' type='hidden' value='").append(escapeHtml(fixedIconPkg)).append("'>");
        } else {
            sb.append("<p class='hint'>Choose an installed app and upload a crisp 16:9 or square image.</p>")
              .append("<select id='iconPkg'>");
            List<AppEntry> apps = repo != null ? repo.loadAll() : Collections.<AppEntry>emptyList();
            for (AppEntry e : apps) {
                sb.append("<option value='").append(escapeHtml(e.pkg)).append("'>")
                  .append(escapeHtml(e.label)).append(" (").append(escapeHtml(e.pkg)).append(")</option>");
            }
            sb.append("</select>");
        }
        sb.append("<input id='iconFile' type='file' accept='image/*'>")
          .append("<button id='iconBtn' onclick=\"sendIcon()\">Upload Icon</button>")
          .append("<div id='iconBar' class='bar'><div id='iconFill' class='fill'></div></div>")
          .append("<div id='iconMsg' class='msg'></div></div></div>")
          .append("<script>")
          .append("function sendIcon(){var p=document.getElementById('iconPkg').value;")
          .append("if(!p){alert('Select an app');return;}")
          .append("sendFile('/upload-icon?pkg='+encodeURIComponent(p),'iconFile','iconBtn','iconBar','iconFill','iconMsg');}")
          .append("function sendFile(url,fId,bId,barId,fillId,mId){")
          .append("var inp=document.getElementById(fId),f=inp.files&&inp.files[0];")
          .append("var msg=document.getElementById(mId),btn=document.getElementById(bId),bar=document.getElementById(barId),fill=document.getElementById(fillId);")
          .append("if(!f){msg.className='msg err';msg.textContent='Choose a file first.';return;}")
          .append("btn.disabled=true;bar.style.display='block';fill.style.width='0%';msg.className='msg';msg.textContent='Uploading...';")
          .append("var x=new XMLHttpRequest();x.open('POST',url,true);")
          .append("x.setRequestHeader('X-Filename',encodeURIComponent(f.name));")
          .append("x.upload.onprogress=function(e){if(e.lengthComputable){var p=Math.round(e.loaded*100/e.total);fill.style.width=p+'%';msg.textContent='Uploading '+p+'%';}};")
          .append("x.onload=function(){btn.disabled=false;if(x.status===200){fill.style.width='100%';msg.className='msg ok';msg.textContent='Sent to TV!';}else{msg.className='msg err';msg.textContent='Failed ('+x.status+')';}};")
          .append("x.onerror=function(){btn.disabled=false;msg.className='msg err';msg.textContent='Connection lost';};")
          .append("x.send(f);}")
          .append("</script></body></html>");
        return sb.toString();
    }

    private String findAppLabel(String pkg) {
        if (repo == null) return pkg;
        for (AppEntry e : repo.loadAll()) {
            if (pkg.equals(e.pkg)) return e.label;
        }
        return pkg;
    }

    private void postLog(final String message) {
        if (listener == null) return;
        mainHandler.post(new Runnable() {
            @Override public void run() {
                listener.onLog(message);
            }
        });
    }

    private static String readAsciiLine(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream(128);
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') break;
            if (b != '\r') buf.write(b);
            if (buf.size() > MAX_HEADER_BYTES) throw new IOException("HTTP header too large");
        }
        if (b == -1 && buf.size() == 0) return null;
        return new String(buf.toByteArray(), StandardCharsets.ISO_8859_1);
    }

    private static void writeResponse(OutputStream out, int status, String contentType, String body)
            throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        String reason = status == 200 ? "OK"
                : status == 400 ? "Bad Request"
                : status == 403 ? "Forbidden"
                : status == 404 ? "Not Found" : "Error";
        String header = "HTTP/1.1 " + status + " " + reason + "\r\n"
                + "Content-Type: " + contentType + "\r\n"
                + "Content-Length: " + bytes.length + "\r\n"
                + "Connection: close\r\n\r\n";
        out.write(header.getBytes(StandardCharsets.ISO_8859_1));
        out.write(bytes);
        out.flush();
    }

    private static long parseContentLength(Map<String, String> headers) {
        String raw = headers.get("content-length");
        if (raw == null || raw.isEmpty()) return -1L;
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException ignored) {
            return -1L;
        }
    }

    private static String queryParam(String query, String key) {
        if (query == null || query.isEmpty()) return null;
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            String k = eq >= 0 ? urlDecode(pair.substring(0, eq)) : urlDecode(pair);
            if (key.equals(k)) {
                return eq >= 0 ? urlDecode(pair.substring(eq + 1)) : "";
            }
        }
        return null;
    }

    private static String urlDecode(String s) {
        if (s == null) return null;
        try {
            return URLDecoder.decode(s, "UTF-8");
        } catch (Exception ignored) {
            return s;
        }
    }

    private static String sanitizeFilename(String name, String fallback) {
        if (name == null || name.trim().isEmpty()) return fallback;
        String clean = name.replace('\\', '/');
        int slash = clean.lastIndexOf('/');
        if (slash >= 0) clean = clean.substring(slash + 1);
        clean = clean.trim();
        return clean.isEmpty() ? fallback : clean;
    }

    private static String escapeHtml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("'", "&#39;")
                .replace("\"", "&quot;");
    }

    private static void closeQuietly(Closeable c) {
        if (c != null) {
            try { c.close(); } catch (IOException ignored) {}
        }
    }

    private static void closeQuietly(Socket s) {
        if (s != null) {
            try { s.close(); } catch (IOException ignored) {}
        }
    }
}
