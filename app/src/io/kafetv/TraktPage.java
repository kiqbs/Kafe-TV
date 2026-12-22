package io.kafetv;

import android.content.Context;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Local LAN page opened via QR code in Settings > Picks > Trakt.tv so the user can paste their
 * Trakt API Client ID and Client Secret from a phone without typing them with the TV remote.
 * Accepts one POST, validates them, answers with the result and stops; expires after 5 minutes.
 * Credentials are never logged.
 */
final class TraktPage {
    /** Called on the page's own threads, never the UI thread. */
    interface Listener {
        void checking();
        String accept(String clientId, String clientSecret);
        void closed(TraktPage page, boolean expired);
    }

    static final long OPEN_FOR = 5 * 60_000L;
    private static final int MAX_BODY = 4096, MAX_REQUESTS = 100, MAX_ANSWERING = 4;
    private static final long READ_FOR_NS = 15_000_000_000L;

    final String url;
    private final String path;
    private final Listener listener;
    private final LanServer server;
    private final AtomicBoolean taken = new AtomicBoolean();

    TraktPage(InetAddress lan, Listener listener) throws IOException {
        this.listener = listener;
        server = new LanServer("TraktPage", lan, 4, OPEN_FOR, MAX_REQUESTS, MAX_ANSWERING, 10_000, new LanServer.Handler() {
            @Override public boolean handle(InputStream in, OutputStream out) throws IOException {
                return TraktPage.this.handle(in, out, System.nanoTime() + READ_FOR_NS);
            }
            @Override public void closed(boolean expired) {
                listener.closed(TraktPage.this, expired);
            }
        });
        path = server.path;
        url = server.url;
    }

    void close() {
        server.close();
    }

    static InetAddress lanAddress(Context c) {
        return LanServer.lanAddress(c);
    }

    boolean handle(InputStream in, OutputStream out, long deadline) throws IOException {
        String head = LanServer.readHead(in, deadline);
        if (head == null) return false;
        String[] line = head.substring(0, Math.max(0, head.indexOf("\r\n"))).split(" ");
        String method = line.length > 1 ? line[0] : "", target = line.length > 1 ? line[1] : "";
        int query = target.indexOf('?');
        if (query >= 0) target = target.substring(0, query);
        if (!target.equals(path)) {
            LanServer.respond(out, "404 Not Found", "text/plain; charset=utf-8", "Not found".getBytes(StandardCharsets.UTF_8));
            return false;
        }
        if (method.equals("GET") || method.equals("HEAD")) {
            LanServer.respond(out, "200 OK", "text/html; charset=utf-8", method.equals("HEAD") ? new byte[0] : form());
            return false;
        }
        if (!method.equals("POST")) {
            LanServer.respond(out, "405 Method Not Allowed", "text/plain; charset=utf-8", new byte[0]);
            return false;
        }
        long length = LanServer.contentLength(head);
        if (length < 0 || length > MAX_BODY) {
            LanServer.respond(out, "413 Payload Too Large", "text/plain; charset=utf-8", new byte[0]);
            return false;
        }
        int len = (int) length;
        byte[] body = new byte[len];
        for (int n = 0; n < len; ) {
            int got = in.read(body, n, len - n);
            if (got < 0 || System.nanoTime() > deadline) throw new IOException("cut short");
            n += got;
        }
        if (server.isClosed() || !taken.compareAndSet(false, true)) {
            LanServer.respond(out, "409 Conflict", "text/html; charset=utf-8", result(Ui.tr("This code has expired.")));
            return false;
        }
        listener.checking();
        String formBody = new String(body, StandardCharsets.US_ASCII);
        String clientId = LanServer.queryParam(formBody, "client_id");
        String clientSecret = LanServer.queryParam(formBody, "client_secret");
        String why = listener.accept(clientId, clientSecret);
        LanServer.respond(out, "200 OK", "text/html; charset=utf-8", result(why));
        return true;
    }

    private byte[] form() {
        StringBuilder b = top();
        b.append("<p>").append(LanServer.esc(Ui.tr("Connect Trakt.tv to hide movies and finished series you've already watched from home picks.")))
                .append("</p><ol><li>")
                .append(LanServer.esc(Ui.tr("Open trakt.tv/oauth/applications and create an API app (Redirect URI: urn:ietf:wg:oauth:2.0:oob)."))).append("</li><li>")
                .append(LanServer.esc(Ui.tr("Paste the Client ID and Client Secret below:"))).append("</li></ol>")
                .append("<p><a class=b href=\"https://trakt.tv/oauth/applications\" target=_blank rel=noreferrer>")
                .append(LanServer.esc(Ui.tr("Open Trakt API apps"))).append("</a></p>")
                .append("<form method=post action=\"").append(path).append("\">")
                .append("<label for=cid>").append(LanServer.esc(Ui.tr("Client ID"))).append("</label>")
                .append("<input id=cid name=client_id type=text required autocomplete=off autocapitalize=off autocorrect=off spellcheck=false>")
                .append("<label for=csec>").append(LanServer.esc(Ui.tr("Client Secret"))).append("</label>")
                .append("<input id=csec name=client_secret type=password required autocomplete=off autocapitalize=off autocorrect=off spellcheck=false>")
                .append("<button>").append(LanServer.esc(Ui.tr("Send to the TV"))).append("</button></form><p class=s>")
                .append(LanServer.esc(Ui.tr("Credentials stay on your TV. This page works once, for 5 minutes."))).append("</p>");
        return bottom(b);
    }

    private byte[] result(String why) {
        StringBuilder b = top();
        if (why == null) {
            b.append("<p class=ok>").append(LanServer.esc(Ui.tr("Saved on the TV. Follow the activation code on your TV screen."))).append("</p>");
        } else {
            b.append("<p class=no>").append(LanServer.esc(why)).append("</p><p>")
                    .append(LanServer.esc(Ui.tr("On the TV, choose New code and scan it again."))).append("</p>");
        }
        return bottom(b);
    }

    private static StringBuilder top() {
        return new StringBuilder(2048).append("<!doctype html><html lang=\"").append(LanServer.esc(Ui.language))
                .append("\"><meta charset=utf-8><meta name=viewport content=\"width=device-width,initial-scale=1\">")
                .append("<title>Kafe TV</title><style>")
                .append("body{margin:0 auto;max-width:34em;padding:24px;font:17px/1.5 system-ui,-apple-system,sans-serif;")
                .append("background:#1c1c1e;color:#f5f5f7}h1{font-size:24px}li{margin:.3em 0}a{color:#9fd3ff}")
                .append("label{display:block;margin:12px 0 6px;font-size:15px;color:#d1d1d6}")
                .append("input{box-sizing:border-box;width:100%;font:15px monospace;padding:12px;border-radius:10px;border:0;background:#2c2c2e;color:#f5f5f7}")
                .append("button,.b{display:block;box-sizing:border-box;width:100%;margin:16px 0;padding:14px;border:0;")
                .append("border-radius:12px;background:#f5f5f7;color:#1c1c1e;font:600 17px system-ui,sans-serif;text-align:center;")
                .append("text-decoration:none}.b{background:#3a3a3c;color:#f5f5f7}.s{color:#98989d;font-size:15px}")
                .append(".ok{color:#7ee08a;font-size:20px}.no{color:#ffc266;font-size:20px}</style>")
                .append("<h1>").append(LanServer.esc(Ui.tr("Trakt.tv"))).append(" · Kafe TV</h1>");
    }

    private static byte[] bottom(StringBuilder b) {
        return b.append("</html>").toString().getBytes(StandardCharsets.UTF_8);
    }

    @Override public String toString() {
        return String.format(Locale.ROOT, "TraktPage(port %d)", server.port());
    }
}
