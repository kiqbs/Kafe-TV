package io.kafetv;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.provider.Settings;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import javax.crypto.Cipher;

/**
 * Built-in AirPlay Screen Mirroring + Audio receiver (RAOP + AirPlay Mirroring).
 * Announces the TV on the local Wi-Fi network via mDNS (`_airplay._tcp` and `_raop._tcp`) using the Android TV's own
 * device name, handles the FairPlay/Ed25519/X25519 RTSP handshake, and streams H.264 video + AAC-ELD audio to
 * {@link AirPlayActivity}.
 */
final class AirPlayServer {
    private static final String MODEL = "AppleTV3,2";
    private static final String SRCVERS = "220.68";
    private static final String PI_UUID = "2e388006-13ba-4041-9a67-25dd4a43d536";
    private static final String DISPLAY_UUID = "e0ff8a27-6738-3d56-8a16-cc53aacee925";
    private static final long FEATURES_LOW = 0x5A7FFEE6L;
    private static final long FEATURES_HIGH = 0x0L;
    private static final String FEATURES_STR = "0x5A7FFEE6,0x0";
    private static final int MAX_SESSIONS = 4;
    private static final int MAX_RTSP_LINE = 4096;
    private static final int MAX_RTSP_HEADERS = 64;

    private static final class PendingFrame {
        final byte[] data;
        final long ptsUs;

        PendingFrame(byte[] data, long ptsUs) {
            this.data = data;
            this.ptsUs = ptsUs;
        }
    }

    private static AirPlayServer instance;
    private static volatile byte[] cachedCodecConfig;
    private static volatile int cachedWidth = 1920;
    private static volatile int cachedHeight = 1080;
    private static final List<PendingFrame> pendingFrames = Collections.synchronizedList(new ArrayList<>());
    private static volatile ClientSession activeClient;

    private final Context context;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Runnable networkRefresh = this::onNetworkChanged;
    private final AtomicInteger openSessions = new AtomicInteger();
    private WifiManager.MulticastLock multicastLock;
    private WifiManager.WifiLock wifiLock;
    private ServerSocket serverSocket;
    private Thread announcerThread;
    private volatile boolean running;
    private volatile boolean mdnsRegistered;
    private String deviceIdColon;
    private String deviceIdHex;
    private String announcedName = "";
    private InetAddress announcedAddr;

    private AirPlayServer(Context c) {
        context = c.getApplicationContext();
        initPersistentIdentity();
        registerNetworkCallback();
    }

    private void registerNetworkCallback() {
        try {
            ConnectivityManager cm = context.getSystemService(ConnectivityManager.class);
            if (cm != null) {
                cm.registerDefaultNetworkCallback(new ConnectivityManager.NetworkCallback() {
                    @Override public void onAvailable(Network network) {
                        mainHandler.removeCallbacks(networkRefresh);
                        mainHandler.postDelayed(networkRefresh, 1000);
                    }
                    @Override public void onLinkPropertiesChanged(Network network, LinkProperties lp) {
                        mainHandler.removeCallbacks(networkRefresh);
                        mainHandler.postDelayed(networkRefresh, 800);
                    }
                    @Override public void onLost(Network network) {
                        mainHandler.removeCallbacks(networkRefresh);
                        mainHandler.post(AirPlayServer.this::onNetworkLost);
                    }
                });
            }
        } catch (Throwable t) {
            AppLog.w("airplay: network callback unavailable: " + t.getMessage());
        }
    }

    private synchronized void onNetworkChanged() {
        if (!Prefs.airplayEnabled()) return;
        if (!running) {
            start();
            return;
        }
        acquireMulticastLock();
        String currentName = deviceName(context);
        InetAddress currentAddr = LanServer.lanAddress(context);
        boolean changed = !currentName.equals(announcedName)
                || (currentAddr != null && !currentAddr.equals(announcedAddr));
        announcedName = currentName;
        announcedAddr = currentAddr;
        if (changed || !mdnsRegistered) {
            mdnsRegistered = false;
            if (announcerThread != null) announcerThread.interrupt();
        }
    }

    private synchronized void onNetworkLost() {
        mdnsRegistered = false;
        announcedAddr = null;
    }

    static synchronized void startIfEnabled(Context c) {
        if (!Prefs.airplayEnabled()) {
            stopServer();
            return;
        }
        if (!AirPlayCrypto.ensureLoaded()) return;
        if (instance == null) {
            instance = new AirPlayServer(c);
        }
        instance.start();
    }

    static synchronized void stopServer() {
        if (instance != null) {
            instance.stop();
        }
    }

    /** Reads the user-configured device name from Android TV system settings, with Bluetooth name and model fallbacks. */
    static String deviceName(Context c) {
        try {
            String n = Settings.Global.getString(c.getContentResolver(), Settings.Global.DEVICE_NAME);
            if (n != null && !n.trim().isEmpty()) return n.trim();
        } catch (Exception ignored) {
        }
        try {
            String n = Settings.Secure.getString(c.getContentResolver(), "bluetooth_name");
            if (n != null && !n.trim().isEmpty()) return n.trim();
        } catch (Exception ignored) {
        }
        String m = Build.MODEL;
        return m != null && !m.trim().isEmpty() ? m.trim() : "Kafe TV";
    }

    static byte[] lastCodecConfig() {
        return cachedCodecConfig;
    }

    static void onSurfaceReady(AirPlayActivity activity) {
        byte[] cfg = cachedCodecConfig;
        if (cfg != null) {
            activity.configureDecoder(cfg, cachedWidth, cachedHeight);
        }
    }

    static void disconnectActiveSession() {
        ClientSession s = activeClient;
        if (s != null) s.close();
    }

    private static void clearVideoState() {
        cachedCodecConfig = null;
        synchronized (pendingFrames) {
            pendingFrames.clear();
        }
    }

    private void initPersistentIdentity() {
        SharedPreferences sp = context.getSharedPreferences("airplay", Context.MODE_PRIVATE);
        String macHex = sp.getString("mac", null);
        String seedHex = sp.getString("seed", null);
        SecureRandom rng = new SecureRandom();
        if (macHex == null || macHex.length() != 12) {
            byte[] m = new byte[6];
            rng.nextBytes(m);
            m[0] = (byte) ((m[0] & 0xfe) | 0x02);
            StringBuilder sb = new StringBuilder(12);
            for (byte b : m) sb.append(String.format("%02X", b & 0xff));
            macHex = sb.toString();
            sp.edit().putString("mac", macHex).apply();
        }
        if (seedHex == null || seedHex.length() != 64) {
            byte[] s = new byte[32];
            rng.nextBytes(s);
            StringBuilder sb = new StringBuilder(64);
            for (byte b : s) sb.append(String.format("%02x", b & 0xff));
            seedHex = sb.toString();
            sp.edit().putString("seed", seedHex).apply();
        }
        deviceIdHex = macHex.toUpperCase(Locale.ROOT);
        StringBuilder colon = new StringBuilder(17);
        for (int i = 0; i < 6; i++) {
            if (i > 0) colon.append(':');
            colon.append(deviceIdHex, i * 2, i * 2 + 2);
        }
        deviceIdColon = colon.toString();
        AirPlayCrypto.initIdentity(hexToBytes(seedHex));
    }

    private static byte[] hexToBytes(String hex) {
        int len = hex.length() / 2;
        byte[] out = new byte[len];
        for (int i = 0; i < len; i++) {
            out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    private synchronized void start() {
        if (!Prefs.airplayEnabled()) return;
        if (!AirPlayCrypto.ensureLoaded()) return;

        String currentName = deviceName(context);
        InetAddress currentAddr = LanServer.lanAddress(context);

        if (running && serverSocket != null && !serverSocket.isClosed()) {
            acquireMulticastLock();
            boolean changed = !currentName.equals(announcedName)
                    || (currentAddr != null && !currentAddr.equals(announcedAddr));
            announcedName = currentName;
            announcedAddr = currentAddr;
            if (changed || !mdnsRegistered) {
                mdnsRegistered = false;
                if (announcerThread != null && announcerThread.isAlive()) {
                    announcerThread.interrupt();
                } else {
                    startAnnouncer();
                }
            }
            return;
        }

        announcedName = currentName;
        announcedAddr = currentAddr;
        running = true;
        acquireMulticastLock();

        try {
            if (serverSocket == null || serverSocket.isClosed()) {
                serverSocket = bindPort(5000);
                acceptLoop(serverSocket);
            }
            startAnnouncer();
            AppLog.w("airplay: listening as \"" + announcedName + "\" on port " + serverSocket.getLocalPort());
        } catch (Throwable e) {
            AppLog.w("airplay: failed to start server: " + e.getMessage());
            stop();
        }
    }

    private static ServerSocket bindPort(int preferred) throws IOException {
        ServerSocket ss = new ServerSocket();
        ss.setReuseAddress(true);
        try {
            ss.bind(new InetSocketAddress(preferred), 8);
            return ss;
        } catch (IOException busy) {
            ss.bind(new InetSocketAddress(0), 8);
            return ss;
        }
    }

    private void acceptLoop(ServerSocket server) {
        Thread t = new Thread(() -> {
            while (running && !server.isClosed()) {
                Socket sock = null;
                try {
                    sock = server.accept();
                    if (openSessions.incrementAndGet() > MAX_SESSIONS) {
                        openSessions.decrementAndGet();
                        closeQuietly(sock);
                        continue;
                    }
                    sock.setTcpNoDelay(true);
                    sock.setSoTimeout(30_000);
                    ClientSession session = new ClientSession(sock);
                    Thread worker = new Thread(session::run, "airplay-client");
                    worker.setDaemon(true);
                    worker.start();
                } catch (Throwable e) {
                    closeQuietly(sock);
                    if (running && !(e instanceof IOException && server.isClosed())) {
                        AppLog.w("airplay: accept error: " + e.getMessage());
                    }
                }
            }
        }, "airplay-rtsp");
        t.setDaemon(true);
        t.start();
    }

    private synchronized void stop() {
        running = false;
        mdnsRegistered = false;
        mainHandler.removeCallbacks(networkRefresh);
        if (announcerThread != null) {
            announcerThread.interrupt();
            announcerThread = null;
        }
        try {
            AirPlayCrypto.mdnsStop();
        } catch (Throwable ignored) {
        }
        disconnectActiveSession();
        clearVideoState();
        closeQuietly(serverSocket);
        serverSocket = null;
        releaseWifiLock();
        releaseMulticastLock();
    }

    private Map<String, String> airplayTxtMap() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("deviceid", deviceIdColon);
        m.put("features", FEATURES_STR);
        m.put("pw", "false");
        m.put("flags", "0x4");
        m.put("model", MODEL);
        m.put("pk", AirPlayCrypto.serverPublicKeyHex());
        m.put("pi", PI_UUID);
        m.put("srcvers", SRCVERS);
        m.put("vv", "2");
        return m;
    }

    private Map<String, String> raopTxtMap() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("ch", "2");
        m.put("cn", "0,1,2,3");
        m.put("da", "true");
        m.put("et", "0,3,5");
        m.put("vv", "2");
        m.put("ft", FEATURES_STR);
        m.put("am", MODEL);
        m.put("md", "0,1,2");
        m.put("rhd", "5.6.0.0");
        m.put("pw", "false");
        m.put("sr", "44100");
        m.put("ss", "16");
        m.put("sv", "false");
        m.put("tp", "UDP");
        m.put("txtvers", "1");
        m.put("sf", "0x4");
        m.put("vs", SRCVERS);
        m.put("vn", "65537");
        m.put("pk", AirPlayCrypto.serverPublicKeyHex());
        return m;
    }

    private synchronized void startAnnouncer() {
        if (announcerThread != null && announcerThread.isAlive()) {
            announcerThread.interrupt();
            return;
        }
        announcerThread = new Thread(() -> {
            while (running) {
                int port = (serverSocket != null) ? serverSocket.getLocalPort() : 5000;
                String name;
                synchronized (AirPlayServer.this) {
                    name = announcedName;
                }
                if (!mdnsRegistered) {
                    try {
                        int rc = AirPlayCrypto.mdnsStart(name, deviceIdHex, deviceIdColon,
                                AirPlayCrypto.serverPublicKeyHex(), port, port);
                        if (rc == 0) {
                            mdnsRegistered = true;
                            AppLog.w("airplay: native mdnsd registered as \"" + name + "\" on port " + port);
                        }
                    } catch (Throwable t) {
                        AppLog.w("airplay: native mdnsd error: " + t.getMessage());
                    }
                } else if (activeClient == null) {
                    try {
                        AirPlayCrypto.mdnsAnnounce();
                    } catch (Throwable ignored) {
                    }
                }

                try {
                    long delayMs = !mdnsRegistered ? 2500 : (activeClient != null ? 15_000 : 5000);
                    Thread.sleep(delayMs);
                } catch (InterruptedException e) {
                    // Woken up by network change, name change, or stop
                }
            }
        }, "airplay-mdns-announce");
        announcerThread.setDaemon(true);
        announcerThread.start();
    }

    private void acquireMulticastLock() {
        try {
            if (multicastLock == null) {
                WifiManager wm = (WifiManager) context.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                if (wm != null) {
                    multicastLock = wm.createMulticastLock("kafetv_airplay");
                    multicastLock.setReferenceCounted(false);
                }
            }
            if (multicastLock != null && !multicastLock.isHeld()) {
                multicastLock.acquire();
            }
        } catch (Exception e) {
            AppLog.w("airplay: multicast lock error: " + e.getMessage());
        }
    }

    private void releaseMulticastLock() {
        if (multicastLock != null && multicastLock.isHeld()) {
            try {
                multicastLock.release();
            } catch (Exception ignored) {
            }
        }
    }

    private void acquireWifiLock() {
        try {
            if (wifiLock == null) {
                WifiManager wm = (WifiManager) context.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                if (wm != null) {
                    int mode = Build.VERSION.SDK_INT >= 29
                            ? WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                            : WifiManager.WIFI_MODE_FULL_HIGH_PERF;
                    wifiLock = wm.createWifiLock(mode, "kafetv_airplay_stream");
                    wifiLock.setReferenceCounted(false);
                }
            }
            if (wifiLock != null && !wifiLock.isHeld()) {
                wifiLock.acquire();
            }
        } catch (Exception e) {
            AppLog.w("airplay: wifi lock error: " + e.getMessage());
        }
    }

    private void releaseWifiLock() {
        if (wifiLock != null && wifiLock.isHeld()) {
            try {
                wifiLock.release();
            } catch (Exception ignored) {
            }
        }
    }

    // MARK: - Per-Connection RTSP + Mirroring + Audio Session

    private final class ClientSession {
        private final Socket controlSocket;
        private final InetAddress clientAddr;
        private final AirPlayCrypto.Session crypto = new AirPlayCrypto.Session();
        private volatile boolean alive = true;
        private ServerSocket eventServer;
        private volatile Socket eventClientSocket;
        private DatagramSocket timingSocket;
        private ServerSocket mirrorServer;
        private volatile Socket mirrorStreamSocket;
        private DatagramSocket audioDataSocket;
        private DatagramSocket audioControlSocket;
        private Cipher videoCipher;
        private AudioTrack audioTrack;
        private MediaCodec audioDecoder;
        private int audioCompressionType = 8;

        ClientSession(Socket controlSocket) {
            this.controlSocket = controlSocket;
            this.clientAddr = controlSocket.getInetAddress();
        }

        void run() {
            try {
                InputStream in = controlSocket.getInputStream();
                OutputStream out = controlSocket.getOutputStream();
                while (alive && !controlSocket.isClosed()) {
                    RtspRequest req;
                    try {
                        req = readRequest(in);
                    } catch (SocketTimeoutException idle) {
                        if (activeClient == this) continue;
                        break;
                    }
                    if (req == null) break;
                    handleRequest(req, out);
                }
            } catch (Throwable e) {
                if (alive) AppLog.w("airplay: session ended: " + e.getMessage());
            } finally {
                openSessions.decrementAndGet();
                close();
            }
        }

        private void handleRequest(RtspRequest req, OutputStream out) throws Exception {
            String method = req.method;
            String url = req.url;
            String cseq = req.headers.get("cseq");
            Map<String, String> resHeaders = new LinkedHashMap<>();
            if (cseq != null) resHeaders.put("CSeq", cseq);
            resHeaders.put("Server", "AirTunes/" + SRCVERS);
            byte[] body = null;
            int status = 200;
            String statusText = "OK";

            if ("GET".equals(method) && (url.startsWith("/info") || "/server-info".equals(url))) {
                resHeaders.put("Content-Type", "application/x-apple-binary-plist");
                body = buildInfoPlist();
            } else if ("POST".equals(method) && "/pair-pin-start".equals(url)) {
                body = new byte[0];
            } else if ("POST".equals(method) && "/pair-setup".equals(url)) {
                resHeaders.put("Content-Type", "application/octet-stream");
                body = crypto.pairSetup();
            } else if ("POST".equals(method) && "/pair-verify".equals(url)) {
                resHeaders.put("Content-Type", "application/octet-stream");
                body = crypto.pairVerify(req.body);
                if (body == null) {
                    status = 400;
                    statusText = "Bad Request";
                }
            } else if ("POST".equals(method) && "/fp-setup".equals(url)) {
                resHeaders.put("Content-Type", "application/octet-stream");
                body = crypto.fairPlaySetup(req.body);
                if (body == null) {
                    status = 501;
                    statusText = "Not Implemented";
                }
            } else if ("OPTIONS".equals(method)) {
                resHeaders.put("Public", "SETUP, RECORD, PAUSE, FLUSH, TEARDOWN, OPTIONS, GET_PARAMETER, SET_PARAMETER");
            } else if ("SETUP".equals(method)) {
                resHeaders.put("Content-Type", "application/x-apple-binary-plist");
                body = handleSetup(req.body);
            } else if ("RECORD".equals(method)) {
                resHeaders.put("Audio-Latency", "11025");
                resHeaders.put("Audio-Jack-Status", "connected; type=analog");
            } else if ("GET_PARAMETER".equals(method)) {
                resHeaders.put("Content-Type", "text/parameters");
                body = "volume: 0.000000\r\n".getBytes(StandardCharsets.US_ASCII);
            } else if ("SET_PARAMETER".equals(method)) {
                handleSetParameter(req);
            } else if ("POST".equals(method) && ("/feedback".equals(url) || "/audioMode".equals(url))) {
                body = new byte[0];
            } else if ("FLUSH".equals(method)) {
                body = new byte[0];
            } else if ("TEARDOWN".equals(method)) {
                handleTeardown(req.body);
                body = new byte[0];
            }

            if (body == null) body = new byte[0];
            resHeaders.put("Content-Length", Integer.toString(body.length));
            StringBuilder head = new StringBuilder();
            head.append("RTSP/1.0 ").append(status).append(' ').append(statusText).append("\r\n");
            for (Map.Entry<String, String> e : resHeaders.entrySet()) {
                head.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
            }
            head.append("\r\n");
            synchronized (out) {
                out.write(head.toString().getBytes(StandardCharsets.US_ASCII));
                if (body.length > 0) out.write(body);
                out.flush();
            }
        }

        private byte[] buildInfoPlist() throws IOException {
            Map<String, Object> root = new LinkedHashMap<>();
            root.put("txtAirPlay", AirPlayCrypto.buildTxtBytes(airplayTxtMap()));
            root.put("txtRAOP", AirPlayCrypto.buildTxtBytes(raopTxtMap()));
            root.put("features", (FEATURES_HIGH << 32) | FEATURES_LOW);
            root.put("name", announcedName.isEmpty() ? deviceName(context) : announcedName);
            root.put("deviceID", deviceIdColon);
            root.put("macAddress", deviceIdColon);
            root.put("model", MODEL);
            root.put("sourceVersion", SRCVERS);
            root.put("vv", 2L);
            root.put("statusFlags", 68L);
            root.put("keepAliveLowPower", Boolean.TRUE);
            root.put("keepAliveSendStatsAsBody", Boolean.TRUE);
            root.put("pi", PI_UUID);
            root.put("pk", AirPlayCrypto.serverPublicKey());
            root.put("initialVolume", 0.0);

            List<Object> audioFormats = new ArrayList<>();
            for (long t : new long[] {100L, 101L}) {
                Map<String, Object> af = new LinkedHashMap<>();
                af.put("type", t);
                af.put("audioInputFormats", 0x3fffffcL);
                af.put("audioOutputFormats", 0x3fffffcL);
                audioFormats.add(af);
            }
            root.put("audioFormats", audioFormats);

            List<Object> audioLatencies = new ArrayList<>();
            for (long t : new long[] {100L, 101L}) {
                Map<String, Object> al = new LinkedHashMap<>();
                al.put("type", t);
                al.put("audioType", "default");
                al.put("inputLatencyMicros", 0L);
                al.put("outputLatencyMicros", 0L);
                audioLatencies.add(al);
            }
            root.put("audioLatencies", audioLatencies);

            List<Object> displays = new ArrayList<>();
            Map<String, Object> d0 = new LinkedHashMap<>();
            d0.put("uuid", DISPLAY_UUID);
            d0.put("widthPhysical", 0L);
            d0.put("heightPhysical", 0L);
            d0.put("width", 1920L);
            d0.put("height", 1080L);
            d0.put("widthPixels", 1920L);
            d0.put("heightPixels", 1080L);
            d0.put("rotation", Boolean.FALSE);
            d0.put("refreshRate", 1.0 / 60.0);
            d0.put("maxFPS", 60L);
            d0.put("overscanned", Boolean.TRUE);
            d0.put("features", 14L);
            displays.add(d0);
            root.put("displays", displays);

            return BinaryPlist.write(root);
        }

        @SuppressWarnings("unchecked")
        private byte[] handleSetup(byte[] body) throws Exception {
            Map<String, Object> req = BinaryPlist.parse(body);
            Map<String, Object> res = new LinkedHashMap<>();

            Object ekeyObj = req.get("ekey");
            Object eivObj = req.get("eiv");
            if (ekeyObj instanceof byte[] && eivObj instanceof byte[]) {
                ClientSession prev = activeClient;
                if (prev != null && prev != this) prev.close();
                clearVideoState();
                activeClient = this;
                acquireWifiLock();

                crypto.setupKeys((byte[]) ekeyObj, (byte[]) eivObj);
                int remoteTimingPort = req.get("timingPort") instanceof Number
                        ? ((Number) req.get("timingPort")).intValue() : 0;
                int localTimingPort = startTimingThread(remoteTimingPort);
                int localEventPort = startEventServer();
                res.put("timingPort", (long) localTimingPort);
                res.put("eventPort", (long) localEventPort);
            }

            Object streamsObj = req.get("streams");
            if (streamsObj instanceof List) {
                List<?> reqStreams = (List<?>) streamsObj;
                List<Object> resStreams = new ArrayList<>();
                for (Object item : reqStreams) {
                    if (!(item instanceof Map)) continue;
                    Map<String, Object> sMap = (Map<String, Object>) item;
                    int type = sMap.get("type") instanceof Number ? ((Number) sMap.get("type")).intValue() : -1;
                    if (type == 110) {
                        long streamConnId = sMap.get("streamConnectionID") instanceof Number
                                ? ((Number) sMap.get("streamConnectionID")).longValue() : 0L;
                        videoCipher = crypto.createVideoCipher(streamConnId);
                        int dataPort = startMirrorServer();
                        AirPlayActivity.open(context);
                        Map<String, Object> rStream = new LinkedHashMap<>();
                        rStream.put("type", 110L);
                        rStream.put("dataPort", (long) dataPort);
                        resStreams.add(rStream);
                    } else if (type == 96) {
                        if (sMap.get("ct") instanceof Number) {
                            audioCompressionType = ((Number) sMap.get("ct")).intValue();
                        }
                        int[] ports = startAudioServer();
                        Map<String, Object> rStream = new LinkedHashMap<>();
                        rStream.put("type", 96L);
                        rStream.put("dataPort", (long) ports[0]);
                        rStream.put("controlPort", (long) ports[1]);
                        resStreams.add(rStream);
                    }
                }
                res.put("streams", resStreams);
            }

            return BinaryPlist.write(res);
        }

        private void handleSetParameter(RtspRequest req) {
            String ct = req.headers.get("content-type");
            if (ct != null && ct.contains("text/parameters") && req.body != null) {
                String text = new String(req.body, StandardCharsets.US_ASCII);
                for (String line : text.split("\r?\n")) {
                    if (line.startsWith("volume:")) {
                        try {
                            float db = Float.parseFloat(line.substring(7).trim());
                            float gain = db <= -30f ? 0f : (float) Math.pow(10.0, db / 20.0);
                            AudioTrack at = audioTrack;
                            if (at != null) at.setVolume(Math.max(0f, Math.min(1f, gain)));
                        } catch (Exception ignored) {
                        }
                    }
                }
            }
        }

        @SuppressWarnings("unchecked")
        private void handleTeardown(byte[] body) {
            if (body != null && body.length > 0) {
                Map<String, Object> req = BinaryPlist.parse(body);
                Object streamsObj = req.get("streams");
                if (streamsObj instanceof List) {
                    List<?> list = (List<?>) streamsObj;
                    for (Object o : list) {
                        if (o instanceof Map) {
                            int type = ((Map<String, Object>) o).get("type") instanceof Number
                                     ? ((Number) ((Map<String, Object>) o).get("type")).intValue() : -1;
                            if (type == 110) {
                                stopMirrorStream();
                                clearVideoState();
                                AirPlayActivity.closeActive();
                            } else if (type == 96) {
                                stopAudioStream();
                            }
                        }
                    }
                    return;
                }
            }
            close();
        }

        private int startEventServer() throws IOException {
            if (eventServer != null) return eventServer.getLocalPort();
            eventServer = new ServerSocket(0);
            eventServer.setSoTimeout(15_000);
            int port = eventServer.getLocalPort();
            Thread t = new Thread(() -> {
                try {
                    Socket s = eventServer.accept();
                    eventClientSocket = s;
                    closeQuietly(eventServer);
                    InputStream in = s.getInputStream();
                    byte[] buf = new byte[512];
                    while (alive && in.read(buf) >= 0) {
                        // Keep event channel open until session ends
                    }
                } catch (Throwable ignored) {
                } finally {
                    closeQuietly(eventClientSocket);
                    closeQuietly(eventServer);
                }
            }, "airplay-event");
            t.setDaemon(true);
            t.start();
            return port;
        }

        private int startTimingThread(int remotePort) throws IOException {
            if (timingSocket != null) return timingSocket.getLocalPort();
            timingSocket = new DatagramSocket(0);
            timingSocket.setSoTimeout(3000);
            if (remotePort > 0 && clientAddr != null) {
                Thread t = new Thread(() -> {
                    byte[] req = new byte[32];
                    byte[] resp = new byte[32];
                    req[0] = (byte) 0x80;
                    req[1] = (byte) 0xd2;
                    req[3] = 0x07;
                    while (alive && timingSocket != null && !timingSocket.isClosed()) {
                        try {
                            long nowMs = System.currentTimeMillis();
                            long sec = (nowMs / 1000L) + 2208988800L;
                            long frac = ((nowMs % 1000L) << 32) / 1000L;
                            ByteBuffer.wrap(req, 24, 8).putInt((int) sec).putInt((int) frac);
                            DatagramPacket p = new DatagramPacket(req, req.length, clientAddr, remotePort);
                            timingSocket.send(p);
                            DatagramPacket rp = new DatagramPacket(resp, resp.length);
                            timingSocket.receive(rp);
                        } catch (Throwable ignored) {
                        }
                        try {
                            Thread.sleep(3000);
                        } catch (InterruptedException e) {
                            break;
                        }
                    }
                }, "airplay-ntp");
                t.setDaemon(true);
                t.start();
            }
            return timingSocket.getLocalPort();
        }

        private int startMirrorServer() throws IOException {
            stopMirrorStream();
            mirrorServer = new ServerSocket();
            mirrorServer.setReuseAddress(true);
            mirrorServer.setReceiveBufferSize(512 * 1024);
            mirrorServer.bind(new InetSocketAddress(0));
            mirrorServer.setSoTimeout(15_000);
            int port = mirrorServer.getLocalPort();
            Thread t = new Thread(this::runMirrorLoop, "airplay-mirror");
            t.setDaemon(true);
            t.start();
            return port;
        }

        private long ntpToMicros(long rawNtp) {
            long sec = (rawNtp >>> 32) & 0xffffffffL;
            long frac = rawNtp & 0xffffffffL;
            return sec * 1_000_000L + ((frac * 1_000_000L) >>> 32);
        }

        private void runMirrorLoop() {
            try {
                try {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY);
                } catch (Throwable ignored) {
                }
                Socket stream = mirrorServer.accept();
                mirrorStreamSocket = stream;
                closeQuietly(mirrorServer);
                mirrorServer = null;
                stream.setReceiveBufferSize(512 * 1024);
                stream.setTcpNoDelay(true);
                stream.setSoTimeout(15_000);
                DataInputStream in = new DataInputStream(new BufferedInputStream(stream.getInputStream(), 65536));
                byte[] header = new byte[128];
                byte[] payloadBuf = new byte[256 * 1024];
                byte[] decryptBuf = new byte[256 * 1024];
                long firstNtpUs = -1L;
                long lastPtsUs = 0L;
                long sessionStartNs = System.nanoTime();

                while (alive && !stream.isClosed()) {
                    try {
                        in.readFully(header);
                    } catch (SocketTimeoutException idle) {
                        continue;
                    }
                    int payloadSize = AirPlayCrypto.readIntLE(header, 0);
                    int payloadType = header[4] & 0xff;
                    if (payloadSize < 0 || payloadSize > 8 * 1024 * 1024) break;

                    if (payloadSize > payloadBuf.length) {
                        int newCap = Math.min(8 * 1024 * 1024, Math.max(payloadBuf.length * 2, payloadSize));
                        payloadBuf = new byte[newCap];
                        if (decryptBuf.length < newCap) {
                            decryptBuf = new byte[newCap];
                        }
                    }
                    if (payloadSize > 0) {
                        in.readFully(payloadBuf, 0, payloadSize);
                    }

                    long rawNtp = AirPlayCrypto.readLongLE(header, 8);
                    long ptsUs;
                    if (rawNtp != 0) {
                        long ntpUs = ntpToMicros(rawNtp);
                        if (firstNtpUs < 0 || ntpUs < firstNtpUs) {
                            firstNtpUs = ntpUs;
                        }
                        ptsUs = ntpUs - firstNtpUs;
                        if (ptsUs <= lastPtsUs) {
                            ptsUs = lastPtsUs + 1L;
                        }
                        lastPtsUs = ptsUs;
                    } else {
                        ptsUs = Math.max(lastPtsUs + 1L, (System.nanoTime() - sessionStartNs) / 1000L);
                        lastPtsUs = ptsUs;
                    }

                    if (payloadType == 0x01) {
                        int w = Math.round(AirPlayCrypto.readFloatLE(header, 56));
                        int h = Math.round(AirPlayCrypto.readFloatLE(header, 60));
                        if (w <= 0 || h <= 0) {
                            w = Math.round(AirPlayCrypto.readFloatLE(header, 40));
                            h = Math.round(AirPlayCrypto.readFloatLE(header, 44));
                        }
                        boolean sizeChanged = false;
                        if (w > 0 && h > 0 && (w != cachedWidth || h != cachedHeight)) {
                            cachedWidth = w;
                            cachedHeight = h;
                            sizeChanged = true;
                        }
                        byte[] annexB = avccToAnnexBConfig(payloadBuf, payloadSize);
                        if (annexB != null && (sizeChanged || !Arrays.equals(annexB, cachedCodecConfig))) {
                            cachedCodecConfig = annexB;
                            AirPlayActivity act = AirPlayActivity.active();
                            if (act != null) {
                                act.configureDecoder(annexB, cachedWidth, cachedHeight);
                            } else {
                                AirPlayActivity.open(context);
                            }
                        }
                    } else if (payloadType == 0x00 && payloadSize > 0 && videoCipher != null) {
                        int decLen = videoCipher.update(payloadBuf, 0, payloadSize, decryptBuf, 0);
                        if (decLen > 0 && convertLengthPrefixedToAnnexB(decryptBuf, decLen)) {
                            AirPlayActivity act = AirPlayActivity.active();
                            if (act != null && act.hasSurface()) {
                                synchronized (pendingFrames) {
                                    if (!pendingFrames.isEmpty()) {
                                        for (PendingFrame f : pendingFrames) {
                                            act.decodeFrame(f.data, f.ptsUs);
                                        }
                                        pendingFrames.clear();
                                    }
                                }
                                act.decodeFrame(decryptBuf, 0, decLen, ptsUs);
                            } else {
                                synchronized (pendingFrames) {
                                    if (pendingFrames.size() > 30) pendingFrames.clear();
                                    pendingFrames.add(new PendingFrame(Arrays.copyOf(decryptBuf, decLen), ptsUs));
                                }
                            }
                        }
                    }
                }
            } catch (EOFException ignored) {
            } catch (Throwable e) {
                if (alive) AppLog.w("airplay: mirror stream closed: " + e.getMessage());
            } finally {
                stopMirrorStream();
                AirPlayActivity.closeActive();
            }
        }

        private byte[] avccToAnnexBConfig(byte[] avcc, int avccLen) {
            if (avcc == null || avccLen < 11) return null;
            int spsSize = ((avcc[6] & 0xff) << 8) | (avcc[7] & 0xff);
            if (8 + spsSize + 3 > avccLen) return null;
            int ppsSize = ((avcc[8 + spsSize + 1] & 0xff) << 8) | (avcc[8 + spsSize + 2] & 0xff);
            if (8 + spsSize + 3 + ppsSize > avccLen) return null;

            byte[] out = new byte[4 + spsSize + 4 + ppsSize];
            out[3] = 1;
            System.arraycopy(avcc, 8, out, 4, spsSize);
            out[4 + spsSize + 3] = 1;
            System.arraycopy(avcc, 8 + spsSize + 3, out, 4 + spsSize + 4, ppsSize);
            return out;
        }

        private boolean convertLengthPrefixedToAnnexB(byte[] data, int len) {
            int pos = 0;
            while (pos < len) {
                if (pos + 4 > len) return false;
                int naluLen = ((data[pos] & 0xff) << 24)
                        | ((data[pos + 1] & 0xff) << 16)
                        | ((data[pos + 2] & 0xff) << 8)
                        | (data[pos + 3] & 0xff);
                if (naluLen <= 0 || pos + 4 + naluLen > len) return false;
                data[pos] = 0;
                data[pos + 1] = 0;
                data[pos + 2] = 0;
                data[pos + 3] = 1;
                pos += 4 + naluLen;
            }
            return pos == len;
        }

        private int[] startAudioServer() throws IOException {
            stopAudioStream();
            try {
                audioDataSocket = new DatagramSocket(0);
                audioDataSocket.setSoTimeout(5000);
                audioControlSocket = new DatagramSocket(0);
            } catch (IOException e) {
                closeQuietly(audioDataSocket);
                closeQuietly(audioControlSocket);
                audioDataSocket = null;
                audioControlSocket = null;
                throw e;
            }
            Thread t = new Thread(this::runAudioLoop, "airplay-audio");
            t.setDaemon(true);
            t.start();
            return new int[] {audioDataSocket.getLocalPort(), audioControlSocket.getLocalPort()};
        }

        private void runAudioLoop() {
            try {
                try {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
                } catch (Throwable ignored) {
                }
                int minBuf = AudioTrack.getMinBufferSize(44100, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
                audioTrack = new AudioTrack.Builder()
                        .setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                                .build())
                        .setAudioFormat(new AudioFormat.Builder()
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setSampleRate(44100)
                                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                                .build())
                        .setBufferSizeInBytes(Math.max(minBuf * 2, 16384))
                        .setTransferMode(AudioTrack.MODE_STREAM)
                        .build();
                audioTrack.play();

                if (audioCompressionType == 8) {
                    audioDecoder = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
                    MediaFormat fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, 44100, 2);
                    byte[] eldAsc = new byte[] {(byte) 0xF8, (byte) 0xE8, (byte) 0x50, (byte) 0x00};
                    fmt.setByteBuffer("csd-0", ByteBuffer.wrap(eldAsc));
                    audioDecoder.configure(fmt, null, null, 0);
                    audioDecoder.start();
                }
                AppLog.w("airplay: audio loop started (ct=" + audioCompressionType + ", port="
                        + (audioDataSocket != null ? audioDataSocket.getLocalPort() : -1) + ")");

                byte[] buf = new byte[2048];
                byte[] decBuf = new byte[2048];
                byte[] pcmBuf = new byte[8192];
                DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                int lastSeq = -1;
                boolean loggedFirstPkt = false;
                MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();

                while (alive && audioDataSocket != null && !audioDataSocket.isClosed()) {
                    try {
                        audioDataSocket.receive(pkt);
                    } catch (SocketTimeoutException idle) {
                        continue;
                    }
                    int len = pkt.getLength();
                    if (len <= 12) continue;
                    if (len == 16 && buf[12] == 0x00 && buf[13] == 0x68 && buf[14] == 0x34 && buf[15] == 0x00) {
                        continue;
                    }
                    int seq = ((buf[2] & 0xff) << 8) | (buf[3] & 0xff);
                    if (lastSeq != -1) {
                        int diff = (short) (seq - lastSeq);
                        if (diff <= 0) continue;
                    }
                    lastSeq = seq;

                    int decLen = crypto.decryptAudioPacket(buf, 12, len - 12, decBuf);
                    if (decLen <= 0) continue;
                    if (!loggedFirstPkt) {
                        loggedFirstPkt = true;
                        AppLog.w("airplay: first audio packet len=" + decLen);
                    }

                    if (audioDecoder != null) {
                        int inIdx = audioDecoder.dequeueInputBuffer(5000);
                        if (inIdx >= 0) {
                            ByteBuffer inBuf = audioDecoder.getInputBuffer(inIdx);
                            if (inBuf != null) {
                                inBuf.clear();
                                int n = Math.min(decLen, inBuf.remaining());
                                inBuf.put(decBuf, 0, n);
                                audioDecoder.queueInputBuffer(inIdx, 0, n, 0, 0);
                            }
                        }
                        int outIdx;
                        while ((outIdx = audioDecoder.dequeueOutputBuffer(info, 0)) >= 0) {
                            ByteBuffer outBuf = audioDecoder.getOutputBuffer(outIdx);
                            if (outBuf != null && info.size > 0) {
                                if (pcmBuf.length < info.size) pcmBuf = new byte[info.size];
                                outBuf.position(info.offset);
                                outBuf.get(pcmBuf, 0, info.size);
                                audioTrack.write(pcmBuf, 0, info.size);
                            }
                            audioDecoder.releaseOutputBuffer(outIdx, false);
                        }
                    }
                }
            } catch (Throwable t) {
                if (alive) AppLog.w("airplay: audio loop error: " + t.getMessage());
            } finally {
                stopAudioStream();
            }
        }

        private void stopMirrorStream() {
            closeQuietly(mirrorStreamSocket);
            closeQuietly(mirrorServer);
            mirrorStreamSocket = null;
            mirrorServer = null;
        }

        private void stopAudioStream() {
            closeQuietly(audioDataSocket);
            closeQuietly(audioControlSocket);
            audioDataSocket = null;
            audioControlSocket = null;
            if (audioDecoder != null) {
                try { audioDecoder.stop(); } catch (Exception ignored) {}
                try { audioDecoder.release(); } catch (Exception ignored) {}
                audioDecoder = null;
            }
            if (audioTrack != null) {
                try { audioTrack.stop(); } catch (Exception ignored) {}
                try { audioTrack.release(); } catch (Exception ignored) {}
                audioTrack = null;
            }
        }

        void close() {
            if (!alive) return;
            alive = false;
            if (activeClient == this) {
                activeClient = null;
                releaseWifiLock();
                clearVideoState();
                AirPlayActivity.closeActive();
            }
            stopMirrorStream();
            stopAudioStream();
            closeQuietly(eventClientSocket);
            closeQuietly(eventServer);
            closeQuietly(timingSocket);
            closeQuietly(controlSocket);
        }
    }

    // MARK: - RTSP Wire Reader

    private static final class RtspRequest {
        String method;
        String url;
        final Map<String, String> headers = new HashMap<>();
        byte[] body;
    }

    private static RtspRequest readRequest(InputStream in) throws IOException {
        String firstLine = readLine(in);
        if (firstLine == null) return null;
        while (firstLine.isEmpty()) {
            firstLine = readLine(in);
            if (firstLine == null) return null;
        }
        String[] parts = firstLine.split(" ");
        if (parts.length < 2) return null;
        RtspRequest req = new RtspRequest();
        req.method = parts[0].trim();
        req.url = parts[1].trim();

        String line;
        int headerCount = 0;
        while ((line = readLine(in)) != null && !line.isEmpty()) {
            if (++headerCount > MAX_RTSP_HEADERS) throw new IOException("too many headers");
            int colon = line.indexOf(':');
            if (colon > 0) {
                String k = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                String v = line.substring(colon + 1).trim();
                req.headers.put(k, v);
            }
        }
        String cl = req.headers.get("content-length");
        if (cl != null) {
            int len;
            try {
                len = Integer.parseInt(cl);
            } catch (NumberFormatException e) {
                throw new IOException("invalid content-length");
            }
            if (len < 0 || len > 4 * 1024 * 1024) throw new IOException("body too large");
            if (len > 0) {
                req.body = new byte[len];
                int read = 0;
                while (read < len) {
                    int n = in.read(req.body, read, len - read);
                    if (n < 0) throw new EOFException();
                    read += n;
                }
            }
        }
        return req;
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream(128);
        int b;
        boolean gotAny = false;
        while ((b = in.read()) != -1) {
            gotAny = true;
            if (b == '\n') break;
            if (b != '\r') {
                if (buf.size() >= MAX_RTSP_LINE) throw new IOException("line too long");
                buf.write(b);
            }
        }
        if (!gotAny && buf.size() == 0) return null;
        return new String(buf.toByteArray(), StandardCharsets.US_ASCII);
    }

    private static void closeQuietly(ServerSocket s) {
        if (s != null) try { s.close(); } catch (Exception ignored) {}
    }

    private static void closeQuietly(Socket s) {
        if (s != null) try { s.close(); } catch (Exception ignored) {}
    }

    private static void closeQuietly(DatagramSocket s) {
        if (s != null) try { s.close(); } catch (Exception ignored) {}
    }
}
