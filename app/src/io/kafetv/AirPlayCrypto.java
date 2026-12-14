package io.kafetv;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Map;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Native FairPlay SAP v2.5 + Ed25519 + X25519 cryptography and AES-CTR/CBC stream decryption for the AirPlay receiver.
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
        private boolean pairVerified;
        private byte[] fpMsg3;
        private byte[] eaesKey;
        private SecretKeySpec audioKeySpec;
        private IvParameterSpec audioIvSpec;
        private Cipher audioCipher;

        boolean isPairVerified() {
            return pairVerified;
        }

        byte[] pairSetup() {
            return serverPublicKey();
        }

        byte[] pairVerify(byte[] data) throws Exception {
            if (data == null || data.length < 4) return null;
            int step = data[0] & 0xff;
            if (step == 1) {
                if (data.length < 68) return null;
                pairVerified = false;
                if (ecdhSecret != null) {
                    Arrays.fill(ecdhSecret, (byte) 0);
                    ecdhSecret = null;
                }
                theirX25519Pub = Arrays.copyOfRange(data, 4, 36);
                theirEdPub = Arrays.copyOfRange(data, 36, 68);
                ourX25519Priv = new byte[32];
                RNG.nextBytes(ourX25519Priv);
                ourX25519Pub = x25519(ourX25519Priv, null);
                ecdhSecret = x25519(ourX25519Priv, theirX25519Pub);
                if (ourX25519Pub == null || ecdhSecret == null) return null;

                byte[] msg = new byte[64];
                System.arraycopy(ourX25519Pub, 0, msg, 0, 32);
                System.arraycopy(theirX25519Pub, 0, msg, 32, 32);
                byte[] sig = ed25519Sign(msg, serverEdPub, serverEdPriv);
                if (sig == null) return null;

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
                    pairVerified = false;
                    pairVerifyCipher = null;
                    if (ecdhSecret != null) {
                        Arrays.fill(ecdhSecret, (byte) 0);
                        ecdhSecret = null;
                    }
                    return null;
                }
                pairVerified = true;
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
            if (!pairVerified || fpMsg3 == null || ekey == null || ekey.length < 72 || eiv == null || eiv.length < 16) {
                return false;
            }
            byte[] rawAesKey = fpDecrypt(fpMsg3, ekey);
            if (rawAesKey == null) return false;
            byte[] iv = Arrays.copyOf(eiv, 16);
            if (ecdhSecret != null) {
                eaesKey = Arrays.copyOf(sha512(rawAesKey, ecdhSecret), 16);
            } else {
                eaesKey = Arrays.copyOf(rawAesKey, 16);
            }
            audioKeySpec = new SecretKeySpec(eaesKey, "AES");
            audioIvSpec = new IvParameterSpec(iv);
            audioCipher = null;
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

        /** Decrypts an audio packet in-place into `out` without per-packet Cipher or byte[] allocations. */
        int decryptAudioPacket(byte[] packet, int offset, int len, byte[] out) {
            if (audioKeySpec == null || audioIvSpec == null || len <= 0 || out.length < len) return 0;
            int blockBytes = (len / 16) * 16;
            try {
                if (blockBytes > 0) {
                    if (audioCipher == null) audioCipher = Cipher.getInstance("AES/CBC/NoPadding");
                    audioCipher.init(Cipher.DECRYPT_MODE, audioKeySpec, audioIvSpec);
                    audioCipher.doFinal(packet, offset, blockBytes, out, 0);
                }
                if (len > blockBytes) {
                    System.arraycopy(packet, offset + blockBytes, out, blockBytes, len - blockBytes);
                }
                return len;
            } catch (Exception e) {
                return 0;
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
