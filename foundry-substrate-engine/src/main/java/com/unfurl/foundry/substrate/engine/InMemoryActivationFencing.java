package com.unfurl.foundry.substrate.engine;

import com.unfurl.foundry.substrate.delegation.ActivationFence;
import com.unfurl.foundry.substrate.delegation.ActivationFencedException;
import com.unfurl.foundry.substrate.ports.ActivationFencing;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Adapter: the embedded runtime's in-process {@link ActivationFencing}, one lock and one fence per child run.
 *
 * <p>The embedded runtime shares this object's per-run lock, so a fence check and the write it guards (a state save,
 * the create-if-absent of a start) are one critical section with every takeover, as Foundry's durable store does with
 * its run lock. Fences live as long as this object; tokens are never reused within it. Lock objects are never removed,
 * so a run id always maps to the same monitor (one small object per fenced run, the same lifetime as the in-memory run
 * store).
 */
public final class InMemoryActivationFencing implements ActivationFencing {
    private final ConcurrentHashMap<String, Object> locks = new ConcurrentHashMap<>();
    /** Guarded by the per-run lock of each key. */
    private final Map<String, ActivationFence> fences = new HashMap<>();

    /** Query: the run's current fence, read under its lock. */
    @Override
    public Optional<ActivationFence> fence(String tenantId, String runId) {
        String key = key(tenantId, runId);
        synchronized (lock(key)) {
            synchronized (fences) {
                return Optional.ofNullable(fences.get(key));
            }
        }
    }

    /** Compare-and-set: installs {@code next} iff the current fence is {@code expected} and the token follows it. */
    @Override
    public boolean takeOver(String tenantId, String runId, Optional<ActivationFence> expected, ActivationFence next) {
        Objects.requireNonNull(expected, "expected fence is required (empty for none)");
        Objects.requireNonNull(next, "next fence is required");
        long requiredToken = expected.map(fence -> fence.token() + 1).orElse(1L);
        if (next.token() != requiredToken) {
            throw new IllegalArgumentException("next fence token must be " + requiredToken);
        }
        String key = key(tenantId, runId);
        synchronized (lock(key)) {
            synchronized (fences) {
                if (!Objects.equals(fences.get(key), expected.orElse(null))) return false;
                fences.put(key, next);
                return true;
            }
        }
    }

    /**
     * Guarded action: runs {@code action} under the run's lock iff {@code writer} is the run's current fence.
     *
     * @throws ActivationFencedException when another holder has taken the run over
     */
    public <T> T whileCurrent(String tenantId, String runId, ActivationFence writer, Supplier<T> action) {
        String key = key(tenantId, runId);
        synchronized (lock(key)) {
            ActivationFence current;
            synchronized (fences) {
                current = fences.get(key);
            }
            if (!Objects.equals(current, writer)) throw new ActivationFencedException(runId);
            return action.get();
        }
    }

    /** Guard: refuses a writer whose fence is no longer current (the embedded pre-send confirmation). */
    public void requireCurrent(String tenantId, String runId, ActivationFence writer) {
        whileCurrent(tenantId, runId, writer, () -> null);
    }

    /** Key Strategy: tenant key and run id, separated by a newline that neither may contain meaningfully. */
    private static String key(String tenantId, String runId) {
        if (runId == null || runId.isBlank()) throw new IllegalArgumentException("runId is required");
        return ActivationFencing.tenantKey(tenantId) + "\n" + runId;
    }

    /** Lock registry: the stable monitor of a run. */
    private Object lock(String key) {
        return locks.computeIfAbsent(key, ignored -> new Object());
    }
}
