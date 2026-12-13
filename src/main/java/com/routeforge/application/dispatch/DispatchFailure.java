package com.routeforge.application.dispatch;

/** A dispatch failure safe to present to the operator. */
public final class DispatchFailure extends RuntimeException {
    public enum Kind { INVALID_PLAN, INVALID_COMMAND, NOT_FOUND, CAPACITY }

    private final Kind kind;

    public DispatchFailure(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }
}
