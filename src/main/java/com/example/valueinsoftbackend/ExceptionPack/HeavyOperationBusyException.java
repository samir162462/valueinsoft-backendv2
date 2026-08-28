package com.example.valueinsoftbackend.ExceptionPack;

/** Raised when bounded bulk-work capacity is unavailable. */
public class HeavyOperationBusyException extends RuntimeException {

    private final long retryAfterSeconds;

    public HeavyOperationBusyException(long retryAfterSeconds) {
        super("Another large import or export is running. Try again shortly.");
        this.retryAfterSeconds = Math.max(1, retryAfterSeconds);
    }

    public long getRetryAfterSeconds() {
        return retryAfterSeconds;
    }
}
