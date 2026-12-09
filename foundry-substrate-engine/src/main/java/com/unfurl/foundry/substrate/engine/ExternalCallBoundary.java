package com.unfurl.foundry.substrate.engine;

import com.unfurl.foundry.substrate.delegation.ActivationFence;

import java.util.Objects;
import java.util.function.Supplier;

/** Strategy port: lets a host govern one external invocation without owning its implementation. */
public interface ExternalCallBoundary {
    /** Dispatch operation: invokes exactly once or fails before invocation; hosts may journal both transitions. */
    <T> T invoke(Call call, Supplier<T> invocation);

    /** Null Object Strategy: preserves direct in-process invocation for non-durable embedded hosts. */
    static ExternalCallBoundary direct() {
        return new ExternalCallBoundary() {
            /** Direct dispatch: performs no persistence, ignores any writer and invokes the supplied operation once. */
            @Override public <T> T invoke(Call call, Supplier<T> invocation) {
                Objects.requireNonNull(call, "external call is required");
                return Objects.requireNonNull(invocation, "invocation is required").get();
            }
        };
    }

    /**
     * Value Object: carries exact dispatch identity and digest input, never a replay instruction.
     *
     * <p>{@code writer} is present for a call of a fenced run: it names the fenced run and the fence the call is written
     * under, so a durable host can refuse a stale writer's intent and confirm the writer immediately before the send. It
     * is null for an unfenced run. A call that belongs to one run but is fenced by another (a composition's child-agent
     * call, fenced by the child run) names the fenced run in {@link Writer#runId()}.
     */
    record Call(String tenantId, String runId, String callId, Kind kind, String bindingRef, Object request,
                Writer writer) {
        /** Validating constructor: rejects identity gaps before a host can record or dispatch the call. */
        public Call {
            if (tenantId != null && tenantId.isBlank()) throw new IllegalArgumentException("tenantId cannot be blank");
            if (runId == null || runId.isBlank()) throw new IllegalArgumentException("runId is required");
            if (callId == null || callId.isBlank()) throw new IllegalArgumentException("callId is required");
            Objects.requireNonNull(kind, "external call kind is required");
            if (bindingRef == null || bindingRef.isBlank()) throw new IllegalArgumentException("bindingRef is required");
            Objects.requireNonNull(request, "external call request is required");
        }

        /** Compatibility constructor: a call of an unfenced run, with no writer. */
        public Call(String tenantId, String runId, String callId, Kind kind, String bindingRef, Object request) {
            this(tenantId, runId, callId, kind, bindingRef, request, null);
        }
    }

    /**
     * Value Object: the writer of a fenced call, that is the fenced run and the fence the caller holds on it.
     */
    record Writer(String runId, ActivationFence fence) {
        /** Validating constructor: a writer names its fenced run and carries its fence. */
        public Writer {
            if (runId == null || runId.isBlank()) throw new IllegalArgumentException("writer runId is required");
            Objects.requireNonNull(fence, "writer fence is required");
        }
    }

    /**
     * Discriminator: identifies the neutral dispatch family for host-side governance. There is no workflow family: an
     * agent never calls Flow; Flow calls agents.
     */
    enum Kind { PROVIDER, TOOL, CHILD_AGENT }
}
