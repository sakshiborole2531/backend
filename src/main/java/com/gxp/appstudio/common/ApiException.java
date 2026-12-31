package com.gxp.appstudio.common;

import java.util.Map;

/** An expected problem, with the HTTP status and a message that people can act on. */
public class ApiException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final int status;
    private final String code;
    private final transient Map<String, String> fields;

    public ApiException(int status, String code, String message, Map<String, String> fields) {
        super(message);
        this.status = status;
        this.code = code;
        this.fields = fields;
    }

    public static ApiException invalid(String message) {
        return new ApiException(422, "INVALID", message, Map.of());
    }

    public static ApiException invalid(String message, Map<String, String> fields) {
        return new ApiException(422, "INVALID", message, fields);
    }

    public static ApiException notFound(String what) {
        return new ApiException(404, "NOT_FOUND", what + " was not found, or you have no access to it.", Map.of());
    }

    public static ApiException denied(String message) {
        return new ApiException(403, "ACCESS_DENIED", message, Map.of());
    }

    public static ApiException conflict(String message) {
        return new ApiException(409, "CONFLICT", message, Map.of());
    }

    public static ApiException unauthorized(String message) {
        return new ApiException(401, "UNAUTHORIZED", message, Map.of());
    }

    /** Stops a change that was prepared on an older copy. */
    public static void checkVersion(Integer sent, Integer stored) {
        if (sent == null || !sent.equals(stored)) {
            throw conflict("Someone else changed this in the meantime. Load it again and repeat your change.");
        }
    }

    public int status() {
        return status;
    }

    public String code() {
        return code;
    }

    public Map<String, String> fields() {
        return fields;
    }
}
