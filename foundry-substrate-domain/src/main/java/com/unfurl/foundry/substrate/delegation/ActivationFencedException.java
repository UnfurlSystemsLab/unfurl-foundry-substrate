package com.unfurl.foundry.substrate.delegation;

/**
 * Raised when a holder writes or starts a child run under a fence that is no longer the run's current fence.
 *
 * <p>It is the refusal behind guarantees F1 and F3 of Foundry's activation design: once another holder has taken the
 * activation over, the stale holder can no longer commit state, record a new call intent or begin a send. The code is
 * always {@value #CODE}; the message names the run and never carries payload.
 */
public final class ActivationFencedException extends RuntimeException {
    /** The stable public error code. */
    public static final String CODE = "ACTIVATION_FENCED";

    private final String runId;

    /** Creates the refusal for the run whose fence the writer no longer holds. */
    public ActivationFencedException(String runId) {
        super(CODE + ": the activation of run " + runId + " was taken over by another holder");
        this.runId = runId;
    }

    /** The fenced run's id. */
    public String runId() {
        return runId;
    }

    /** The stable public error code, {@value #CODE}. */
    public String code() {
        return CODE;
    }
}
