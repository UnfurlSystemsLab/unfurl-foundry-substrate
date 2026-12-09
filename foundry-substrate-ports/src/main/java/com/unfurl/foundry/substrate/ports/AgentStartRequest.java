package com.unfurl.foundry.substrate.ports;

import com.unfurl.foundry.substrate.agent.AgentDefinition;
import com.unfurl.foundry.substrate.delegation.ActivationFence;
import com.unfurl.substrate.policy.ExecutionContext;

import java.util.Map;
import java.util.Objects;

/**
 * Value Object (Parameter Object): one request to start an agent run.
 *
 * <p>Without {@code runId} and {@code fence} it is an ordinary start, which mints a fresh run id. With both, it is the
 * idempotent start of an activation's child run: the runtime creates the run under exactly that id if absent, returns
 * the existing run when it was started with the same definition and input, refuses a different one
 * ({@code CHILD_RUN_CONFLICT}), and refuses any writer whose fence is not the run's current fence
 * ({@code ACTIVATION_FENCED}). It lives in the ports module because it carries the {@link ExecutionContext}.
 */
public record AgentStartRequest(
        AgentDefinition agent,
        Map<String, Object> input,
        ExecutionContext context,
        String runId,
        ActivationFence fence
) {
    /** Validating constructor: the agent is required; run id and fence are both present or both absent. */
    public AgentStartRequest {
        Objects.requireNonNull(agent, "agent is required");
        input = input == null ? Map.of() : Map.copyOf(input);
        context = context == null ? ExecutionContext.empty() : context;
        if ((runId == null) != (fence == null)) {
            throw new IllegalArgumentException("runId and fence are both present or both absent");
        }
        if (runId != null && runId.isBlank()) {
            throw new IllegalArgumentException("runId must not be blank");
        }
    }

    /** Factory: an ordinary start, with a run id the runtime mints. */
    public static AgentStartRequest of(AgentDefinition agent, Map<String, Object> input, ExecutionContext context) {
        return new AgentStartRequest(agent, input, context, null, null);
    }

    /** Query: whether the caller names the run id (and so the fence) of an activation's child run. */
    public boolean hasRunId() {
        return runId != null;
    }
}
