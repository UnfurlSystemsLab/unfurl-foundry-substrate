package com.unfurl.foundry.substrate.ports;

import com.unfurl.foundry.substrate.agent.AgentDefinition;
import com.unfurl.foundry.substrate.runstate.AgentRunState;
import com.unfurl.substrate.policy.ExecutionContext;

import java.util.Map;

/**
 * Port for running a multi-phase agent. The substrate ships a minimal in-process
 * implementation ({@code EmbeddedAgentRuntime}); durable/distributed/streaming runtimes
 * live in {@code unfurl-foundry}.
 */
public interface AgentRuntime {
    /** Error code of a runtime that cannot start a run under a caller-given id. */
    String RUN_ID_NOT_SUPPORTED = "RUN_ID_NOT_SUPPORTED";
    /** Error code of an idempotent start whose run id exists with a different definition or input. */
    String CHILD_RUN_CONFLICT = "CHILD_RUN_CONFLICT";

    /** Starts a run under a freshly minted id. */
    AgentRunState start(AgentDefinition agent, Map<String, Object> input, ExecutionContext context);

    /**
     * Starts a run from a request. Without a run id this is {@link #start(AgentDefinition, Map, ExecutionContext)}.
     * With one, a runtime that implements activations creates the run if absent under the request's fence; this
     * default refuses it with {@value #RUN_ID_NOT_SUPPORTED}, so a runtime that cannot honour the id says so instead of
     * starting a second run under a fresh id.
     *
     * @throws UnsupportedOperationException with {@value #RUN_ID_NOT_SUPPORTED} when the request names a run id
     */
    default AgentRunState start(AgentStartRequest request) {
        java.util.Objects.requireNonNull(request, "start request is required");
        if (request.hasRunId()) {
            throw new UnsupportedOperationException(RUN_ID_NOT_SUPPORTED
                    + ": this runtime cannot start a run under a caller-given run id");
        }
        return start(request.agent(), request.input(), request.context());
    }

    AgentRunState resume(String runId, Map<String, Object> signal, ExecutionContext context);

    AgentRunState cancel(String runId, ExecutionContext context);
}
