package dev.vfyjxf.cirrus.planning.core.lang;

import java.nio.charset.StandardCharsets;

public final class Fnv1a64 {

    private static final long offsetBasis = 0xcbf29ce484222325L;
    private static final long prime = 0x100000001b3L;

    private Fnv1a64() {}

    public static long hashUtf8(String canonical) {
        return hashBytes(canonical.getBytes(StandardCharsets.UTF_8));
    }

    public static long hashBytes(byte[] bytes) {
        long h = offsetBasis;
        for (byte b : bytes) {
            h ^= (b & 0xffL);
            h *= prime;
        }
        return h;
    }

    public static long mixString(long h, String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x80) {
                h ^= c;
                h *= prime;
            } else {
                byte[] utf8 = s.substring(i).getBytes(StandardCharsets.UTF_8);
                for (byte b : utf8) {
                    h ^= (b & 0xffL);
                    h *= prime;
                }
                return h;
            }
        }
        return h;
    }

    public static long mixByte(long h, int b) {
        h ^= (b & 0xffL);
        return h * prime;
    }

    public static long mixLong(long h, long value) {
        if (value == 0L) {
            return mixByte(h, '0');
        }
        if (value == Long.MIN_VALUE) {
            return mixString(h, "-9223372036854775808");
        }
        if (value < 0L) {
            h = mixByte(h, '-');
            value = -value;
        }
        if (value < 10L) {
            return mixByte(h, '0' + (int) value);
        }
        if (value < 100L) {
            int v = (int) value;
            int tens = v / 10;
            h = mixByte(h, '0' + tens);
            return mixByte(h, '0' + (v - tens * 10));
        }
        long lo = 0L;
        long hi = 0L;
        int count = 0;
        while (value > 0L) {
            long q = value / 10L;
            long d = value - q * 10L;
            if (count < 16) {
                lo |= d << (count << 2);
            } else {
                hi |= d << ((count - 16) << 2);
            }
            count++;
            value = q;
        }
        for (int i = count - 1; i >= 16; i--) {
            h ^= ('0' + ((int) ((hi >>> ((i - 16) << 2)) & 0xFL)));
            h *= prime;
        }
        int loStart = Math.min(count - 1, 15);
        for (int i = loStart; i >= 0; i--) {
            h ^= ('0' + ((int) ((lo >>> (i << 2)) & 0xFL)));
            h *= prime;
        }
        return h;
    }

    public static long initial() {
        return offsetBasis;
    }
}
