package com.unfurl.foundry.substrate.engine;

import com.unfurl.foundry.substrate.agent.AgentToolRef;
import com.unfurl.foundry.substrate.agent.DelegationPolicy;
import com.unfurl.foundry.substrate.delegation.ActivationFence;
import com.unfurl.foundry.substrate.delegation.AgentDelegationRequest;
import com.unfurl.foundry.substrate.delegation.AgentDelegationResult;
import com.unfurl.foundry.substrate.events.AgentEvent;
import com.unfurl.foundry.substrate.events.AgentEventType;
import com.unfurl.foundry.substrate.failure.FailureCategory;
import com.unfurl.foundry.substrate.failure.StructuredFailure;
import com.unfurl.foundry.substrate.ports.ActivationFencing;
import com.unfurl.foundry.substrate.ports.AgentDelegate;
import com.unfurl.foundry.substrate.ports.AgentEventSink;
import com.unfurl.foundry.substrate.ports.ToolCallRequest;
import com.unfurl.foundry.substrate.ports.ToolCallResult;
import com.unfurl.foundry.substrate.ports.ToolCallScope;
import com.unfurl.foundry.substrate.ports.ToolCallWait;
import com.unfurl.foundry.substrate.ports.ToolExecutor;
import com.unfurl.foundry.substrate.terminal.AgentTerminalStatus;
import com.unfurl.substrate.policy.ExecutionContext;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Adapter: an {@link AgentDelegate} as a {@link ToolExecutor}, so a supervisor delegates to a worker agent through its
 * ordinary, governed tool loop (substrate LLD, Configurator and Console additions).
 *
 * <p>Each call is an activation whose identity is the engine's own tool-attempt identity,
 * {@code <agentRunId>/<phaseId>/<toolCallId>} from {@link ToolCallScope}, never the provider's correlation id, which a
 * model may repeat within a phase. The worker runs as the child run {@code child-<base64url sha256(tenantKey "\n"
 * activationId)>}, so a continuation or recovery of the same call reattaches to the same child. Before any start it
 * enforces the supervisor's {@link DelegationPolicy#maxDepth()} and takes the child run over through the host's
 * {@link ActivationFencing}; only the new fence's holder may then start or continue it.
 *
 * <p>A worker that stops to wait (for a user, a tool approval or its own worker) has not finished: the call returns
 * {@link ToolCallResult#waiting(ToolCallWait)} with a {@code WORKER} wait naming the child run, and the engine suspends
 * the supervisor's phase on it (substrate LLD, <em>Worker waits</em>). Calling again for the same tool attempt, once the
 * worker has finished, reattaches to the same child and returns its outcome.
 *
 * <p>One instance serves one supervisor (its agent id names the events) and one worker.
 */
public final class DelegatingAgentTool implements ToolExecutor {
    /** Execution-context metadata key holding the current delegation depth ({@link DelegationPolicy#DEPTH_KEY}). */
    public static final String DEPTH_KEY = DelegationPolicy.DEPTH_KEY;

    private final String supervisorAgentId;
    private final AgentToolRef worker;
    private final DelegationPolicy policy;
    private final AgentDelegate delegate;
    private final ActivationFencing fencing;
    private final AgentEventSink events;

    /** Worker terminal statuses that mean the worker has not finished but waits. */
    private static final Set<AgentTerminalStatus> WAITING = Set.of(AgentTerminalStatus.WAITING_FOR_USER,
            AgentTerminalStatus.WAITING_FOR_APPROVAL, AgentTerminalStatus.WAITING_FOR_WORKER);

    /** Constructor: binds one supervisor's agent tool to its worker, delegation bound, delegate, fencing and events. */
    public DelegatingAgentTool(String supervisorAgentId, AgentToolRef worker, DelegationPolicy policy,
                               AgentDelegate delegate, ActivationFencing fencing, AgentEventSink events) {
        if (supervisorAgentId == null || supervisorAgentId.isBlank()) {
            throw new IllegalArgumentException("supervisorAgentId is required");
        }
        this.supervisorAgentId = supervisorAgentId;
        this.worker = Objects.requireNonNull(worker, "worker is required");
        this.policy = Objects.requireNonNull(policy, "delegation policy is required");
        this.delegate = Objects.requireNonNull(delegate, "delegate is required");
        this.fencing = Objects.requireNonNull(fencing, "activation fencing is required");
        this.events = Objects.requireNonNull(events, "event sink is required");
    }

    /**
     * Template Method: scope → depth → takeover → delegate, refusing at the first step that fails, with nothing started
     * by a refused call. The tool arguments are the worker's complete input.
     */
    @Override
    public ToolCallResult execute(ToolCallRequest request, ExecutionContext context) {
        Objects.requireNonNull(request, "tool request is required");
        ExecutionContext caller = context == null ? ExecutionContext.empty() : context;
        ToolCallScope scope;
        try {
            scope = ToolCallScope.from(request.metadata());
        } catch (IllegalArgumentException missing) {
            return refused("TOOL_CALL_SCOPE_MISSING", FailureCategory.VALIDATION,
                    "Agent tool call has no engine tool-call scope");
        }
        int depth = depth(caller);
        if (depth + 1 > policy.maxDepth()) {
            return refused("DELEGATION_DEPTH_EXCEEDED", FailureCategory.BUSINESS_RULE,
                    "Delegation would exceed the supervisor's maximum depth of " + policy.maxDepth());
        }
        String activationId = activationId(scope);
        String childRunId = childRunId(scope.tenantId(), activationId);
        Optional<ActivationFence> current = fencing.fence(scope.tenantId(), childRunId);
        ActivationFence next = ActivationFence.next(current, activationId);
        if (!fencing.takeOver(scope.tenantId(), childRunId, current, next)) {
            return refused("ACTIVATION_FENCED", FailureCategory.BUSINESS_RULE,
                    "The activation was taken over by another holder");
        }

        Map<String, Object> childMetadata = new LinkedHashMap<>(caller.metadata());
        childMetadata.put(DEPTH_KEY, depth + 1);
        ExecutionContext delegated = new ExecutionContext(caller.tenantId(), caller.userId(), caller.roles(),
                caller.permissions(), caller.correlationId(), caller.requestId(), caller.traceContext(), childMetadata);
        Map<String, Object> identity = Map.of("workerRef", worker.agentRef(), "childRunId", childRunId,
                "activationId", activationId);
        publish(scope, caller, AgentEventType.DELEGATION_STARTED, identity);
        AgentDelegationResult result = delegate.invoke(new AgentDelegationRequest(worker.agentRef(),
                "Agent tool call " + worker.toolRef(), Map.of(), null, null, null, caller.permissions(), null,
                Map.of("activationId", activationId), request.arguments(), activationId, childRunId, next), delegated);
        boolean waits = result.success() && WAITING.contains(result.terminal().status());
        Map<String, Object> completed = new LinkedHashMap<>(identity);
        completed.put("outcome", waits ? "WAITING" : result.success() ? "SUCCEEDED" : "FAILED");
        if (waits) completed.put("workerStatus", result.terminal().status().name());
        if (!result.success()) completed.put("failureCode", result.failure().code());
        publish(scope, caller, AgentEventType.DELEGATION_COMPLETED, completed);
        if (waits) {
            Map<String, Object> details = new LinkedHashMap<>(identity);
            details.put("workerStatus", result.terminal().status().name());
            return ToolCallResult.waiting(new ToolCallWait(ToolCallWait.WORKER, childRunId, details)).withMetadata(identity);
        }
        return result.success()
                ? ToolCallResult.success(result.terminal().output()).withMetadata(identity)
                : ToolCallResult.failure(result.failure()).withMetadata(identity);
    }

    /** The activation id of one tool attempt: {@code <agentRunId>/<phaseId>/<toolCallId>}. */
    public static String activationId(ToolCallScope scope) {
        return scope.agentRunId() + "/" + scope.phaseId() + "/" + scope.toolCallId();
    }

    /**
     * The child run id of an activation: {@code child-} plus the unpadded base64url SHA-256 of
     * {@code tenantKey + "\n" + activationId}; the tenant key of a tenantless run is {@code ""}.
     */
    public static String childRunId(String tenantId, String activationId) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(
                    (ActivationFencing.tenantKey(tenantId) + "\n" + activationId).getBytes(StandardCharsets.UTF_8));
            return "child-" + Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 is unavailable", unavailable);
        }
    }

    /** Parser: the caller's delegation depth ({@link DelegationPolicy#depth}). */
    private static int depth(ExecutionContext context) {
        return DelegationPolicy.depth(context.metadata());
    }

    /** Factory: a structured refusal made before any takeover or start. */
    private ToolCallResult refused(String code, FailureCategory category, String message) {
        return ToolCallResult.failure(new StructuredFailure(code, category, false, null, message, Map.of(), Map.of(),
                Map.of("workerRef", worker.agentRef())));
    }

    /** Publisher: a metadata-only delegation event on the supervisor's run and phase. */
    private void publish(ToolCallScope scope, ExecutionContext context, AgentEventType type, Map<String, Object> payload) {
        events.publish(new AgentEvent(UUID.randomUUID().toString(), Instant.now(), supervisorAgentId,
                scope.agentRunId(), scope.phaseId(), scope.tenantId(), context.userId(), context.correlationId(),
                null, type, payload), context);
    }
}
