package com.unfurl.foundry.substrate.delegation;

/**
 * Value Object: the fence a holder writes a child run under.
 *
 * <p>Every takeover of an activation installs a new fence on the child run with the next token, and every write of the
 * child's execution is accepted only from the holder of the current fence. Tokens increase strictly and are never
 * reused, so a holder that lost its activation can never commit state or begin a send again. {@code activationRef}
 * names the activation the fence belongs to (for example {@code <runId>/a<n>} or
 * {@code <supervisorRunId>/<phaseId>/<toolCallId>}).
 */
public record ActivationFence(String activationRef, long token) {
    /** Validating constructor: an activation is always named and tokens start at 1. */
    public ActivationFence {
        if (activationRef == null || activationRef.isBlank()) {
            throw new IllegalArgumentException("activationRef is required");
        }
        if (token < 1) {
            throw new IllegalArgumentException("fence token must be >= 1");
        }
    }

    /** Factory: the fence that follows {@code current} for an activation (token + 1), or the first fence (token 1). */
    public static ActivationFence next(java.util.Optional<ActivationFence> current, String activationRef) {
        return new ActivationFence(activationRef, current.map(fence -> fence.token() + 1).orElse(1L));
    }
}
