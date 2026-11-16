package io.freemytv;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.DataInputStream;
import java.io.EOFException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;

/**
 * On-demand ultra-low-latency Windows Wireless Monitor receiver.
 * Runs only while this screen is in the foreground: opens TCP port 5500 for framed H.264 streaming and UDP port 5501
 * for automatic PC discovery. Pressing Home or Back immediately kills the connection and shuts down the sockets.
 */
public final class MonitorActivity extends Activity implements SurfaceHolder.Callback {
    static final int STREAM_PORT = 5500;
    static final int DISCOVERY_PORT = 5501;

    private final Handler main = new Handler(Looper.getMainLooper());
    private SurfaceView surfaceView;
    private LinearLayout waitingBox;
    private TextView statusLabel;
    private Surface surface;
    private MediaCodec decoder;
    private final Object codecLock = new Object();

    private volatile boolean active;
    private ServerSocket serverSocket;
    private Socket clientSocket;
    private DatagramSocket discoverySocket;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_FULLSCREEN);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.rgb(10, 12, 18));

        surfaceView = new SurfaceView(this);
        surfaceView.getHolder().addCallback(this);
        root.addView(surfaceView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));

        waitingBox = new LinearLayout(this);
        waitingBox.setOrientation(LinearLayout.VERTICAL);
        waitingBox.setGravity(Gravity.CENTER);
        int padH = dp(48), padV = dp(36);
        waitingBox.setPadding(padH, padV, padH, padV);
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(Color.argb(210, 24, 28, 38));
        cardBg.setCornerRadius(dp(24));
        cardBg.setStroke(dp(1), Color.argb(60, 255, 255, 255));
        waitingBox.setBackground(cardBg);

        TextView title = new TextView(this);
        title.setText("Monitor \u00b7 " + AirPlayServer.deviceName(this));
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        title.setGravity(Gravity.CENTER);
        waitingBox.addView(title);

        statusLabel = new TextView(this);
        statusLabel.setText("Aguardando conex\u00e3o do Windows...");
        statusLabel.setTextColor(Color.rgb(190, 200, 215));
        statusLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        statusLabel.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = dp(12);
        waitingBox.addView(statusLabel, subLp);

        TextView addrView = new TextView(this);
        addrView.setText(localIpAddress() + ":" + STREAM_PORT);
        addrView.setTextColor(Color.rgb(120, 180, 255));
        addrView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        addrView.setTypeface(Typeface.MONOSPACE);
        addrView.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams ipLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ipLp.topMargin = dp(16);
        waitingBox.addView(addrView, ipLp);

        FrameLayout.LayoutParams boxLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        root.addView(waitingBox, boxLp);

        setContentView(root);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onStart() {
        super.onStart();
        startServer();
    }

    @Override
    protected void onPause() {
        super.onPause();
        // Pressing Home or switching apps immediately terminates the monitor connection and closes this screen.
        stopServer();
        if (!isFinishing()) {
            finish();
        }
    }

    @Override
    protected void onStop() {
        stopServer();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        stopServer();
        super.onDestroy();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_ESCAPE) {
            stopServer();
            finish();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        surface = holder.getSurface();
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        surface = holder.getSurface();
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        surface = null;
        releaseDecoder();
    }

    private synchronized void startServer() {
        if (active) return;
        active = true;
        new Thread(this::runDiscoveryResponder, "monitor-discovery").start();
        new Thread(this::runStreamServer, "monitor-stream").start();
    }

    private synchronized void stopServer() {
        active = false;
        closeQuietly(clientSocket);
        closeQuietly(serverSocket);
        closeQuietly(discoverySocket);
        clientSocket = null;
        serverSocket = null;
        discoverySocket = null;
        releaseDecoder();
    }

    private void runDiscoveryResponder() {
        try {
            discoverySocket = new DatagramSocket(null);
            discoverySocket.setReuseAddress(true);
            discoverySocket.setBroadcast(true);
            discoverySocket.bind(new InetSocketAddress(DISCOVERY_PORT));
            byte[] buf = new byte[256];
            String tvName = AirPlayServer.deviceName(this);

            while (active && discoverySocket != null && !discoverySocket.isClosed()) {
                DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                discoverySocket.receive(pkt);
                String msg = new String(pkt.getData(), 0, pkt.getLength(), StandardCharsets.UTF_8).trim();
                if (msg.startsWith("FREEMYTV_MONITOR_DISCOVER")) {
                    byte[] reply = ("FREEMYTV_MONITOR_HERE:" + STREAM_PORT + ":" + tvName).getBytes(StandardCharsets.UTF_8);
                    DatagramPacket out = new DatagramPacket(reply, reply.length, pkt.getAddress(), pkt.getPort());
                    discoverySocket.send(out);
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void runStreamServer() {
        try {
            serverSocket = new ServerSocket();
            serverSocket.setReuseAddress(true);
            serverSocket.bind(new InetSocketAddress(STREAM_PORT), 2);
            AppLog.w("monitor: waiting for Windows connection on port " + STREAM_PORT);

            while (active && serverSocket != null && !serverSocket.isClosed()) {
                Socket sock = serverSocket.accept();
                sock.setTcpNoDelay(true);
                Socket prev = clientSocket;
                clientSocket = sock;
                closeQuietly(prev);

                main.post(() -> waitingBox.setVisibility(View.GONE));
                AppLog.w("monitor: Windows connected from " + sock.getInetAddress().getHostAddress());
                handleClientStream(sock);
                if (active) {
                    main.post(() -> {
                        statusLabel.setText("Conex\u00e3o encerrada. Aguardando Windows...");
                        waitingBox.setVisibility(View.VISIBLE);
                    });
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void handleClientStream(Socket sock) {
        releaseDecoder();
        try {
            DataInputStream in = new DataInputStream(sock.getInputStream());
            byte[] pendingConfig = null;
            long ptsUs = 0;

            while (active && !sock.isClosed()) {
                int pktType = in.readUnsignedByte();
                int len = in.readInt();
                if (len <= 0 || len > 8 * 1024 * 1024) break;
                byte[] data = new byte[len];
                in.readFully(data);

                if (pktType == 0) {
                    // SPS + PPS Annex-B codec configuration
                    pendingConfig = data;
                    initDecoder(data);
                } else if (pktType == 1) {
                    byte[] frame;
                    if (pendingConfig != null) {
                        frame = new byte[pendingConfig.length + data.length];
                        System.arraycopy(pendingConfig, 0, frame, 0, pendingConfig.length);
                        System.arraycopy(data, 0, frame, pendingConfig.length, data.length);
                        pendingConfig = null;
                    } else {
                        frame = data;
                    }
                    ptsUs += 16_667L;
                    decodeFrame(frame, ptsUs);
                }
            }
        } catch (EOFException ignored) {
        } catch (Exception ignored) {
        } finally {
            releaseDecoder();
        }
    }

    private void initDecoder(byte[] csd0) {
        synchronized (codecLock) {
            if (decoder != null) return;
            Surface s = surface;
            if (s == null || !s.isValid()) return;
            try {
                decoder = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
                MediaFormat fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 1920, 1080);
                if (csd0 != null && csd0.length > 0) {
                    fmt.setByteBuffer("csd-0", ByteBuffer.wrap(csd0));
                }
                if (Build.VERSION.SDK_INT >= 30) {
                    fmt.setInteger(MediaFormat.KEY_LOW_LATENCY, 1);
                }
                fmt.setInteger(MediaFormat.KEY_PRIORITY, 0);
                decoder.configure(fmt, s, null, 0);
                decoder.start();
            } catch (Exception e) {
                AppLog.w("monitor: decoder error: " + e.getMessage());
                releaseDecoder();
            }
        }
    }

    private void decodeFrame(byte[] annexBFrame, long ptsUs) {
        synchronized (codecLock) {
            if (decoder == null) {
                initDecoder(null);
                if (decoder == null) return;
            }
            try {
                int inIdx = decoder.dequeueInputBuffer(8_000);
                if (inIdx >= 0) {
                    ByteBuffer inBuf = decoder.getInputBuffer(inIdx);
                    if (inBuf != null) {
                        inBuf.clear();
                        int copyLen = Math.min(annexBFrame.length, inBuf.remaining());
                        inBuf.put(annexBFrame, 0, copyLen);
                        decoder.queueInputBuffer(inIdx, 0, copyLen, ptsUs, 0);
                    }
                }
                MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
                int outIdx;
                while ((outIdx = decoder.dequeueOutputBuffer(info, 0)) >= 0) {
                    decoder.releaseOutputBuffer(outIdx, true);
                }
            } catch (Exception e) {
                releaseDecoder();
            }
        }
    }

    private void releaseDecoder() {
        synchronized (codecLock) {
            if (decoder != null) {
                try { decoder.stop(); } catch (Exception ignored) {}
                try { decoder.release(); } catch (Exception ignored) {}
                decoder = null;
            }
        }
    }

    private static String localIpAddress() {
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface nif = ifaces.nextElement();
                if (!nif.isUp() || nif.isLoopback()) continue;
                Enumeration<InetAddress> addrs = nif.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        return addr.getHostAddress();
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return "0.0.0.0";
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
