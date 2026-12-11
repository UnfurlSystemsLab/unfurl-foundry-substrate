package com.unfurl.foundry.substrate.ports;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.unfurl.foundry.substrate.runstate.ExecutionJsonSnapshot;

import java.util.Map;
import java.util.regex.Pattern;

/**
 * Value Object: a tool call that has not finished because something it started is waiting (substrate LLD, <em>Worker
 * waits</em>, build-spec slice 11). The engine suspends the calling phase on it instead of treating the call as done.
 *
 * <p>{@code kind} is an upper-case token naming what waits; this slice defines {@link #WORKER}, a delegated agent run,
 * whose {@code reference} is the worker's child run id and whose {@code details} are {@code workerRef},
 * {@code childRunId}, {@code activationId} and {@code workerStatus}. Details are identifiers and statuses only, never
 * input or output, and are deeply frozen.
 *
 * @param kind      what waits, e.g. {@code WORKER}
 * @param reference the waiting thing's identity (for {@code WORKER}, the child run id)
 * @param details   content-free identifiers describing the wait
 */
public record ToolCallWait(String kind, String reference, Map<String, Object> details) {
    /** The wait kind of a delegated worker agent run that is itself waiting. */
    public static final String WORKER = "WORKER";

    private static final Pattern KIND = Pattern.compile("[A-Z][A-Z0-9_]*");

    /** Validating constructor: requires an upper-case kind and a reference, and freezes the details. */
    public ToolCallWait {
        if (kind == null || !KIND.matcher(kind).matches()) {
            throw new IllegalArgumentException("tool call wait kind must be an upper-case token");
        }
        if (reference == null || reference.isBlank()) {
            throw new IllegalArgumentException("tool call wait reference is required");
        }
        details = ExecutionJsonSnapshot.freeze(details);
    }

    /** Query: whether this wait is a delegated worker's (not a JSON property). */
    @JsonIgnore
    public boolean isWorker() {
        return WORKER.equals(kind);
    }
}
