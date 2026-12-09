package com.unfurl.foundry.substrate.agent;

/**
 * Value Object: the bound a supervisor places on delegation through its agent tools.
 *
 * <p>{@code maxDepth} is the deepest delegation chain a call from this agent may start: a supervisor's own worker is
 * depth 1, that worker's worker depth 2, and so on. A call that would exceed it fails with
 * {@code DELEGATION_DEPTH_EXCEEDED} before any child starts. Required for every agent that declares an agent tool.
 */
public record DelegationPolicy(int maxDepth) {
    /** Validating constructor: a delegation bound must allow at least one level, or the agent tools could never run. */
    public DelegationPolicy {
        if (maxDepth < 1) {
            throw new IllegalArgumentException("delegationPolicy.maxDepth must be >= 1");
        }
    }
}
