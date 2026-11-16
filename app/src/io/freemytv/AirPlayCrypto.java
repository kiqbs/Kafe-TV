package io.freemytv;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Native FairPlay SAP v2.5 + Ed25519 + X25519 cryptography, AES-CTR/CBC stream decryption, and Apple Binary Plist
 * (`bplist00`) reader/writer for the AirPlay receiver.
 */
final class AirPlayCrypto {
    private static boolean loaded;

    static synchronized boolean ensureLoaded() {
        if (loaded) return true;
        try {
            System.loadLibrary("airplay");
            loaded = true;
            return true;
        } catch (Throwable t) {
            AppLog.w("airplay: native library unavailable: " + t.getMessage());
            return false;
        }
    }

    static native int mdnsStart(String name, String hwHex, String deviceIdColon, String pkHex, int raopPort, int airplayPort);
    static native void mdnsAnnounce();
    static native void mdnsStop();
    static native byte[] fpSetup(byte[] req);
    static native byte[] fpDecrypt(byte[] msg3, byte[] ekey);
    static native void ed25519Keypair(byte[] seed32, byte[] pub32, byte[] priv64);
    static native byte[] ed25519Sign(byte[] msg, byte[] pub32, byte[] priv64);
    static native boolean ed25519Verify(byte[] sig64, byte[] msg, byte[] pub32);
    static native byte[] x25519(byte[] secret32, byte[] base32);

    private static final SecureRandom RNG = new SecureRandom();
    private static byte[] serverEdPub;
    private static byte[] serverEdPriv;
    private static String serverPkHex;

    static synchronized void initIdentity(byte[] seed32) {
        if (serverEdPub != null) return;
        serverEdPub = new byte[32];
        serverEdPriv = new byte[64];
        ed25519Keypair(seed32, serverEdPub, serverEdPriv);
        StringBuilder sb = new StringBuilder(64);
        for (byte b : serverEdPub) sb.append(String.format("%02x", b & 0xff));
        serverPkHex = sb.toString();
    }

    static byte[] serverPublicKey() {
        return serverEdPub.clone();
    }

    static String serverPublicKeyHex() {
        return serverPkHex;
    }

    static byte[] sha512(byte[]... parts) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-512");
            for (byte[] p : parts) if (p != null) md.update(p);
            return md.digest();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    /** Per-connection RTSP pairing and FairPlay session state. */
    static final class Session {
        private byte[] theirX25519Pub;
        private byte[] theirEdPub;
        private byte[] ourX25519Priv;
        private byte[] ourX25519Pub;
        private byte[] ecdhSecret;
        private Cipher pairVerifyCipher;
        private byte[] fpMsg3;
        private byte[] eaesKey;
        private byte[] audioIv;

        byte[] pairSetup() {
            return serverPublicKey();
        }

        byte[] pairVerify(byte[] data) throws Exception {
            if (data == null || data.length < 4) return null;
            int step = data[0] & 0xff;
            if (step == 1) {
                if (data.length < 68) return null;
                theirX25519Pub = Arrays.copyOfRange(data, 4, 36);
                theirEdPub = Arrays.copyOfRange(data, 36, 68);
                ourX25519Priv = new byte[32];
                RNG.nextBytes(ourX25519Priv);
                ourX25519Pub = x25519(ourX25519Priv, null);
                ecdhSecret = x25519(ourX25519Priv, theirX25519Pub);

                byte[] msg = new byte[64];
                System.arraycopy(ourX25519Pub, 0, msg, 0, 32);
                System.arraycopy(theirX25519Pub, 0, msg, 32, 32);
                byte[] sig = ed25519Sign(msg, serverEdPub, serverEdPriv);

                byte[] key = Arrays.copyOf(sha512("Pair-Verify-AES-Key".getBytes(StandardCharsets.UTF_8), ecdhSecret), 16);
                byte[] iv = Arrays.copyOf(sha512("Pair-Verify-AES-IV".getBytes(StandardCharsets.UTF_8), ecdhSecret), 16);
                pairVerifyCipher = Cipher.getInstance("AES/CTR/NoPadding");
                pairVerifyCipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
                byte[] encSig = pairVerifyCipher.update(sig);

                byte[] out = new byte[96];
                System.arraycopy(ourX25519Pub, 0, out, 0, 32);
                System.arraycopy(encSig, 0, out, 32, 64);
                return out;
            } else if (step == 0) {
                if (data.length < 68 || pairVerifyCipher == null) return null;
                byte[] encSig = Arrays.copyOfRange(data, 4, 68);
                byte[] sig = pairVerifyCipher.update(encSig);
                byte[] msg = new byte[64];
                System.arraycopy(theirX25519Pub, 0, msg, 0, 32);
                System.arraycopy(ourX25519Pub, 0, msg, 32, 32);
                if (!ed25519Verify(sig, msg, theirEdPub)) {
                    AppLog.w("airplay: pair-verify signature check failed");
                    return null;
                }
                return new byte[0];
            }
            return null;
        }

        byte[] fairPlaySetup(byte[] data) {
            if (data == null) return null;
            if (data.length == 164) {
                fpMsg3 = data.clone();
            }
            return fpSetup(data);
        }

        boolean setupKeys(byte[] ekey, byte[] eiv) {
            if (fpMsg3 == null || ekey == null || ekey.length < 72 || eiv == null || eiv.length < 16) return false;
            byte[] rawAesKey = fpDecrypt(fpMsg3, ekey);
            if (rawAesKey == null) return false;
            audioIv = Arrays.copyOf(eiv, 16);
            if (ecdhSecret != null) {
                eaesKey = Arrays.copyOf(sha512(rawAesKey, ecdhSecret), 16);
            } else {
                eaesKey = Arrays.copyOf(rawAesKey, 16);
            }
            return true;
        }

        Cipher createVideoCipher(long streamConnectionID) throws Exception {
            if (eaesKey == null) return null;
            String idUnsigned = Long.toUnsignedString(streamConnectionID);
            byte[] kHash = sha512(("AirPlayStreamKey" + idUnsigned).getBytes(StandardCharsets.UTF_8), eaesKey);
            byte[] ivHash = sha512(("AirPlayStreamIV" + idUnsigned).getBytes(StandardCharsets.UTF_8), eaesKey);
            byte[] key = Arrays.copyOf(kHash, 16);
            byte[] iv = Arrays.copyOf(ivHash, 16);
            Cipher cipher = Cipher.getInstance("AES/CTR/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
            return cipher;
        }

        byte[] decryptAudioPacket(byte[] packet, int offset, int len) {
            if (eaesKey == null || audioIv == null || len <= 0) return null;
            byte[] out = new byte[len];
            int blockBytes = (len / 16) * 16;
            try {
                if (blockBytes > 0) {
                    Cipher cbc = Cipher.getInstance("AES/CBC/NoPadding");
                    cbc.init(Cipher.DECRYPT_MODE, new SecretKeySpec(eaesKey, "AES"), new IvParameterSpec(audioIv));
                    cbc.doFinal(packet, offset, blockBytes, out, 0);
                }
                if (len > blockBytes) {
                    System.arraycopy(packet, offset + blockBytes, out, blockBytes, len - blockBytes);
                }
                return out;
            } catch (Exception e) {
                return null;
            }
        }
    }

    /** Formats a map of TXT key-value pairs into DNS-SD TXT wire bytes (each entry prefixed by 1-byte length). */
    static byte[] buildTxtBytes(Map<String, String> map) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (Map.Entry<String, String> e : map.entrySet()) {
            byte[] entry = (e.getKey() + "=" + e.getValue()).getBytes(StandardCharsets.UTF_8);
            if (entry.length < 256) {
                out.write(entry.length);
                out.write(entry, 0, entry.length);
            }
        }
        return out.toByteArray();
    }

    // MARK: - Binary Plist (bplist00) Parser & Writer

    @SuppressWarnings("unchecked")
    static Map<String, Object> parseBplist(byte[] data) {
        if (data == null || data.length < 40) return new LinkedHashMap<>();
        String magic = new String(data, 0, 8, StandardCharsets.US_ASCII);
        if (!"bplist00".equals(magic)) return new LinkedHashMap<>();
        int trailer = data.length - 32;
        int offsetIntSize = data[trailer + 6] & 0xff;
        int objectRefSize = data[trailer + 7] & 0xff;
        int numObjects = (int) readUIntBE(data, trailer + 8, 8);
        int topObject = (int) readUIntBE(data, trailer + 16, 8);
        int offsetTableOffset = (int) readUIntBE(data, trailer + 24, 8);
        if (numObjects <= 0 || offsetTableOffset < 8 || offsetTableOffset >= trailer) return new LinkedHashMap<>();

        int[] offsets = new int[numObjects];
        for (int i = 0; i < numObjects; i++) {
            offsets[i] = (int) readUIntBE(data, offsetTableOffset + i * offsetIntSize, offsetIntSize);
        }
        Object root = parseObject(data, offsets, objectRefSize, topObject);
        return root instanceof Map ? (Map<String, Object>) root : new LinkedHashMap<>();
    }

    private static Object parseObject(byte[] data, int[] offsets, int refSize, int objIdx) {
        if (objIdx < 0 || objIdx >= offsets.length) return null;
        int pos = offsets[objIdx];
        if (pos < 8 || pos >= data.length - 32) return null;
        int marker = data[pos] & 0xff;
        int type = (marker & 0xf0) >> 4;
        int info = marker & 0x0f;
        switch (type) {
            case 0x0:
                if (info == 0x08) return Boolean.FALSE;
                if (info == 0x09) return Boolean.TRUE;
                return null;
            case 0x1: {
                int bytes = 1 << info;
                return readUIntBE(data, pos + 1, bytes);
            }
            case 0x2: {
                int bytes = 1 << info;
                long bits = readUIntBE(data, pos + 1, bytes);
                return bytes == 4 ? (double) Float.intBitsToFloat((int) bits) : Double.longBitsToDouble(bits);
            }
            case 0x4: {
                int[] lenAndPos = readLength(data, pos, info);
                return Arrays.copyOfRange(data, lenAndPos[1], lenAndPos[1] + lenAndPos[0]);
            }
            case 0x5: {
                int[] lenAndPos = readLength(data, pos, info);
                return new String(data, lenAndPos[1], lenAndPos[0], StandardCharsets.US_ASCII);
            }
            case 0x6: {
                int[] lenAndPos = readLength(data, pos, info);
                return new String(data, lenAndPos[1], lenAndPos[0] * 2, StandardCharsets.UTF_16BE);
            }
            case 0xA: {
                int[] lenAndPos = readLength(data, pos, info);
                int count = lenAndPos[0];
                int p = lenAndPos[1];
                List<Object> list = new ArrayList<>(count);
                for (int i = 0; i < count; i++) {
                    int ref = (int) readUIntBE(data, p + i * refSize, refSize);
                    list.add(parseObject(data, offsets, refSize, ref));
                }
                return list;
            }
            case 0xD: {
                int[] lenAndPos = readLength(data, pos, info);
                int count = lenAndPos[0];
                int p = lenAndPos[1];
                Map<String, Object> map = new LinkedHashMap<>(count);
                for (int i = 0; i < count; i++) {
                    int kRef = (int) readUIntBE(data, p + i * refSize, refSize);
                    int vRef = (int) readUIntBE(data, p + (count + i) * refSize, refSize);
                    Object k = parseObject(data, offsets, refSize, kRef);
                    if (k != null) map.put(k.toString(), parseObject(data, offsets, refSize, vRef));
                }
                return map;
            }
            default:
                return null;
        }
    }

    private static int[] readLength(byte[] data, int pos, int info) {
        if (info != 0x0f) return new int[] {info, pos + 1};
        int intMarker = data[pos + 1] & 0xff;
        int bytes = 1 << (intMarker & 0x0f);
        int len = (int) readUIntBE(data, pos + 2, bytes);
        return new int[] {len, pos + 2 + bytes};
    }

    private static long readUIntBE(byte[] data, int offset, int bytes) {
        long val = 0;
        for (int i = 0; i < bytes; i++) {
            val = (val << 8) | (data[offset + i] & 0xffL);
        }
        return val;
    }

    /** Serializes a nested Map/List/primitive hierarchy into an Apple Binary Plist (`bplist00`). */
    static byte[] writeBplist(Object root) throws IOException {
        List<Object> objects = new ArrayList<>();
        collectObjects(root, objects);
        int numObjects = objects.size();
        int refSize = numObjects < 256 ? 1 : 2;

        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(raw);
        out.write("bplist00".getBytes(StandardCharsets.US_ASCII));

        int[] offsets = new int[numObjects];
        for (int i = 0; i < numObjects; i++) {
            offsets[i] = out.size();
            Object o = objects.get(i);
            if (o == null) {
                out.writeByte(0x00);
            } else if (o instanceof Boolean) {
                out.writeByte(((Boolean) o) ? 0x09 : 0x08);
            } else if (o instanceof Integer || o instanceof Long) {
                long v = ((Number) o).longValue();
                writeIntObject(out, v);
            } else if (o instanceof Double || o instanceof Float) {
                out.writeByte(0x23);
                out.writeLong(Double.doubleToRawLongBits(((Number) o).doubleValue()));
            } else if (o instanceof byte[]) {
                byte[] b = (byte[]) o;
                writeHeader(out, 0x40, b.length);
                out.write(b);
            } else if (o instanceof String) {
                String s = (String) o;
                boolean ascii = true;
                for (int c = 0; c < s.length(); c++) if (s.charAt(c) > 0x7f) { ascii = false; break; }
                if (ascii) {
                    byte[] b = s.getBytes(StandardCharsets.US_ASCII);
                    writeHeader(out, 0x50, b.length);
                    out.write(b);
                } else {
                    byte[] b = s.getBytes(StandardCharsets.UTF_16BE);
                    writeHeader(out, 0x60, s.length());
                    out.write(b);
                }
            } else if (o instanceof List) {
                List<?> list = (List<?>) o;
                writeHeader(out, 0xA0, list.size());
                for (Object item : list) writeRef(out, indexOfRef(objects, item), refSize);
            } else if (o instanceof Map) {
                Map<?, ?> map = (Map<?, ?>) o;
                writeHeader(out, 0xD0, map.size());
                for (Object k : map.keySet()) writeRef(out, indexOfRef(objects, k), refSize);
                for (Object v : map.values()) writeRef(out, indexOfRef(objects, v), refSize);
            }
        }

        int offsetTableOffset = out.size();
        int offsetIntSize = offsetTableOffset < 256 ? 1 : offsetTableOffset < 65536 ? 2 : 4;
        for (int off : offsets) writeRef(out, off, offsetIntSize);

        // 32-byte trailer
        out.write(new byte[6]);
        out.writeByte(offsetIntSize);
        out.writeByte(refSize);
        out.writeLong(numObjects);
        out.writeLong(0); // topObject is index 0
        out.writeLong(offsetTableOffset);
        out.flush();
        return raw.toByteArray();
    }

    private static int collectObjects(Object o, List<Object> list) {
        int idx = list.size();
        list.add(o);
        if (o instanceof List) {
            for (Object item : (List<?>) o) collectObjects(item, list);
        } else if (o instanceof Map) {
            Map<?, ?> map = (Map<?, ?>) o;
            for (Object k : map.keySet()) collectObjects(k, list);
            for (Object v : map.values()) collectObjects(v, list);
        }
        return idx;
    }

    private static int indexOfRef(List<Object> list, Object target) {
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i) == target) return i;
        }
        for (int i = 0; i < list.size(); i++) {
            if (target != null && target.equals(list.get(i))) return i;
        }
        return 0;
    }

    private static void writeHeader(DataOutputStream out, int typeHigh, int len) throws IOException {
        if (len < 15) {
            out.writeByte(typeHigh | len);
        } else {
            out.writeByte(typeHigh | 0x0f);
            writeIntObject(out, len);
        }
    }

    private static void writeIntObject(DataOutputStream out, long v) throws IOException {
        if (v >= 0 && v <= 0xffL) {
            out.writeByte(0x10);
            out.writeByte((int) v);
        } else if (v >= 0 && v <= 0xffffL) {
            out.writeByte(0x11);
            out.writeShort((int) v);
        } else if (v >= 0 && v <= 0xffffffffL) {
            out.writeByte(0x12);
            out.writeInt((int) v);
        } else {
            out.writeByte(0x13);
            out.writeLong(v);
        }
    }

    private static void writeRef(DataOutputStream out, int val, int bytes) throws IOException {
        if (bytes == 1) out.writeByte(val);
        else if (bytes == 2) out.writeShort(val);
        else out.writeInt(val);
    }

    static float readFloatLE(byte[] buf, int off) {
        return ByteBuffer.wrap(buf, off, 4).order(ByteOrder.LITTLE_ENDIAN).getFloat();
    }

    static int readIntLE(byte[] buf, int off) {
        return ByteBuffer.wrap(buf, off, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
    }

    static long readLongLE(byte[] buf, int off) {
        return ByteBuffer.wrap(buf, off, 8).order(ByteOrder.LITTLE_ENDIAN).getLong();
    }
}
