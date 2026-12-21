package io.kafetv;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Ephemeral LAN-only HTTP server behind a QR code (`http://<TV LAN IP>:<random port>/<random token>`), shared by
 * {@link KeyPage} and {@link PhotoPage}. Enforces deadlines, request/concurrency caps, security headers, and catches
 * all Throwables (including OutOfMemoryError) so background client errors never trip `:home`'s {@link Watchdog}.
 */
final class LanServer {
    interface Handler {
        /** Handles one connection; returns true if the server has completed its one-shot job and should close. */
        boolean handle(InputStream in, OutputStream out) throws IOException;
        /** Called once when the server stops (after completion, timeout/request cap, or {@link #close()}). */
        void closed(boolean expired);
    }

    private static final int MAX_HEAD = 8192;

    final String path;
    final String url;
    private final String name;
    private final ServerSocket server;
    private final Handler handler;
    private final int maxRequests, maxAnswering, socketTimeoutMs;
    private final long openForMs;
    private final AtomicInteger answering = new AtomicInteger();
    private final AtomicLong untilNs = new AtomicLong();
    private volatile boolean closed;

    LanServer(String name, InetAddress lan, int backlog, long openForMs, int maxRequests, int maxAnswering,
              int socketTimeoutMs, Handler handler) throws IOException {
        this.name = name;
        this.openForMs = openForMs;
        this.maxRequests = maxRequests;
        this.maxAnswering = maxAnswering;
        this.socketTimeoutMs = socketTimeoutMs;
        this.handler = handler;
        byte[] random = new byte[12];
        new SecureRandom().nextBytes(random);
        path = "/" + Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        server = new ServerSocket(0, backlog, lan);
        url = "http://" + lan.getHostAddress() + ":" + server.getLocalPort() + path;
        touch();
        Thread t = new Thread(this::serve, name);
        t.setDaemon(true);
        t.start();
    }

    int port() {
        return server.getLocalPort();
    }

    boolean isClosed() {
        return closed;
    }

    /** Extends the inactivity deadline by `openForMs` from now. */
    void touch() {
        untilNs.set(System.nanoTime() + openForMs * 1_000_000L);
    }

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
                if (left <= 0 || requests >= maxRequests) {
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
                if (answering.incrementAndGet() > maxAnswering) {
                    answering.decrementAndGet();
                    try { socket.close(); } catch (IOException ignored) {}
                    continue;
                }
                Thread t = new Thread(() -> answer(socket), name + " answer");
                t.setDaemon(true);
                t.start();
            }
        } catch (Throwable e) {
            if (!closed) AppLog.w(name + ": " + e.getMessage());
        } finally {
            close();
            try {
                handler.closed(expired);
            } catch (Throwable ignored) {
            }
        }
    }

    private void answer(Socket socket) {
        try (Socket s = socket) {
            s.setSoTimeout(socketTimeoutMs);
            if (handler.handle(s.getInputStream(), s.getOutputStream())) close();
        } catch (Throwable ignored) {
            // Never escape into :home's Watchdog.
        } finally {
            answering.decrementAndGet();
        }
    }

    /**
     * The TV's private IPv4 address (10/8, 172.16/12, 192.168/16) on its Wi-Fi or Ethernet, the active network first;
     * never a VPN's nor a public one.
     */
    @SuppressWarnings("deprecation")
    static InetAddress lanAddress(Context c) {
        try {
            ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
            if (cm == null) return null;
            Network active = cm.getActiveNetwork();
            List<Network> networks = new ArrayList<>();
            if (active != null) networks.add(active);
            for (Network n : cm.getAllNetworks()) if (!n.equals(active)) networks.add(n);
            for (Network n : networks) {
                NetworkCapabilities caps = cm.getNetworkCapabilities(n);
                if (caps == null || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                        || !(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                        || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) {
                    continue;
                }
                LinkProperties link = cm.getLinkProperties(n);
                if (link == null) continue;
                for (LinkAddress a : link.getLinkAddresses()) {
                    InetAddress ip = a.getAddress();
                    if (ip instanceof Inet4Address && ip.isSiteLocalAddress()) return ip;
                }
            }
        } catch (RuntimeException e) {
            AppLog.w("lan address: " + e);
        }
        return null;
    }

    /** Reads the request line and headers up to `\r\n\r\n` before `deadlineNs`, or returns null. */
    static String readHead(InputStream in, long deadlineNs) throws IOException {
        ByteArrayOutputStream head = new ByteArrayOutputStream();
        int matched = 0, b;
        while (matched < 4 && (b = in.read()) >= 0) {
            if (head.size() >= MAX_HEAD || System.nanoTime() > deadlineNs) return null;
            head.write(b);
            matched = (b == '\r' && (matched == 0 || matched == 2)) || (b == '\n' && (matched == 1 || matched == 3))
                    ? matched + 1 : b == '\r' ? 1 : 0;
        }
        return matched == 4 ? head.toString(StandardCharsets.ISO_8859_1.name()) : null;
    }

    static long contentLength(String head) {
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

    static String queryParam(String query, String key) {
        if (query == null || query.isEmpty()) return "";
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0 && pair.substring(0, eq).equals(key)) return decodeParam(pair.substring(eq + 1));
        }
        return "";
    }

    static String decodeParam(String value) {
        if (value == null) return "";
        try {
            return URLDecoder.decode(value, "UTF-8");
        } catch (IllegalArgumentException | java.io.UnsupportedEncodingException e) {
            return "";
        }
    }

    static void respond(OutputStream out, String status, String type, byte[] body) throws IOException {
        String head = "HTTP/1.1 " + status + "\r\nContent-Type: " + type + "\r\nContent-Length: " + body.length
                + "\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nX-Content-Type-Options: nosniff"
                + "\r\nConnection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.ISO_8859_1));
        out.write(body);
        out.flush();
    }

    static void respondJson(OutputStream out, String status, String json) throws IOException {
        respond(out, status, "application/json; charset=utf-8", json.getBytes(StandardCharsets.UTF_8));
    }

    static void respondDownload(OutputStream out, String type, String fileName, byte[] body) throws IOException {
        String safe = fileName == null ? "backup.json" : fileName.replaceAll("[^a-zA-Z0-9._-]", "_");
        String head = "HTTP/1.1 200 OK\r\nContent-Type: " + type + "\r\nContent-Disposition: attachment; filename=\"" + safe
                + "\"\r\nContent-Length: " + body.length
                + "\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nX-Content-Type-Options: nosniff"
                + "\r\nConnection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.ISO_8859_1));
        out.write(body);
        out.flush();
    }

    static String esc(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            switch (ch) {
                case '&': b.append("&amp;"); break;
                case '<': b.append("&lt;"); break;
                case '>': b.append("&gt;"); break;
                case '"': b.append("&quot;"); break;
                case '\'': b.append("&#39;"); break;
                default: b.append(ch);
            }
        }
        return b.toString();
    }
}
