package io.kafetv;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Live Bluetooth & Audio Output controller for QuickSettingsPanel.
 * Works on Android 8+ (API 26+) and uses Android 13/14+ audio routing and LE Audio APIs where available.
 */
final class BluetoothAudio {
    static final String PERMISSION_CONNECT = "android.permission.BLUETOOTH_CONNECT";
    static final int REQ_PERMISSION = 4102;

    // Android 13+ BluetoothProfile.LE_AUDIO constant (avoids compile-time dependency on older stubs)
    private static final int PROFILE_LE_AUDIO = 22;
    // Android 12+ AudioDeviceInfo BLE constants
    private static final int TYPE_BLE_HEADSET = 26;
    private static final int TYPE_BLE_SPEAKER = 27;
    private static final int TYPE_BLE_BROADCAST = 30;
    private static final int TYPE_HDMI_EARC = 29;

    private static final String ACTION_BATTERY_LEVEL_CHANGED = "android.bluetooth.device.action.BATTERY_LEVEL_CHANGED";
    private static final String ACTION_A2DP_ACTIVE_DEVICE_CHANGED = "android.bluetooth.a2dp.profile.action.ACTIVE_DEVICE_CHANGED";
    private static final String ACTION_LE_AUDIO_CONNECTION_STATE_CHANGED = "android.bluetooth.action.LE_AUDIO_CONNECTION_STATE_CHANGED";
    private static final String ACTION_LE_AUDIO_ACTIVE_DEVICE_CHANGED = "android.bluetooth.action.LE_AUDIO_ACTIVE_DEVICE_CHANGED";
    private static final String ACTION_VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION";
    private static final String ACTION_MUTE_CHANGED = "android.media.STREAM_MUTE_CHANGED_ACTION";

    static final class State {
        boolean supported;
        boolean enabled;
        boolean permissionMissing;
        int volume;
        int maxVolume = 1;
        boolean muted;
        String tvOutputLabel = "";
        boolean tvOutputActive = true;
        String activeAudioName = "";
        List<BluetoothAudioRules.Device> devices = new ArrayList<>();
    }

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "kafe-bt-audio");
        t.setDaemon(true);
        return t;
    });

    private volatile BluetoothProfile a2dpProxy;
    private volatile BluetoothProfile leAudioProxy;
    private boolean listening;
    private Runnable onChange;

    private final BluetoothProfile.ServiceListener profileListener = new BluetoothProfile.ServiceListener() {
        @Override public void onServiceConnected(int profile, BluetoothProfile proxy) {
            if (profile == BluetoothProfile.A2DP) a2dpProxy = proxy;
            else if (profile == PROFILE_LE_AUDIO) leAudioProxy = proxy;
            notifyChanged();
        }

        @Override public void onServiceDisconnected(int profile) {
            if (profile == BluetoothProfile.A2DP) a2dpProxy = null;
            else if (profile == PROFILE_LE_AUDIO) leAudioProxy = null;
            notifyChanged();
        }
    };

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            notifyChanged();
        }
    };

    BluetoothAudio(Context c) {
        this.app = c.getApplicationContext();
    }

    private void notifyChanged() {
        Runnable r = onChange;
        if (r != null) main.post(r);
    }

    static boolean hasConnectPermission(Context c) {
        if (Build.VERSION.SDK_INT < 31) return true;
        return c.checkSelfPermission(PERMISSION_CONNECT) == PackageManager.PERMISSION_GRANTED;
    }

    /**
     * Ensures BLUETOOTH_CONNECT is granted on Android 12+. Uses local ADB pm grant when in Kafe TV mode
     * so there is no modal prompt on the TV; falls back to standard runtime permission request otherwise.
     */
    void ensurePermission(Activity hostActivity, Runnable onReady) {
        if (hasConnectPermission(app)) {
            if (onReady != null) onReady.run();
            return;
        }
        if (Capabilities.adb(app)) {
            io.execute(() -> {
                try (Adb adb = Adb.connect(app, 3_000, null)) {
                    adb.shell("pm grant " + HomeModeRules.PKG + " " + PERMISSION_CONNECT);
                } catch (Throwable e) {
                    AppLog.w("BluetoothAudio pm grant failed: " + e.getMessage());
                }
                main.post(() -> {
                    if (hasConnectPermission(app)) {
                        bindProfiles();
                        if (onReady != null) onReady.run();
                    } else if (listening && hostActivity != null && Build.VERSION.SDK_INT >= 31
                            && !hostActivity.isFinishing() && !hostActivity.isDestroyed()) {
                        requestRuntimePermission(hostActivity);
                    }
                });
            });
            return;
        }
        if (hostActivity != null && Build.VERSION.SDK_INT >= 31
                && !hostActivity.isFinishing() && !hostActivity.isDestroyed()) {
            requestRuntimePermission(hostActivity);
        }
    }

    private static void requestRuntimePermission(Activity activity) {
        try {
            activity.requestPermissions(new String[] {PERMISSION_CONNECT}, REQ_PERMISSION);
        } catch (RuntimeException e) {
            AppLog.w("BluetoothAudio requestPermissions failed: " + e.getMessage());
        }
    }

    void start(Runnable onChangeListener) {
        this.onChange = onChangeListener;
        if (!listening) {
            listening = true;
            IntentFilter f = new IntentFilter();
            f.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
            f.addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED);
            f.addAction(ACTION_A2DP_ACTIVE_DEVICE_CHANGED);
            f.addAction(ACTION_LE_AUDIO_CONNECTION_STATE_CHANGED);
            f.addAction(ACTION_LE_AUDIO_ACTIVE_DEVICE_CHANGED);
            f.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
            f.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
            f.addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
            f.addAction(ACTION_BATTERY_LEVEL_CHANGED);
            f.addAction(ACTION_VOLUME_CHANGED);
            f.addAction(ACTION_MUTE_CHANGED);
            try {
                if (Build.VERSION.SDK_INT >= 33) {
                    app.registerReceiver(receiver, f, Context.RECEIVER_EXPORTED);
                } else {
                    app.registerReceiver(receiver, f);
                }
            } catch (RuntimeException e) {
                AppLog.w("BluetoothAudio registerReceiver failed: " + e.getMessage());
            }
            bindProfiles();
        }
    }

    void stop() {
        this.onChange = null;
        if (listening) {
            listening = false;
            try {
                app.unregisterReceiver(receiver);
            } catch (RuntimeException ignored) {
            }
            unbindProfiles();
        }
    }

    @SuppressLint("MissingPermission")
    void bindProfiles() {
        BluetoothAdapter adapter = adapter();
        if (adapter == null || !hasConnectPermission(app)) return;
        try {
            if (a2dpProxy == null) adapter.getProfileProxy(app, profileListener, BluetoothProfile.A2DP);
            if (Build.VERSION.SDK_INT >= 33 && leAudioProxy == null) {
                adapter.getProfileProxy(app, profileListener, PROFILE_LE_AUDIO);
            }
        } catch (RuntimeException e) {
            AppLog.w("BluetoothAudio bindProfiles failed: " + e.getMessage());
        }
    }

    private void unbindProfiles() {
        BluetoothAdapter adapter = adapter();
        if (adapter == null) {
            a2dpProxy = null;
            leAudioProxy = null;
            return;
        }
        try {
            if (a2dpProxy != null) adapter.closeProfileProxy(BluetoothProfile.A2DP, a2dpProxy);
        } catch (RuntimeException ignored) {
        }
        try {
            if (leAudioProxy != null) adapter.closeProfileProxy(PROFILE_LE_AUDIO, leAudioProxy);
        } catch (RuntimeException ignored) {
        }
        a2dpProxy = null;
        leAudioProxy = null;
    }

    private BluetoothAdapter adapter() {
        try {
            BluetoothManager bm = (BluetoothManager) app.getSystemService(Context.BLUETOOTH_SERVICE);
            if (bm != null && bm.getAdapter() != null) return bm.getAdapter();
            return BluetoothAdapter.getDefaultAdapter();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private AudioManager audioManager() {
        try {
            return (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
        } catch (RuntimeException e) {
            return null;
        }
    }

    @SuppressLint("MissingPermission")
    State readState() {
        State st = new State();
        AudioManager am = audioManager();
        if (am != null) {
            try {
                st.maxVolume = Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
                st.volume = Math.max(0, Math.min(st.maxVolume, am.getStreamVolume(AudioManager.STREAM_MUSIC)));
                st.muted = am.isStreamMute(AudioManager.STREAM_MUSIC) || st.volume == 0;
            } catch (RuntimeException ignored) {
            }
        }

        // Read active audio outputs (works even without BLUETOOTH_CONNECT)
        Map<String, AudioDeviceInfo> activeBtByAddr = new HashMap<>();
        Set<String> routedBtAddrs = new HashSet<>();
        boolean hasExactRouting = false;
        boolean routedToBtUnnamed = false;
        List<AudioDeviceInfo> activeBtUnnamed = new ArrayList<>();
        boolean hasHdmiOut = false, hasOpticalOut = false;

        if (am != null) {
            AudioDeviceInfo[] outputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS);
            for (AudioDeviceInfo info : outputs) {
                int type = info.getType();
                if (type == AudioDeviceInfo.TYPE_HDMI || type == AudioDeviceInfo.TYPE_HDMI_ARC || type == TYPE_HDMI_EARC) {
                    hasHdmiOut = true;
                } else if (type == AudioDeviceInfo.TYPE_LINE_DIGITAL) {
                    hasOpticalOut = true;
                } else if (isBluetoothAudioType(type)) {
                    String addr = deviceAddress(info);
                    if (!addr.isEmpty()) activeBtByAddr.put(addr.toUpperCase(), info);
                    else activeBtUnnamed.add(info);
                }
            }
            // Android 13/14+: check exact media routing devices via getAudioDevicesForAttributes
            if (Build.VERSION.SDK_INT >= 33) {
                try {
                    AudioAttributes media = new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                            .build();
                    List<AudioDeviceInfo> routed = am.getAudioDevicesForAttributes(media);
                    if (routed != null && !routed.isEmpty()) {
                        hasExactRouting = true;
                        boolean routedToBt = false;
                        for (AudioDeviceInfo info : routed) {
                            if (isBluetoothAudioType(info.getType())) {
                                routedToBt = true;
                                String addr = deviceAddress(info);
                                if (!addr.isEmpty()) {
                                    String upper = addr.toUpperCase();
                                    routedBtAddrs.add(upper);
                                    activeBtByAddr.put(upper, info);
                                } else {
                                    routedToBtUnnamed = true;
                                }
                            }
                        }
                        st.tvOutputActive = !routedToBt;
                    }
                } catch (Throwable ignored) {
                }
            }
        }

        st.tvOutputLabel = hasHdmiOut ? Ui.tr("TV Speakers / HDMI")
                : hasOpticalOut ? Ui.tr("TV Speakers / Optical")
                : Ui.tr("TV Speakers");

        BluetoothAdapter adapter = adapter();
        st.supported = adapter != null;
        if (adapter == null) {
            st.tvOutputActive = true;
            return st;
        }
        try {
            st.enabled = adapter.isEnabled();
        } catch (SecurityException ignored) {
            st.enabled = !activeBtByAddr.isEmpty() || !activeBtUnnamed.isEmpty();
        }

        boolean perm = hasConnectPermission(app);
        st.permissionMissing = !perm;

        Set<String> connectedA2dp = new HashSet<>();
        Set<String> connectedLeAudio = new HashSet<>();
        if (perm) {
            collectConnected(a2dpProxy, connectedA2dp);
            collectConnected(leAudioProxy, connectedLeAudio);
        }

        Set<String> seenAddresses = new HashSet<>();
        if (perm && st.enabled) {
            try {
                Set<BluetoothDevice> bonded = adapter.getBondedDevices();
                if (bonded != null) {
                    for (BluetoothDevice bd : bonded) {
                        String addr = bd.getAddress();
                        String upper = addr == null ? "" : addr.toUpperCase();
                        seenAddresses.add(upper);

                        String name = readDeviceName(bd);
                        BluetoothClass bc = bd.getBluetoothClass();
                        int major = bc != null ? bc.getMajorDeviceClass() : 0;
                        int cls = bc != null ? bc.getDeviceClass() : 0;

                        boolean hasAudioUuid = false;
                        boolean isLe = connectedLeAudio.contains(upper);
                        ParcelUuid[] uuids = bd.getUuids();
                        if (uuids != null) {
                            for (ParcelUuid pu : uuids) {
                                String u = pu.toString();
                                if (BluetoothAudioRules.isAudioUuid(u)) hasAudioUuid = true;
                                if (BluetoothAudioRules.isLeAudioUuid(u)) isLe = true;
                            }
                        }

                        AudioDeviceInfo activeInfo = activeBtByAddr.get(upper);
                        if (activeInfo != null && isLeAudioType(activeInfo.getType())) isLe = true;

                        boolean inA2dp = connectedA2dp.contains(upper);
                        boolean inLe = connectedLeAudio.contains(upper);
                        boolean activeAudio = hasExactRouting
                                ? routedBtAddrs.contains(upper)
                                : (activeInfo != null || inA2dp || inLe);
                        boolean connected = activeAudio || activeInfo != null || inA2dp || inLe || isDeviceConnected(bd);
                        int kind = BluetoothAudioRules.classify(major, cls, hasAudioUuid,
                                activeAudio || activeInfo != null || inA2dp || inLe, name);
                        int battery = readBatteryLevel(bd);

                        st.devices.add(new BluetoothAudioRules.Device(
                                name, addr, kind, battery, connected, activeAudio, isLe));
                    }
                }
            } catch (SecurityException e) {
                st.permissionMissing = true;
            } catch (RuntimeException e) {
                AppLog.w("BluetoothAudio readBonded failed: " + e.getMessage());
            }
        }

        // Include any active BT audio output reported by AudioManager that wasn't in bonded list
        for (Map.Entry<String, AudioDeviceInfo> entry : activeBtByAddr.entrySet()) {
            if (seenAddresses.contains(entry.getKey())) continue;
            AudioDeviceInfo info = entry.getValue();
            CharSequence pn = info.getProductName();
            String label = pn != null ? pn.toString() : "";
            boolean isActive = !hasExactRouting || routedBtAddrs.contains(entry.getKey());
            st.devices.add(new BluetoothAudioRules.Device(
                    label, entry.getKey(), BluetoothAudioRules.KIND_AUDIO, -1,
                    true, isActive, isLeAudioType(info.getType())));
        }
        for (AudioDeviceInfo info : activeBtUnnamed) {
            CharSequence pn = info.getProductName();
            String label = pn != null ? pn.toString() : "";
            boolean isActive = !hasExactRouting || routedToBtUnnamed;
            st.devices.add(new BluetoothAudioRules.Device(
                    label, "", BluetoothAudioRules.KIND_AUDIO, -1,
                    true, isActive, isLeAudioType(info.getType())));
        }

        BluetoothAudioRules.sortDevices(st.devices);
        st.activeAudioName = BluetoothAudioRules.activeAudioName(st.devices);
        if (!hasExactRouting) {
            st.tvOutputActive = st.activeAudioName.isEmpty();
        }
        return st;
    }

    void adjustVolume(int direction) {
        AudioManager am = audioManager();
        if (am == null) return;
        try {
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, 0);
        } catch (RuntimeException e) {
            AppLog.w("BluetoothAudio adjustVolume failed: " + e.getMessage());
        }
    }

    void toggleMute() {
        AudioManager am = audioManager();
        if (am == null) return;
        try {
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, 0);
        } catch (RuntimeException e) {
            AppLog.w("BluetoothAudio toggleMute failed: " + e.getMessage());
        }
    }

    /**
     * Attempts to connect or disconnect a paired Bluetooth audio device.
     * Calls `done.accept(true)` if the request was accepted by the system, or `false` if blocked by firmware.
     */
    @SuppressLint("MissingPermission")
    void setAudioDeviceConnected(BluetoothAudioRules.Device target, boolean connect, Consumer<Boolean> done) {
        io.execute(() -> {
            boolean ok = false;
            BluetoothAdapter adapter = adapter();
            BluetoothProfile le = leAudioProxy;
            BluetoothProfile a2dp = a2dpProxy;
            if (adapter != null && hasConnectPermission(app) && target != null && !target.address.isEmpty()) {
                try {
                    BluetoothDevice bd = adapter.getRemoteDevice(target.address);
                    if (bd != null) {
                        if (target.leAudio && le != null) {
                            ok = invokeProfileAction(le, connect ? "connect" : "disconnect", bd);
                        }
                        if (!ok && a2dp != null) {
                            ok = invokeProfileAction(a2dp, connect ? "connect" : "disconnect", bd);
                        }
                    }
                } catch (Throwable e) {
                    AppLog.w("BluetoothAudio " + (connect ? "connect" : "disconnect") + " failed: " + e.getMessage());
                }
            }
            final boolean result = ok;
            main.post(() -> {
                if (done != null) done.accept(result);
            });
        });
    }

    /** Disconnects any active Bluetooth audio devices to route sound back to TV Speakers / HDMI. */
    void switchToTvSpeakers(List<BluetoothAudioRules.Device> devices, Consumer<Boolean> done) {
        io.execute(() -> {
            boolean anyAttempted = false;
            boolean anySucceeded = false;
            BluetoothAdapter adapter = adapter();
            BluetoothProfile le = leAudioProxy;
            BluetoothProfile a2dp = a2dpProxy;
            if (adapter != null && hasConnectPermission(app)) {
                for (BluetoothAudioRules.Device d : devices) {
                    if (!d.activeAudio || d.address.isEmpty()) continue;
                    anyAttempted = true;
                    try {
                        BluetoothDevice bd = adapter.getRemoteDevice(d.address);
                        if (bd != null) {
                            boolean ok = false;
                            if (d.leAudio && le != null) {
                                ok = invokeProfileAction(le, "disconnect", bd);
                            }
                            if (!ok && a2dp != null) {
                                ok = invokeProfileAction(a2dp, "disconnect", bd);
                            }
                            if (ok) anySucceeded = true;
                        }
                    } catch (Throwable e) {
                        AppLog.w("BluetoothAudio switchToTv failed: " + e.getMessage());
                    }
                }
            }
            final boolean result = !anyAttempted || anySucceeded;
            main.post(() -> {
                if (done != null) done.accept(result);
            });
        });
    }

    private static boolean invokeProfileAction(BluetoothProfile proxy, String methodName, BluetoothDevice device) {
        try {
            Method m = proxy.getClass().getMethod(methodName, BluetoothDevice.class);
            Object res = m.invoke(proxy, device);
            return res instanceof Boolean && (Boolean) res;
        } catch (Throwable e) {
            AppLog.w("BluetoothAudio." + methodName + " reflection failed: " + e.getMessage());
            return false;
        }
    }

    @SuppressLint("MissingPermission")
    private static void collectConnected(BluetoothProfile proxy, Set<String> out) {
        if (proxy == null) return;
        try {
            List<BluetoothDevice> list = proxy.getConnectedDevices();
            if (list != null) {
                for (BluetoothDevice bd : list) {
                    if (bd != null && bd.getAddress() != null) out.add(bd.getAddress().toUpperCase());
                }
            }
        } catch (RuntimeException ignored) {
        }
    }

    @SuppressLint("MissingPermission")
    private static String readDeviceName(BluetoothDevice bd) {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                String alias = bd.getAlias();
                if (alias != null && !alias.trim().isEmpty()) return alias;
            } catch (RuntimeException ignored) {
            }
        }
        try {
            return bd.getName();
        } catch (RuntimeException ignored) {
            return "";
        }
    }

    private static boolean isDeviceConnected(BluetoothDevice bd) {
        try {
            Method m = bd.getClass().getMethod("isConnected");
            Object res = m.invoke(bd);
            return res instanceof Boolean && (Boolean) res;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static int readBatteryLevel(BluetoothDevice bd) {
        try {
            Method m = bd.getClass().getMethod("getBatteryLevel");
            Object res = m.invoke(bd);
            if (res instanceof Integer) return BluetoothAudioRules.validBattery((Integer) res);
        } catch (Throwable ignored) {
        }
        return -1;
    }

    private static boolean isBluetoothAudioType(int type) {
        return type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                || type == AudioDeviceInfo.TYPE_HEARING_AID
                || type == TYPE_BLE_HEADSET
                || type == TYPE_BLE_SPEAKER
                || type == TYPE_BLE_BROADCAST;
    }

    private static boolean isLeAudioType(int type) {
        return type == TYPE_BLE_HEADSET
                || type == TYPE_BLE_SPEAKER
                || type == TYPE_BLE_BROADCAST;
    }

    private static String deviceAddress(AudioDeviceInfo info) {
        if (Build.VERSION.SDK_INT < 28) return "";
        try {
            String addr = info.getAddress();
            return addr == null ? "" : addr.trim();
        } catch (RuntimeException ignored) {
            return "";
        }
    }
}
