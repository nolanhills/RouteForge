package com.routeforge.provider;

/** A provider failure safe to present to the dispatcher. */
public final class GeographyException extends RuntimeException {
    public enum Kind {
        NOT_CONFIGURED, AUTHENTICATION, RATE_LIMIT, TIMEOUT, UNREACHABLE, SERVICE_UNAVAILABLE, INVALID_RESPONSE
    }

    private final Kind kind;

    public GeographyException(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }
}
