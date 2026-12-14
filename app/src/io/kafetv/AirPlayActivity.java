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
import android.os.Looper;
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

/**
 * Full-screen hardware-accelerated AirPlay Mirroring display (`SurfaceView` + `MediaCodec`).
 * Opens automatically when an iPhone or iPad starts screen mirroring and closes when mirroring ends.
 */
public final class AirPlayActivity extends Activity implements SurfaceHolder.Callback {
    private static volatile AirPlayActivity current;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private FrameLayout root;
    private SurfaceView surfaceView;
    private Surface surface;
    private MediaCodec decoder;
    private final Object codecLock = new Object();
    private final MediaCodec.BufferInfo bufferInfo = new MediaCodec.BufferInfo();
    private int videoW = 1920;
    private int videoH = 1080;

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
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        disconnectAndFinish();
    }

    @Override
    protected void onStop() {
        disconnectAndFinish();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        if (current == this) current = null;
        AirPlayServer.disconnectActiveSession();
        releaseCodec();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        disconnectAndFinish();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_ESCAPE) {
            disconnectAndFinish();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    private void disconnectAndFinish() {
        AirPlayServer.disconnectActiveSession();
        if (!isFinishing()) {
            finish();
        }
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        synchronized (codecLock) {
            surface = holder.getSurface();
        }
        AirPlayServer.onSurfaceReady(this);
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        synchronized (codecLock) {
            surface = holder.getSurface();
        }
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        synchronized (codecLock) {
            surface = null;
        }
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

    void configureDecoder(byte[] spsPps, int width, int height) {
        onVideoSizeChanged(width, height);
        synchronized (codecLock) {
            Surface s = surface;
            if (s == null || !s.isValid()) return;
            if (decoder == null) {
                try {
                    decoder = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
                    MediaFormat fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC,
                            width > 0 ? width : 1920, height > 0 ? height : 1080);
                    if (spsPps != null && spsPps.length > 0) {
                        fmt.setByteBuffer("csd-0", ByteBuffer.wrap(spsPps));
                    }
                    if (Build.VERSION.SDK_INT >= 30) {
                        fmt.setInteger(MediaFormat.KEY_LOW_LATENCY, 1);
                    }
                    fmt.setInteger(MediaFormat.KEY_PRIORITY, 0);
                    decoder.configure(fmt, s, null, 0);
                    decoder.start();
                } catch (Exception e) {
                    AppLog.w("airplay: decoder init error: " + e.getMessage());
                    releaseCodec();
                    return;
                }
            }
            if (spsPps != null && spsPps.length > 0) {
                queueSampleLocked(spsPps, 0, MediaCodec.BUFFER_FLAG_CODEC_CONFIG);
            }
        }
    }

    void decodeFrame(byte[] annexBData, long ptsUs) {
        synchronized (codecLock) {
            if (decoder == null) {
                configureDecoder(null, videoW, videoH);
                if (decoder == null) return;
            }
            if (!queueSampleLocked(annexBData, ptsUs, 0)) {
                // Reset decoder if it entered an invalid state (e.g. resolution change on older codecs)
                releaseCodec();
                byte[] cfg = AirPlayServer.lastCodecConfig();
                configureDecoder(cfg, videoW, videoH);
                if (decoder != null) {
                    queueSampleLocked(annexBData, ptsUs, 0);
                }
            }
        }
    }

    private boolean queueSampleLocked(byte[] data, long ptsUs, int flags) {
        try {
            int inIdx = decoder.dequeueInputBuffer(15_000);
            if (inIdx >= 0) {
                ByteBuffer buf = decoder.getInputBuffer(inIdx);
                if (buf != null) {
                    buf.clear();
                    int len = Math.min(data.length, buf.remaining());
                    buf.put(data, 0, len);
                    decoder.queueInputBuffer(inIdx, 0, len, ptsUs, flags);
                }
            }
            int outIdx;
            while ((outIdx = decoder.dequeueOutputBuffer(bufferInfo, 0)) >= 0) {
                decoder.releaseOutputBuffer(outIdx, true);
            }
            return true;
        } catch (Exception e) {
            AppLog.w("airplay: decode step: " + e.getMessage());
            return false;
        }
    }

    private void releaseCodec() {
        synchronized (codecLock) {
            if (decoder != null) {
                try {
                    decoder.stop();
                } catch (Exception ignored) {
                }
                try {
                    decoder.release();
                } catch (Exception ignored) {
                }
                decoder = null;
            }
        }
    }
}
