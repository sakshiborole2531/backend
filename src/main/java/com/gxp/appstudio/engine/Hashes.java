package com.gxp.appstudio.engine;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** SHA-256 hashes for the audit chain, signatures, files and versions. Same formulas as the original application. */
public final class Hashes {

    public static final String FIRST = "0".repeat(64);

    private Hashes() {
    }

    public static String sha256(String text) {
        return sha256(text.getBytes(StandardCharsets.UTF_8));
    }

    public static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String audit(String previous, long seq, long atMs, String user, String action, String application,
            String reference, String field, String oldValue, String newValue, String reason) {
        return sha256(String.join("|", previous, Long.toString(seq), Long.toString(atMs), user, action, application, reference, field, oldValue, newValue, reason));
    }

    public static String signature(String id, String user, String name, String reference, String revision, String meaning,
            String dataHash, String comment, long atMs) {
        return sha256(String.join("|", id, user, name, reference, revision, meaning, dataHash, comment, Long.toString(atMs)));
    }
}
