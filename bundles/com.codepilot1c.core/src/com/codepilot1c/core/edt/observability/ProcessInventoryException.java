package com.codepilot1c.core.edt.observability;

/** A failed inventory cannot establish that an infobase has no owning process. */
public final class ProcessInventoryException extends IllegalStateException {
    private static final long serialVersionUID = 1L;

    public enum Reason { TIMEOUT, COMMAND_FAILED, INCOMPLETE, MALFORMED }

    private final Reason reason;
    private final String errorOutput;

    public ProcessInventoryException(Reason reason, String message) {
        this(reason, message, "");
    }

    public ProcessInventoryException(Reason reason, String message, String errorOutput) {
        super(message);
        this.reason = reason;
        String detail = errorOutput == null ? "" : errorOutput;
        this.errorOutput = detail.substring(0, Math.min(detail.length(), 4096));
    }

    public ProcessInventoryException(Reason reason, String message, Throwable cause) {
        super(message, cause);
        this.reason = reason;
        this.errorOutput = "";
    }

    public Reason reason() {
        return reason;
    }

    public String errorOutput() {
        return errorOutput;
    }
}
