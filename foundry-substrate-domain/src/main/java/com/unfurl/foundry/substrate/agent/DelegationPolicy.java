package com.unfurl.foundry.substrate.agent;

/**
 * Value Object: the bound a supervisor places on delegation through its agent tools.
 *
 * <p>{@code maxDepth} is the deepest delegation chain a call from this agent may start: a supervisor's own worker is
 * depth 1, that worker's worker depth 2, and so on. A call that would exceed it fails with
 * {@code DELEGATION_DEPTH_EXCEEDED} before any child starts. Required for every agent that declares an agent tool.
 */
public record DelegationPolicy(int maxDepth) {
    /**
     * Execution-context metadata key holding a run's delegation depth (absent = 0, a top-level run). The delegate writes
     * a worker's depth; a durable host restores it from its frozen run authority on every continuation.
     */
    public static final String DEPTH_KEY = "unfurl.delegationDepth";

    /** Validating constructor: a delegation bound must allow at least one level, or the agent tools could never run. */
    public DelegationPolicy {
        if (maxDepth < 1) {
            throw new IllegalArgumentException("delegationPolicy.maxDepth must be >= 1");
        }
    }

    /**
     * Parser: the delegation depth carried in execution-context metadata; absent is 0, anything but a non-negative
     * integer is refused, so a malformed depth can never read as a shallower one.
     */
    public static int depth(java.util.Map<String, Object> metadata) {
        Object value = metadata == null ? null : metadata.get(DEPTH_KEY);
        if (value == null) return 0;
        if (value instanceof Number number && number.intValue() >= 0 && number.doubleValue() == number.intValue()) {
            return number.intValue();
        }
        throw new IllegalArgumentException(DEPTH_KEY + " must be a non-negative integer");
    }
}
