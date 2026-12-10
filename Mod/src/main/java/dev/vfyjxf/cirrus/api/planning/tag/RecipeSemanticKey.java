package dev.vfyjxf.cirrus.api.planning.tag;

import dev.vfyjxf.cloudlib.api.util.Namespace;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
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

    private static final HexFormat hexFormat = HexFormat.of();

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
        return hexFormat.formatHex(digest);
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
