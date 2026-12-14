package io.kafetv;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Hardened Apple Binary Plist (`bplist00`) parser and writer for AirPlay RTSP payloads.
 * Enforces strict bounds, object count, and recursion depth limits so malformed LAN packets can never throw
 * StackOverflowError, NegativeArraySizeException, or OutOfMemoryError inside the `:home` process.
 */
final class BinaryPlist {
    private BinaryPlist() {}

    private static final int MAX_OBJECTS = 4096;
    private static final int MAX_DEPTH = 16;
    private static final int MAX_VISITED = 4096;
    private static final int MAX_TOTAL_BYTES = 1 << 20;

    @SuppressWarnings("unchecked")
    static Map<String, Object> parse(byte[] data) {
        if (data == null || data.length < 40 || data.length > 4 * 1024 * 1024) return new LinkedHashMap<>();
        String magic = new String(data, 0, 8, StandardCharsets.US_ASCII);
        if (!"bplist00".equals(magic)) return new LinkedHashMap<>();
        int trailer = data.length - 32;
        int offsetIntSize = data[trailer + 6] & 0xff;
        int objectRefSize = data[trailer + 7] & 0xff;
        if ((offsetIntSize != 1 && offsetIntSize != 2 && offsetIntSize != 4 && offsetIntSize != 8)
                || (objectRefSize != 1 && objectRefSize != 2 && objectRefSize != 4)) {
            return new LinkedHashMap<>();
        }
        long numObjectsLong = readUIntBE(data, trailer + 8, 8);
        long topObjectLong = readUIntBE(data, trailer + 16, 8);
        long offsetTableLong = readUIntBE(data, trailer + 24, 8);
        if (numObjectsLong <= 0 || numObjectsLong > MAX_OBJECTS || topObjectLong < 0 || topObjectLong >= numObjectsLong
                || offsetTableLong < 8 || offsetTableLong + numObjectsLong * offsetIntSize > trailer) {
            return new LinkedHashMap<>();
        }
        int numObjects = (int) numObjectsLong;
        int offsetTableOffset = (int) offsetTableLong;
        int[] offsets = new int[numObjects];
        for (int i = 0; i < numObjects; i++) {
            long off = readUIntBE(data, offsetTableOffset + i * offsetIntSize, offsetIntSize);
            if (off < 8 || off >= trailer) return new LinkedHashMap<>();
            offsets[i] = (int) off;
        }
        Object root = parseObject(data, trailer, offsets, objectRefSize, (int) topObjectLong, 0, new int[2]);
        return root instanceof Map ? (Map<String, Object>) root : new LinkedHashMap<>();
    }

    private static Object parseObject(byte[] data, int limit, int[] offsets, int refSize, int objIdx, int depth,
                                      int[] budget) {
        if (depth > MAX_DEPTH || objIdx < 0 || objIdx >= offsets.length || ++budget[0] > MAX_VISITED) return null;
        int pos = offsets[objIdx];
        if (pos < 8 || pos >= limit) return null;
        int marker = data[pos] & 0xff;
        int type = (marker & 0xf0) >> 4;
        int info = marker & 0x0f;
        switch (type) {
            case 0x0:
                if (info == 0x08) return Boolean.FALSE;
                if (info == 0x09) return Boolean.TRUE;
                return null;
            case 0x1: {
                if (info > 3) return null;
                int bytes = 1 << info;
                if (pos + 1 + bytes > limit) return null;
                return readUIntBE(data, pos + 1, bytes);
            }
            case 0x2: {
                if (info != 2 && info != 3) return null;
                int bytes = 1 << info;
                if (pos + 1 + bytes > limit) return null;
                long bits = readUIntBE(data, pos + 1, bytes);
                return bytes == 4 ? (double) Float.intBitsToFloat((int) bits) : Double.longBitsToDouble(bits);
            }
            case 0x4: {
                int[] lp = readLength(data, limit, pos, info);
                if (lp == null || lp[0] > limit - lp[1] || lp[0] > MAX_TOTAL_BYTES - budget[1]) return null;
                budget[1] += lp[0];
                return Arrays.copyOfRange(data, lp[1], lp[1] + lp[0]);
            }
            case 0x5: {
                int[] lp = readLength(data, limit, pos, info);
                if (lp == null || lp[0] > limit - lp[1] || lp[0] > MAX_TOTAL_BYTES - budget[1]) return null;
                budget[1] += lp[0];
                return new String(data, lp[1], lp[0], StandardCharsets.US_ASCII);
            }
            case 0x6: {
                int[] lp = readLength(data, limit, pos, info);
                if (lp == null || lp[0] > (limit - lp[1]) / 2 || lp[0] * 2 > MAX_TOTAL_BYTES - budget[1]) return null;
                budget[1] += lp[0] * 2;
                return new String(data, lp[1], lp[0] * 2, StandardCharsets.UTF_16BE);
            }
            case 0xA: {
                int[] lp = readLength(data, limit, pos, info);
                if (lp == null) return null;
                int count = lp[0], p = lp[1];
                if (count > MAX_OBJECTS || (long) count * refSize > limit - p) return null;
                List<Object> list = new ArrayList<>(Math.min(count, 64));
                for (int i = 0; i < count; i++) {
                    int ref = (int) readUIntBE(data, p + i * refSize, refSize);
                    list.add(parseObject(data, limit, offsets, refSize, ref, depth + 1, budget));
                }
                return list;
            }
            case 0xD: {
                int[] lp = readLength(data, limit, pos, info);
                if (lp == null) return null;
                int count = lp[0], p = lp[1];
                if (count > MAX_OBJECTS || 2L * count * refSize > limit - p) return null;
                Map<String, Object> map = new LinkedHashMap<>(Math.min(count * 2, 64));
                for (int i = 0; i < count; i++) {
                    int kRef = (int) readUIntBE(data, p + i * refSize, refSize);
                    int vRef = (int) readUIntBE(data, p + (count + i) * refSize, refSize);
                    Object k = parseObject(data, limit, offsets, refSize, kRef, depth + 1, budget);
                    if (k != null) map.put(k.toString(), parseObject(data, limit, offsets, refSize, vRef, depth + 1, budget));
                }
                return map;
            }
            default:
                return null;
        }
    }

    private static int[] readLength(byte[] data, int limit, int pos, int info) {
        if (info != 0x0f) return new int[] {info, pos + 1};
        if (pos + 2 > limit) return null;
        int intMarker = data[pos + 1] & 0xff;
        if (((intMarker & 0xf0) >> 4) != 0x01 || (intMarker & 0x0f) > 2) return null;
        int bytes = 1 << (intMarker & 0x0f);
        if (pos + 2 + bytes > limit) return null;
        long len = readUIntBE(data, pos + 2, bytes);
        if (len < 0 || len > limit) return null;
        return new int[] {(int) len, pos + 2 + bytes};
    }

    private static long readUIntBE(byte[] data, int offset, int bytes) {
        long val = 0;
        for (int i = 0; i < bytes; i++) {
            val = (val << 8) | (data[offset + i] & 0xffL);
        }
        return val;
    }

    /** Serializes a nested Map/List/primitive hierarchy into an Apple Binary Plist (`bplist00`). */
    static byte[] write(Object root) throws IOException {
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
                writeIntObject(out, ((Number) o).longValue());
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

        out.write(new byte[6]);
        out.writeByte(offsetIntSize);
        out.writeByte(refSize);
        out.writeLong(numObjects);
        out.writeLong(0);
        out.writeLong(offsetTableOffset);
        out.flush();
        return raw.toByteArray();
    }

    private static void collectObjects(Object o, List<Object> list) {
        list.add(o);
        if (o instanceof List) {
            for (Object item : (List<?>) o) collectObjects(item, list);
        } else if (o instanceof Map) {
            Map<?, ?> map = (Map<?, ?>) o;
            for (Object k : map.keySet()) collectObjects(k, list);
            for (Object v : map.values()) collectObjects(v, list);
        }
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
}
