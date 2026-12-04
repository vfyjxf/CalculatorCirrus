package dev.vfyjxf.cirrus.api.planning.tag;

import dev.vfyjxf.cloudlib.api.util.Namespace;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Objects;

/**
 * Deterministic SHA-256 canonical semantic key for recipes (handles missing-ID JEI recipes).
 */
public record RecipeSemanticKey(
    Namespace systemId,
    String sha256Hex,
    String canonicalDescriptor,
    String lineageGroup
) implements Comparable<RecipeSemanticKey> {

    private static final ThreadLocal<MessageDigest> sha256Local = ThreadLocal.withInitial(() -> {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    });

    private static final char[] hexDigits = "0123456789abcdef".toCharArray();

    public RecipeSemanticKey {
        Objects.requireNonNull(systemId, "systemId");
        Objects.requireNonNull(sha256Hex, "sha256Hex");
        Objects.requireNonNull(canonicalDescriptor, "canonicalDescriptor");
        Objects.requireNonNull(lineageGroup, "lineageGroup");
    }

    public static RecipeSemanticKey of(Namespace systemId, String canonicalDescriptor, String lineageGroup) {
        Objects.requireNonNull(systemId, "systemId");
        Objects.requireNonNull(canonicalDescriptor, "canonicalDescriptor");
        Objects.requireNonNull(lineageGroup, "lineageGroup");
        return new RecipeSemanticKey(systemId, sha256Hex(canonicalDescriptor), canonicalDescriptor, lineageGroup);
    }

    /**
     * Compact factory that stores only the precomputed SHA-256 hex digest without retaining
     * multi-kilobyte uncompressed descriptor strings in the compiled graph heap.
     */
    public static RecipeSemanticKey ofDigest(Namespace systemId, String sha256Hex, String lineageGroup) {
        Objects.requireNonNull(systemId, "systemId");
        Objects.requireNonNull(sha256Hex, "sha256Hex");
        Objects.requireNonNull(lineageGroup, "lineageGroup");
        return new RecipeSemanticKey(systemId, sha256Hex, "", lineageGroup);
    }

    public static MessageDigest threadLocalSha256() {
        MessageDigest md = sha256Local.get();
        md.reset();
        return md;
    }

    public static String toHex(byte[] digest) {
        char[] out = new char[digest.length * 2];
        for (int i = 0; i < digest.length; i++) {
            int v = digest[i] & 0xFF;
            out[i * 2] = hexDigits[v >>> 4];
            out[i * 2 + 1] = hexDigits[v & 0x0F];
        }
        return new String(out);
    }

    public static String sha256Hex(String text) {
        MessageDigest md = threadLocalSha256();
        md.update(text.getBytes(StandardCharsets.UTF_8));
        return toHex(md.digest());
    }

    @Override
    public int compareTo(RecipeSemanticKey other) {
        int c = this.systemId.toString().compareTo(other.systemId.toString());
        if (c != 0) return c;
        c = this.sha256Hex.compareTo(other.sha256Hex);
        if (c != 0) return c;
        return this.canonicalDescriptor.compareTo(other.canonicalDescriptor);
    }
}
