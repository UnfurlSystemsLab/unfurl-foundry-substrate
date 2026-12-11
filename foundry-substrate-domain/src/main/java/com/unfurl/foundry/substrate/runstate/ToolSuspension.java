package com.unfurl.foundry.substrate.runstate;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.unfurl.foundry.substrate.model.ModelToolCall;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Memento: one suspended tool transaction, the exact bounded call and loop position a phase stopped at; it stores
 * execution data and never grants dispatch.
 *
 * <p>A phase suspends on a call for one of two reasons, and exactly one is set:
 * <ul>
 *   <li>an <em>approval</em>: the tool policy requires one before the call is sent ({@code approvalId}, also carried in
 *       the request metadata);</li>
 *   <li>a <em>wait</em> of what the call started (substrate LLD, <em>Worker waits</em>): the call was sent and returned a
 *       waiting result, e.g. a delegated worker that waits ({@code waitKind} {@code WORKER}, {@code waitReference} its
 *       child run id). Its request metadata is the sent request's: the tool-call scope, and the approval id when the
 *       call had been approved before it was sent.</li>
 * </ul>
 * {@code waitKind} and {@code waitReference} are omitted from JSON when null, so a stored approval suspension reads and
 * encodes as before.
 */
public record ToolSuspension(String tenantId, String agentRunId, String phaseId, String toolCallId,
        String approvalId, String providerCallId, String toolName, Map<String, Object> arguments,
        Map<String, Object> requestMetadata, String modelRef, int completedToolIterations, int maxToolIterations,
        List<ModelToolCall> remainingCalls, String responseContent, Instant suspendedAt,
        @JsonInclude(JsonInclude.Include.NON_NULL) String waitKind,
        @JsonInclude(JsonInclude.Include.NON_NULL) String waitReference) {

    private static final Pattern WAIT_KIND = Pattern.compile("[A-Z][A-Z0-9_]*");

    /** Compatibility constructor: an approval suspension, the only kind before waits. */
    public ToolSuspension(String tenantId, String agentRunId, String phaseId, String toolCallId,
            String approvalId, String providerCallId, String toolName, Map<String, Object> arguments,
            Map<String, Object> requestMetadata, String modelRef, int completedToolIterations, int maxToolIterations,
            List<ModelToolCall> remainingCalls, String responseContent, Instant suspendedAt) {
        this(tenantId, agentRunId, phaseId, toolCallId, approvalId, providerCallId, toolName, arguments, requestMetadata,
                modelRef, completedToolIterations, maxToolIterations, remainingCalls, responseContent, suspendedAt, null, null);
    }

    /**
     * Canonical constructor: pins identity, reason and loop position and deeply freezes JSON request/batch payloads.
     * Exactly one of {@code approvalId} and {@code waitKind} is set; a wait needs its reference. The request metadata's
     * scope must match, and an approval suspension's metadata carries its approval id.
     */
    public ToolSuspension {
        if (tenantId != null) required(tenantId, "tenantId");
        required(agentRunId, "agentRunId"); required(phaseId, "phaseId"); required(toolCallId, "toolCallId");
        required(providerCallId, "providerCallId"); required(toolName, "toolName");
        required(modelRef, "modelRef"); Objects.requireNonNull(suspendedAt, "suspendedAt is required");
        if ((approvalId == null) == (waitKind == null))
            throw new IllegalArgumentException("a tool suspension is either an approval or a wait");
        if (approvalId != null) {
            required(approvalId, "approvalId");
            if (waitReference != null) throw new IllegalArgumentException("an approval suspension has no wait reference");
        } else {
            if (!WAIT_KIND.matcher(waitKind).matches())
                throw new IllegalArgumentException("tool suspension wait kind must be an upper-case token");
            required(waitReference, "waitReference");
        }
        if (maxToolIterations < 1 || completedToolIterations < 0 || completedToolIterations >= maxToolIterations)
            throw new IllegalArgumentException("suspended tool iteration bounds are invalid");
        arguments = ExecutionJsonSnapshot.freeze(arguments);
        requestMetadata = ExecutionJsonSnapshot.freeze(requestMetadata);
        if (!Objects.equals(tenantId, requestMetadata.get("tenantId"))
                || !agentRunId.equals(requestMetadata.get("agentRunId")) || !phaseId.equals(requestMetadata.get("phaseId"))
                || !toolCallId.equals(requestMetadata.get("toolCallId"))
                || (approvalId != null && !approvalId.equals(requestMetadata.get("approvalId"))))
            throw new IllegalArgumentException("suspended tool request scope changed");
        if (remainingCalls == null || remainingCalls.isEmpty() || remainingCalls.size() > 256)
            throw new IllegalArgumentException("suspended tool batch must contain 1 to 256 calls");
        remainingCalls = remainingCalls.stream().map(call -> {
            required(call.id(), "providerCallId"); required(call.toolName(), "toolName");
            return new ModelToolCall(call.id(), call.toolName(), ExecutionJsonSnapshot.freeze(call.arguments()));
        }).toList();
        if (!providerCallId.equals(remainingCalls.getFirst().id()) || !toolName.equals(remainingCalls.getFirst().toolName()))
            throw new IllegalArgumentException("suspended tool batch does not begin with pending call");
        responseContent = responseContent == null ? "" : responseContent;
    }

    /** Query (not a JSON property): whether the phase waits for an approval, rather than for what the call started. */
    @JsonIgnore
    public boolean isApproval() {
        return approvalId != null;
    }

    /** Identity guard: disallows empty identifiers rather than inferring provider or tenant state. */
    private static void required(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " is required");
    }
}
