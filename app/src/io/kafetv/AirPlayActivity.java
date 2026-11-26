package io.kafetv;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.Process;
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

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Full-screen hardware-accelerated AirPlay Mirroring display (`SurfaceView` + `MediaCodec`).
 * Opens automatically when an iPhone or iPad starts screen mirroring and closes when mirroring ends.
 */
public final class AirPlayActivity extends Activity implements SurfaceHolder.Callback {
    private static volatile AirPlayActivity current;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static final long JITTER_BUFFER_NS = 40_000_000L;

    private FrameLayout root;
    private SurfaceView surfaceView;
    private Surface surface;
    private volatile MediaCodec decoder;
    private volatile boolean codecFailed;
    private final Object codecLock = new Object();
    private final ArrayBlockingQueue<Integer> availableInputs = new ArrayBlockingQueue<>(32);
    private HandlerThread codecThread;
    private Handler codecHandler;
    private byte[] lastConfig;
    private int videoW = 1920;
    private int videoH = 1080;

    private long basePtsUs = -1L;
    private long baseRenderNs;
    private final long[] queueTimeNs = new long[64];
    private long diagWindowStartNs;
    private int diagQueued;
    private int diagRendered;
    private int diagDropped;
    private long diagLatencySumUs;

    static void open(Context context) {
        MAIN.post(() -> {
            try {
                Intent i = new Intent(context, AirPlayActivity.class);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                context.startActivity(i);
            } catch (Exception e) {
                AppLog.w("airplay: could not open AirPlayActivity: " + e.getMessage());
            }
        });
    }

    static void closeActive() {
        MAIN.post(() -> {
            AirPlayActivity a = current;
            if (a != null && !a.isFinishing()) {
                a.finish();
            }
        });
    }

    static AirPlayActivity active() {
        return current;
    }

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

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        surfaceView = new SurfaceView(this);
        surfaceView.getHolder().addCallback(this);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER);
        root.addView(surfaceView, lp);
        setContentView(root);
        current = this;

        root.post(this::updateSurfaceLayout);
    }

    @Override
    protected void onResume() {
        super.onResume();
        current = this;
    }

    @Override
    protected void onDestroy() {
        if (current == this) current = null;
        releaseCodec();
        super.onDestroy();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_ESCAPE) {
            AirPlayServer.disconnectActiveSession();
            finish();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        surface = holder.getSurface();
        AirPlayServer.onSurfaceReady(this);
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        surface = holder.getSurface();
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        surface = null;
        releaseCodec();
    }

    void onVideoSizeChanged(int width, int height) {
        if (width <= 0 || height <= 0) return;
        MAIN.post(() -> {
            if (videoW == width && videoH == height) return;
            videoW = width;
            videoH = height;
            updateSurfaceLayout();
        });
    }

    private void updateSurfaceLayout() {
        if (root == null || surfaceView == null) return;
        int rw = root.getWidth();
        int rh = root.getHeight();
        if (rw <= 0 || rh <= 0) {
            rw = getResources().getDisplayMetrics().widthPixels;
            rh = getResources().getDisplayMetrics().heightPixels;
        }
        if (rw <= 0 || rh <= 0 || videoW <= 0 || videoH <= 0) return;

        float targetAspect = (float) videoW / (float) videoH;
        float screenAspect = (float) rw / (float) rh;
        int w, h;
        if (targetAspect > screenAspect) {
            w = rw;
            h = Math.round(rw / targetAspect);
        } else {
            h = rh;
            w = Math.round(rh * targetAspect);
        }
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) surfaceView.getLayoutParams();
        if (lp.width != w || lp.height != h) {
            lp.width = w;
            lp.height = h;
            lp.gravity = Gravity.CENTER;
            surfaceView.setLayoutParams(lp);
        }
    }

    boolean hasSurface() {
        Surface s = surface;
        return s != null && s.isValid();
    }

    void configureDecoder(byte[] spsPps, int width, int height) {
        onVideoSizeChanged(width, height);
        synchronized (codecLock) {
            Surface s = surface;
            if (s == null || !s.isValid()) return;
            if (codecFailed) {
                releaseCodecLocked();
            }
            if (decoder == null) {
                if (!initCodecLocked(s, spsPps, width, height)) return;
                lastConfig = (spsPps != null && spsPps.length > 0) ? spsPps.clone() : null;
                return;
            }
            if (spsPps != null && spsPps.length > 0 && !Arrays.equals(spsPps, lastConfig)) {
                lastConfig = spsPps.clone();
                queueSample(spsPps, 0, spsPps.length, 0, MediaCodec.BUFFER_FLAG_CODEC_CONFIG);
            }
        }
    }

    private boolean initCodecLocked(Surface s, byte[] spsPps, int width, int height) {
        MediaCodec mc = null;
        try {
            availableInputs.clear();
            basePtsUs = -1L;
            diagWindowStartNs = System.nanoTime();
            diagQueued = 0;
            diagRendered = 0;
            diagDropped = 0;
            diagLatencySumUs = 0;

            if (codecThread == null) {
                codecThread = new HandlerThread("airplay-decoder", Process.THREAD_PRIORITY_DISPLAY);
                codecThread.start();
                codecHandler = new Handler(codecThread.getLooper());
            }

            mc = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
            final MediaCodec created = mc;
            created.setCallback(new MediaCodec.Callback() {
                @Override
                public void onInputBufferAvailable(MediaCodec codec, int index) {
                    if (codec != decoder) return;
                    availableInputs.offer(index);
                }

                @Override
                public void onOutputBufferAvailable(MediaCodec codec, int index, MediaCodec.BufferInfo info) {
                    if (codec != decoder) return;
                    try {
                        if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0 || info.size <= 0) {
                            codec.releaseOutputBuffer(index, false);
                            return;
                        }
                        long nowNs = System.nanoTime();
                        if (index >= 0 && index < queueTimeNs.length && queueTimeNs[index] > 0) {
                            diagLatencySumUs += (nowNs - queueTimeNs[index]) / 1000L;
                            queueTimeNs[index] = 0;
                        }
                        codec.releaseOutputBuffer(index, true);
                        diagRendered++;
                        maybeLogDiag(nowNs);
                    } catch (Exception e) {
                        if (codec == decoder) {
                            AppLog.w("airplay: output step: " + e.getMessage());
                            codecFailed = true;
                        }
                    }
                }

                @Override
                public void onError(MediaCodec codec, MediaCodec.CodecException e) {
                    if (codec != decoder) return;
                    AppLog.w("airplay: decoder error: " + e.getMessage());
                    codecFailed = true;
                }

                @Override
                public void onOutputFormatChanged(MediaCodec codec, MediaFormat format) {
                    if (codec != decoder) return;
                    int w = format.containsKey("crop-right") && format.containsKey("crop-left")
                            ? format.getInteger("crop-right") - format.getInteger("crop-left") + 1
                            : (format.containsKey(MediaFormat.KEY_WIDTH) ? format.getInteger(MediaFormat.KEY_WIDTH) : 0);
                    int h = format.containsKey("crop-bottom") && format.containsKey("crop-top")
                            ? format.getInteger("crop-bottom") - format.getInteger("crop-top") + 1
                            : (format.containsKey(MediaFormat.KEY_HEIGHT) ? format.getInteger(MediaFormat.KEY_HEIGHT) : 0);
                    if (w > 0 && h > 0) {
                        onVideoSizeChanged(w, h);
                    }
                }
            }, codecHandler);

            MediaFormat fmt = buildVideoFormat(spsPps, width, height, true);
            try {
                mc.configure(fmt, s, null, 0);
            } catch (Exception withOpRate) {
                fmt = buildVideoFormat(spsPps, width, height, false);
                mc.configure(fmt, s, null, 0);
            }
            decoder = mc;
            codecFailed = false;
            mc.start();
            return true;
        } catch (Exception e) {
            AppLog.w("airplay: decoder init error: " + e.getMessage());
            decoder = null;
            if (mc != null) {
                try { mc.release(); } catch (Exception ignored) {}
            }
            releaseCodecLocked();
            return false;
        }
    }

    private static MediaFormat buildVideoFormat(byte[] spsPps, int width, int height, boolean includeOperatingRate) {
        MediaFormat fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC,
                width > 0 ? width : 1920, height > 0 ? height : 1080);
        fmt.setInteger(MediaFormat.KEY_MAX_WIDTH, 1920);
        fmt.setInteger(MediaFormat.KEY_MAX_HEIGHT, 1080);
        fmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 1920 * 1080);
        fmt.setInteger(MediaFormat.KEY_FRAME_RATE, 60);
        if (includeOperatingRate) {
            fmt.setInteger(MediaFormat.KEY_OPERATING_RATE, 60);
        }
        if (spsPps != null && spsPps.length > 0) {
            fmt.setByteBuffer("csd-0", ByteBuffer.wrap(spsPps));
        }
        if (Build.VERSION.SDK_INT >= 30) {
            fmt.setInteger(MediaFormat.KEY_LOW_LATENCY, 1);
        }
        fmt.setInteger(MediaFormat.KEY_PRIORITY, 0);
        return fmt;
    }

    private void maybeLogDiag(long nowNs) {
        long elapsedNs = nowNs - diagWindowStartNs;
        if (elapsedNs < 5_000_000_000L) return;
        double secs = elapsedNs / 1_000_000_000.0;
        int rendered = diagRendered;
        int queued = diagQueued;
        int dropped = diagDropped;
        long avgUs = rendered > 0 ? (diagLatencySumUs / rendered) : 0;
        diagWindowStartNs = nowNs;
        diagRendered = 0;
        diagQueued = 0;
        diagDropped = 0;
        diagLatencySumUs = 0;
        if (rendered > 0 || dropped > 0) {
            AppLog.w(String.format(java.util.Locale.US,
                    "airplay: video fps=%.1f queued=%d rendered=%d dropped=%d decAvgMs=%.1f",
                    rendered / secs, queued, rendered, dropped, avgUs / 1000.0));
        }
    }

    void decodeFrame(byte[] annexBData, long ptsUs) {
        if (annexBData == null) return;
        decodeFrame(annexBData, 0, annexBData.length, ptsUs);
    }

    void decodeFrame(byte[] data, int offset, int len, long ptsUs) {
        if (data == null || len <= 0) return;
        synchronized (codecLock) {
            if (decoder == null || codecFailed) {
                if (codecFailed) releaseCodecLocked();
                configureDecoder(AirPlayServer.lastCodecConfig(), videoW, videoH);
                if (decoder == null) return;
            }
        }
        if (!queueSample(data, offset, len, ptsUs, 0)) {
            synchronized (codecLock) {
                releaseCodecLocked();
                configureDecoder(AirPlayServer.lastCodecConfig(), videoW, videoH);
                if (decoder == null) return;
            }
            queueSample(data, offset, len, ptsUs, 0);
        }
    }

    private boolean queueSample(byte[] data, int offset, int len, long ptsUs, int flags) {
        try {
            Integer inIdx = availableInputs.poll(200, TimeUnit.MILLISECONDS);
            if (inIdx == null) {
                diagDropped++;
                return !codecFailed;
            }
            synchronized (codecLock) {
                MediaCodec mc = decoder;
                if (mc == null || codecFailed) return false;
                ByteBuffer buf = mc.getInputBuffer(inIdx);
                if (buf != null) {
                    buf.clear();
                    int n = Math.min(len, buf.remaining());
                    buf.put(data, offset, n);
                    if (inIdx >= 0 && inIdx < queueTimeNs.length) {
                        queueTimeNs[inIdx] = System.nanoTime();
                    }
                    mc.queueInputBuffer(inIdx, 0, n, ptsUs, flags);
                    if ((flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                        diagQueued++;
                    }
                }
            }
            return true;
        } catch (Exception e) {
            AppLog.w("airplay: decode step: " + e.getMessage());
            return false;
        }
    }

    private void releaseCodec() {
        synchronized (codecLock) {
            releaseCodecLocked();
        }
    }

    private void releaseCodecLocked() {
        MediaCodec mc = decoder;
        decoder = null;
        codecFailed = false;
        lastConfig = null;
        basePtsUs = -1L;
        availableInputs.clear();
        if (mc != null) {
            try { mc.stop(); } catch (Exception ignored) {}
            try { mc.release(); } catch (Exception ignored) {}
        }
        if (codecThread != null) {
            codecThread.quitSafely();
            codecThread = null;
            codecHandler = null;
        }
    }
}
