package com.unfurl.foundry.substrate.ports;

import com.unfurl.foundry.substrate.delegation.ActivationFence;

import java.util.Optional;

/**
 * Port: the host's per-run activation fence.
 *
 * <p>A holder takes over a child run by reading its fence and installing the next one with a compare-and-set; every
 * later write of that run is accepted only from the current fence's holder. The substrate stays neutral: the engine
 * ships {@code InMemoryActivationFencing} for embedded runs, and Foundry's durable store implements this port (its
 * {@code ActivationFenceStore} extends it) atomically with the run's state under one per-run lock. A tenantless
 * (embedded) run is keyed by the tenant {@code ""}.
 */
public interface ActivationFencing {
    /** The run's current fence, or empty when no activation has taken it over yet. */
    Optional<ActivationFence> fence(String tenantId, String runId);

    /**
     * Atomically installs {@code next} iff the current fence equals {@code expected} (empty = none yet) and
     * {@code next.token} is {@code expected.token + 1}, or 1 when none. Returns false, changing nothing, when another
     * holder won; tokens are never reused, so a lost takeover can never be repeated with the same token.
     */
    boolean takeOver(String tenantId, String runId, Optional<ActivationFence> expected, ActivationFence next);

    /** Normalizer: the tenant key of a run, {@code ""} for a tenantless embedded run. */
    static String tenantKey(String tenantId) {
        return tenantId == null ? "" : tenantId;
    }
}
