package io.freemytv;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The page a phone opens from the QR code in Home Settings > Screensaver > My Photos, to add or remove photos on the
 * TV over the local network: http://<TV LAN IP>:<ephemeral port>/<random token>. Stays open while the screen shows
 * (closing after 10 minutes of inactivity or when the screen is left). Uploads stream straight to disk in 16 KB chunks
 * so low-RAM TVs never buffer full photos in memory.
 */
final class PhotoPage {
    /** Called on the page's own threads, never the UI's. */
    interface Listener {
        /** A phone is uploading a photo right now. */
        void receiving();
        /** Photos were added or removed on the TV. */
        void changed();
        /** The page stopped (expired or closed). Called once. */
        void closed(PhotoPage page, boolean expired);
    }

    static final long OPEN_FOR = 10 * 60_000L;
    private static final int MAX_HEAD = 8192, MAX_REQUESTS = 4000, MAX_ANSWERING = 6, BUF_SIZE = 16384;
    private static final long MAX_UPLOAD = 25L * 1024L * 1024L;
    private static final long HEAD_DEADLINE_NS = 15_000_000_000L, UPLOAD_DEADLINE_NS = 60_000_000_000L;

    final String url;
    private final Context app;
    private final ServerSocket server;
    private final String path;
    private final Listener listener;
    private final AtomicInteger answering = new AtomicInteger();
    private final AtomicLong uploadSeq = new AtomicLong();
    private final AtomicLong untilNs = new AtomicLong();
    private volatile boolean closed;

    PhotoPage(Context context, InetAddress lan, Listener listener) throws IOException {
        this.app = context.getApplicationContext();
        this.listener = listener;
        byte[] random = new byte[12];
        new SecureRandom().nextBytes(random);
        path = "/" + Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        server = new ServerSocket(0, 8, lan);
        url = "http://" + lan.getHostAddress() + ":" + server.getLocalPort() + path;
        touch();
        Thread t = new Thread(this::serve, "PhotoPage");
        t.setDaemon(true);
        t.start();
    }

    private void touch() {
        untilNs.set(System.nanoTime() + OPEN_FOR * 1_000_000L);
    }

    /** Stops listening (leaving the screen); a request under way still finishes. */
    void close() {
        closed = true;
        try {
            server.close();
        } catch (IOException ignored) {
        }
    }

    private void serve() {
        boolean expired = false;
        int requests = 0;
        try {
            while (!closed) {
                long left = (untilNs.get() - System.nanoTime()) / 1_000_000L;
                if (left <= 0 || requests >= MAX_REQUESTS) {
                    expired = true;
                    break;
                }
                server.setSoTimeout((int) Math.min(left, 30_000));
                Socket socket;
                try {
                    socket = server.accept();
                } catch (SocketTimeoutException e) {
                    continue;
                }
                requests++;
                if (answering.incrementAndGet() > MAX_ANSWERING) {
                    answering.decrementAndGet();
                    socket.close();
                    continue;
                }
                Thread t = new Thread(() -> answer(socket), "PhotoPage answer");
                t.setDaemon(true);
                t.start();
            }
        } catch (IOException | RuntimeException e) {
            if (!closed) AppLog.w("photo page: " + e.getMessage());
        } finally {
            close();
            listener.closed(this, expired);
        }
    }

    private void answer(Socket socket) {
        try (Socket s = socket) {
            s.setSoTimeout(15_000);
            handle(s.getInputStream(), s.getOutputStream());
        } catch (IOException | RuntimeException | OutOfMemoryError e) {
            // A phone that went away midway: nothing may escape this thread (:home's watchdog counts it as a crash).
        } finally {
            answering.decrementAndGet();
        }
    }

    private void handle(InputStream in, OutputStream out) throws IOException {
        String head = readHead(in, System.nanoTime() + HEAD_DEADLINE_NS);
        if (head == null) return;
        int crlf = head.indexOf("\r\n");
        String[] line = head.substring(0, Math.max(0, crlf)).split(" ");
        String method = line.length > 1 ? line[0] : "", rawTarget = line.length > 1 ? line[1] : "";
        String target = rawTarget, query = "";
        int q = rawTarget.indexOf('?');
        if (q >= 0) {
            target = rawTarget.substring(0, q);
            query = rawTarget.substring(q + 1);
        }
        if (!target.equals(path) && !target.startsWith(path + "/")) {
            respond(out, "404 Not Found", "text/plain; charset=utf-8", "Not found".getBytes(StandardCharsets.UTF_8));
            return;
        }
        touch();
        String sub = target.substring(path.length());
        if (sub.isEmpty() || sub.equals("/")) {
            if (method.equals("GET") || method.equals("HEAD")) {
                respond(out, "200 OK", "text/html; charset=utf-8", method.equals("HEAD") ? new byte[0] : page());
            } else {
                respond(out, "405 Method Not Allowed", "text/plain; charset=utf-8", new byte[0]);
            }
            return;
        }
        if (sub.equals("/list") && method.equals("GET")) {
            respondJson(out, "200 OK", listJson());
            return;
        }
        if (sub.startsWith("/img/") && (method.equals("GET") || method.equals("HEAD"))) {
            serveImage(out, decodeParam(sub.substring(5)), method.equals("HEAD"));
            return;
        }
        if (sub.equals("/upload") && method.equals("POST")) {
            handleUpload(in, out, head, queryParam(query, "name"));
            return;
        }
        if (sub.equals("/delete") && method.equals("POST")) {
            if (closed) {
                respondJson(out, "409 Conflict", errorJson(Ui.tr("This code has expired.")));
                return;
            }
            String name = queryParam(query, "name");
            boolean ok = Photos.removeOne(app, name);
            if (ok) listener.changed();
            respondJson(out, "200 OK", statusJson(ok, null, ok ? null : Ui.tr("Photo not found.")));
            return;
        }
        if (sub.equals("/clear") && method.equals("POST")) {
            if (closed) {
                respondJson(out, "409 Conflict", errorJson(Ui.tr("This code has expired.")));
                return;
            }
            Photos.removeAll(app);
            listener.changed();
            respondJson(out, "200 OK", statusJson(true, null, null));
            return;
        }
        respond(out, "404 Not Found", "text/plain; charset=utf-8", "Not found".getBytes(StandardCharsets.UTF_8));
    }

    private void serveImage(OutputStream out, String name, boolean headOnly) throws IOException {
        File f = Photos.file(app, name);
        if (f == null) {
            respond(out, "404 Not Found", "text/plain; charset=utf-8", new byte[0]);
            return;
        }
        long len = f.length();
        String headers = "HTTP/1.1 200 OK\r\nContent-Type: image/jpeg\r\nContent-Length: " + len
                + "\r\nCache-Control: private, max-age=3600\r\nReferrer-Policy: no-referrer"
                + "\r\nX-Content-Type-Options: nosniff\r\nConnection: close\r\n\r\n";
        out.write(headers.getBytes(StandardCharsets.ISO_8859_1));
        if (!headOnly) {
            byte[] buf = new byte[BUF_SIZE];
            try (FileInputStream fis = new FileInputStream(f)) {
                int n;
                while ((n = fis.read(buf)) > 0) out.write(buf, 0, n);
            }
        }
        out.flush();
    }

    private void handleUpload(InputStream in, OutputStream out, String head, String rawName) throws IOException {
        if (closed) {
            respondJson(out, "409 Conflict", errorJson(Ui.tr("This code has expired.")));
            return;
        }
        long length = contentLength(head);
        if (length <= 0) {
            respondJson(out, "400 Bad Request", errorJson(Ui.tr("Empty file.")));
            return;
        }
        if (length > MAX_UPLOAD) {
            respondJson(out, "413 Payload Too Large", errorJson(Ui.tr("Photo is too large (max 25 MB).")));
            return;
        }
        String name = sanitizeName(rawName);
        if (!Photos.isSupported(name.toLowerCase(Locale.ROOT))) {
            respondJson(out, "400 Bad Request", errorJson(Ui.tr("Unsupported image format.")));
            return;
        }
        File inbox = Photos.privateInbox(app);
        if (!inbox.isDirectory() && !inbox.mkdirs()) {
            respondJson(out, "500 Internal Server Error", errorJson(Ui.tr("Could not save the photo on the TV.")));
            return;
        }
        listener.receiving();
        File part = new File(inbox, ".up-" + System.currentTimeMillis() + "-" + uploadSeq.incrementAndGet() + "-" + name);
        long deadline = System.nanoTime() + UPLOAD_DEADLINE_NS;
        byte[] buf = new byte[BUF_SIZE];
        long left = length;
        try (FileOutputStream fos = new FileOutputStream(part)) {
            while (left > 0) {
                if (closed || System.nanoTime() > deadline) throw new IOException("cut short");
                int want = (int) Math.min(buf.length, left);
                int got = in.read(buf, 0, want);
                if (got < 0) throw new IOException("eof");
                fos.write(buf, 0, got);
                left -= got;
            }
        } catch (IOException e) {
            part.delete();
            throw e;
        }
        touch();
        Photos.UploadResult res = Photos.importUploaded(app, part, name);
        if (res.name != null) {
            listener.changed();
            respondJson(out, "200 OK", statusJson(true, res.name, null));
        } else {
            listener.changed();
            respondJson(out, "200 OK", statusJson(false, null, res.error));
        }
    }

    private String listJson() {
        List<File> files = Photos.files(app);
        JSONObject o = new JSONObject();
        JSONArray arr = new JSONArray();
        for (File f : files) arr.put(f.getName());
        try {
            o.put("count", files.size());
            o.put("max", Photos.MAX);
            o.put("files", arr);
        } catch (JSONException ignored) {
        }
        return o.toString();
    }

    private String statusJson(boolean ok, String name, String error) {
        JSONObject o = new JSONObject();
        try {
            o.put("ok", ok);
            o.put("count", Photos.files(app).size());
            o.put("max", Photos.MAX);
            if (name != null) o.put("name", name);
            if (error != null) o.put("error", error);
        } catch (JSONException ignored) {
        }
        return o.toString();
    }

    private String errorJson(String error) {
        return statusJson(false, null, error);
    }

    private static String sanitizeName(String raw) {
        if (raw == null) return "";
        String s = raw.replace('\\', '/');
        int slash = s.lastIndexOf('/');
        if (slash >= 0) s = s.substring(slash + 1);
        s = s.replaceAll("[^A-Za-z0-9._-]", "_");
        while (s.startsWith(".")) s = s.substring(1);
        return s.length() > 80 ? s.substring(s.length() - 80) : s;
    }

    private static String queryParam(String query, String key) {
        if (query == null || query.isEmpty()) return "";
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0 && pair.substring(0, eq).equals(key)) return decodeParam(pair.substring(eq + 1));
        }
        return "";
    }

    private static String decodeParam(String value) {
        try {
            return URLDecoder.decode(value, "UTF-8");
        } catch (IllegalArgumentException | java.io.UnsupportedEncodingException e) {
            return "";
        }
    }

    private static String readHead(InputStream in, long deadline) throws IOException {
        ByteArrayOutputStream head = new ByteArrayOutputStream();
        int matched = 0, b;
        while (matched < 4 && (b = in.read()) >= 0) {
            if (head.size() >= MAX_HEAD || System.nanoTime() > deadline) return null;
            head.write(b);
            matched = (b == '\r' && (matched == 0 || matched == 2)) || (b == '\n' && (matched == 1 || matched == 3)) ? matched + 1
                    : b == '\r' ? 1 : 0;
        }
        return matched == 4 ? head.toString(StandardCharsets.ISO_8859_1.name()) : null;
    }

    private static long contentLength(String head) {
        for (String h : head.split("\r\n")) {
            int colon = h.indexOf(':');
            if (colon > 0 && h.substring(0, colon).trim().equalsIgnoreCase("Content-Length")) {
                try {
                    return Long.parseLong(h.substring(colon + 1).trim());
                } catch (NumberFormatException e) {
                    return -1;
                }
            }
        }
        return -1;
    }

    private static void respondJson(OutputStream out, String status, String json) throws IOException {
        respond(out, status, "application/json; charset=utf-8", json.getBytes(StandardCharsets.UTF_8));
    }

    private static void respond(OutputStream out, String status, String type, byte[] body) throws IOException {
        String head = "HTTP/1.1 " + status + "\r\nContent-Type: " + type + "\r\nContent-Length: " + body.length
                + "\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nX-Content-Type-Options: nosniff"
                + "\r\nConnection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.ISO_8859_1));
        out.write(body);
        out.flush();
    }

    // MARK: - The phone page (in the TV's language)

    private byte[] page() {
        StringBuilder b = new StringBuilder(6144);
        b.append("<!doctype html><html lang=\"").append(esc(Ui.language))
                .append("\"><meta charset=utf-8><meta name=viewport content=\"width=device-width,initial-scale=1\">")
                .append("<title>").append(esc(Ui.tr("My Photos"))).append(" · Free My TV</title><style>")
                .append("*{box-sizing:border-box}body{margin:0 auto;max-width:42em;padding:20px;font:16px/1.45 system-ui,-apple-system,sans-serif;")
                .append("background:#1c1c1e;color:#f5f5f7}")
                .append(".top{display:flex;align-items:baseline;justify-content:space-between;gap:12px;margin-bottom:6px}")
                .append("h1{font-size:23px;margin:0}.cnt{color:#98989d;font-size:15px;white-space:nowrap}")
                .append(".sub{color:#98989d;font-size:14px;margin:0 0 18px}")
                .append("button,.pick{display:block;width:100%;padding:14px;border:0;border-radius:12px;font:600 17px system-ui,sans-serif;")
                .append("text-align:center;cursor:pointer}.pick{background:#f5f5f7;color:#1c1c1e;margin-bottom:12px}")
                .append("input[type=file]{display:none}")
                .append(".bar{height:6px;background:#2c2c2e;border-radius:3px;overflow:hidden;margin:10px 0;display:none}")
                .append(".bar i{display:block;height:100%;width:0;background:#7ee08a;transition:width .2s}")
                .append(".msg{font-size:15px;margin:8px 0 14px;min-height:1.2em}.ok{color:#7ee08a}.no{color:#ffc266}")
                .append(".grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(145px,1fr));gap:10px;margin-top:16px}")
                .append(".card{position:relative;aspect-ratio:16/9;background:#2c2c2e;border-radius:10px;overflow:hidden}")
                .append(".card img{width:100%;height:100%;object-fit:cover;display:block}")
                .append(".del{position:absolute;top:6px;right:6px;width:30px;height:30px;padding:0;border-radius:15px;")
                .append("background:rgba(0,0,0,.72);color:#fff;font:600 18px/30px system-ui,sans-serif}")
                .append(".empty{color:#98989d;text-align:center;padding:28px 10px;background:#2c2c2e;border-radius:12px;margin-top:14px}")
                .append(".clear{margin-top:20px;background:#3a3a3c;color:#ff8a80;display:none}")
                .append("</style>");
        b.append("<div class=top><h1>").append(esc(Ui.tr("My Photos"))).append("</h1><span id=cnt class=cnt></span></div>");
        b.append("<p class=sub>").append(esc(Ui.tr("Photos stay on your TV. Cropped to 16:9 automatically."))).append("</p>");
        b.append("<label class=pick for=f>").append(esc(Ui.tr("Add photos"))).append("</label>");
        b.append("<input id=f type=file accept=\"image/*\" multiple>");
        b.append("<div id=bar class=bar><i id=fill></i></div>");
        b.append("<div id=msg class=msg></div>");
        b.append("<div id=grid class=grid></div>");
        b.append("<div id=empty class=empty style=display:none>").append(esc(Ui.tr("No photos on the TV yet."))).append("</div>");
        b.append("<button id=clr class=clear>").append(esc(Ui.tr("Remove all photos"))).append("</button>");
        b.append("<script>");
        b.append("var BASE=").append(jsStr(path)).append(";");
        b.append("var T={of:").append(jsStr(Ui.tr("{a} of {b}")))
                .append(",sending:").append(jsStr(Ui.tr("Sending {a} of {b}…")))
                .append(",added:").append(jsStr(Ui.tr("Added {n} photo(s).")))
                .append(",skipped:").append(jsStr(Ui.tr("Skipped {n}.")))
                .append(",rmOne:").append(jsStr(Ui.tr("Remove this photo?")))
                .append(",rmAll:").append(jsStr(Ui.tr("Remove all photos from the TV?")))
                .append(",expired:").append(jsStr(Ui.tr("This code has expired.")))
                .append(",err:").append(jsStr(Ui.tr("Could not reach the TV.")))
                .append(",delLbl:").append(jsStr(Ui.tr("Remove"))).append("};");
        b.append("var fEl=document.getElementById('f'),grid=document.getElementById('grid'),empty=document.getElementById('empty'),")
                .append("cnt=document.getElementById('cnt'),msg=document.getElementById('msg'),bar=document.getElementById('bar'),")
                .append("fill=document.getElementById('fill'),clr=document.getElementById('clr'),busy=false;")
                .append("function fmt(s,m){for(var k in m)s=s.replace('{'+k+'}',m[k]);return s;}")
                .append("function note(t,cls){msg.className='msg '+(cls||'');msg.textContent=t||'';}")
                .append("function render(d){cnt.textContent=fmt(T.of,{a:d.count,b:d.max});")
                .append("grid.innerHTML='';empty.style.display=d.files.length?'none':'block';clr.style.display=d.files.length?'block':'none';")
                .append("d.files.forEach(function(n){var c=document.createElement('div');c.className='card';")
                .append("var img=document.createElement('img');img.loading='lazy';img.src=BASE+'/img/'+encodeURIComponent(n);")
                .append("var bt=document.createElement('button');bt.className='del';bt.textContent='×';bt.title=T.delLbl;bt.setAttribute('aria-label',T.delLbl);")
                .append("bt.onclick=function(){removeOne(n,c);};c.appendChild(img);c.appendChild(bt);grid.appendChild(c);});}")
                .append("function load(){fetch(BASE+'/list').then(function(r){if(!r.ok)throw r.status;return r.json();})")
                .append(".then(render).catch(function(){note(T.expired,'no');});}")
                .append("function removeOne(name,card){if(busy||!confirm(T.rmOne))return;card.style.opacity='.4';")
                .append("fetch(BASE+'/delete?name='+encodeURIComponent(name),{method:'POST'}).then(function(r){return r.json();})")
                .append(".then(function(d){if(d.ok)load();else{card.style.opacity='1';note(d.error||T.err,'no');}})")
                .append(".catch(function(){card.style.opacity='1';note(T.err,'no');});}")
                .append("clr.onclick=function(){if(busy||!confirm(T.rmAll))return;")
                .append("fetch(BASE+'/clear',{method:'POST'}).then(function(r){return r.json();}).then(function(){note('');load();})")
                .append(".catch(function(){note(T.err,'no');});};")
                .append("fEl.onchange=function(){var files=Array.prototype.slice.call(fEl.files||[]);fEl.value='';if(!files.length||busy)return;")
                .append("busy=true;bar.style.display='block';fill.style.width='0%';var ok=0,bad=0,lastErr='';")
                .append("function next(i){if(i>=files.length){busy=false;bar.style.display='none';")
                .append("var txt=ok?fmt(T.added,{n:ok}):'';if(bad)txt=(txt?txt+' ':'')+fmt(T.skipped,{n:bad})+(lastErr?' ('+lastErr+')':'');")
                .append("note(txt,bad&&!ok?'no':'ok');load();return;}")
                .append("note(fmt(T.sending,{a:i+1,b:files.length}),'');fill.style.width=Math.round((i/files.length)*100)+'%';")
                .append("var file=files[i];fetch(BASE+'/upload?name='+encodeURIComponent(file.name),{method:'POST',body:file})")
                .append(".then(function(r){if(r.status===409)throw new Error(T.expired);return r.json();})")
                .append(".then(function(d){if(d.ok)ok++;else{bad++;lastErr=d.error||'';}fill.style.width=Math.round(((i+1)/files.length)*100)+'%';next(i+1);})")
                .append(".catch(function(e){bad++;lastErr=(e&&e.message)||T.err;next(i+1);});}next(0);};")
                .append("load();</script></html>");
        return b.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static String esc(String s) {
        if (s == null) return "";
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '&') out.append("&amp;");
            else if (c == '<') out.append("&lt;");
            else if (c == '>') out.append("&gt;");
            else if (c == '"') out.append("&quot;");
            else out.append(c);
        }
        return out.toString();
    }

    private static String jsStr(String s) {
        if (s == null) return "\"\"";
        StringBuilder out = new StringBuilder(s.length() + 2);
        out.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\') out.append("\\\\");
            else if (c == '"') out.append("\\\"");
            else if (c == '\n') out.append("\\n");
            else if (c == '\r') out.append("\\r");
            else if (c == '<') out.append("\\u003c");
            else out.append(c);
        }
        out.append('"');
        return out.toString();
    }
}
