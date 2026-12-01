package com.routeforge.application.planning;

public final class PlanFailure extends RuntimeException {
    public enum Kind { NOT_FOUND, STALE_MATRIX, UNREADABLE_PLAN, CANDIDATE_EXPIRED, OPTIMIZATION_MISSING }

    private final Kind kind;

    public PlanFailure(Kind kind, String message) {
        this(kind, message, null);
    }

    public PlanFailure(Kind kind, String message, Throwable cause) {
        super(message, cause);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }
}
