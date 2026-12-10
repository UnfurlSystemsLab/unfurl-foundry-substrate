package com.unfurl.foundry.substrate.delegation;

import com.unfurl.foundry.substrate.agent.BudgetPolicy;
import java.util.List;
import java.util.Map;

/**
 * Value Object: least-authority child-agent invocation with explicit projected context.
 *
 * <p>The child's input is the projection {@code {objective, context, sources, expectedOutputSchemaRef}} unless
 * {@code input} is present, in which case {@code input} is the child's complete input (an agent tool's arguments,
 * which are the worker's own input). {@code activationRef}, {@code childRunId} and {@code fence} are all present or
 * all absent: present, the child runs under that exact run id and fence (an activation the host has taken over), so a
 * repeated delegation reattaches to the same child instead of starting a second one.
 */
public record AgentDelegationRequest(
        String agentRef,
        String objective,
        Map<String, Object> contextProjection,
        List<String> sourceRefs,
        String expectedOutputSchemaRef,
        BudgetPolicy budgetEnvelope,
        List<String> permissionScope,
        List<String> toolScope,
        Map<String, Object> metadata,
        Map<String, Object> input,
        String activationRef,
        String childRunId,
        ActivationFence fence
) {
    /** Compatibility constructor: an unfenced delegation over the objective projection. */
    public AgentDelegationRequest(String agentRef, String objective, Map<String, Object> contextProjection,
                                  List<String> sourceRefs, String expectedOutputSchemaRef,
                                  BudgetPolicy budgetEnvelope, List<String> permissionScope,
                                  List<String> toolScope, Map<String, Object> metadata) {
        this(agentRef, objective, contextProjection, sourceRefs, expectedOutputSchemaRef, budgetEnvelope,
                permissionScope, toolScope, metadata, null, null, null, null);
    }

    /** Compatibility constructor: preserves pre-tool-scope callers by inheriting declared child tools. */
    public AgentDelegationRequest(String agentRef, String objective, Map<String, Object> contextProjection,
                                  List<String> sourceRefs, String expectedOutputSchemaRef,
                                  BudgetPolicy budgetEnvelope, List<String> permissionScope,
                                  Map<String, Object> metadata) {
        this(agentRef, objective, contextProjection, sourceRefs, expectedOutputSchemaRef,
                budgetEnvelope, permissionScope, null, metadata);
    }

    /** Canonical constructor: requires a pinned reference and freezes all boundary values. */
    public AgentDelegationRequest {
        if (agentRef == null || !agentRef.matches("[^@\\s]+@[^@\\s]+")) {
            throw new IllegalArgumentException("agentRef must be pinned as id@version");
        }
        if (objective == null || objective.isBlank()) throw new IllegalArgumentException("objective is required");
        contextProjection = contextProjection == null ? Map.of() : Map.copyOf(contextProjection);
        sourceRefs = sourceRefs == null ? List.of() : List.copyOf(sourceRefs);
        budgetEnvelope = budgetEnvelope == null ? BudgetPolicy.none() : budgetEnvelope;
        permissionScope = permissionScope == null ? List.of() : List.copyOf(permissionScope);
        toolScope = toolScope == null ? null : List.copyOf(toolScope);
        metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
        input = input == null ? null : Map.copyOf(input);
        boolean anyActivation = activationRef != null || childRunId != null || fence != null;
        boolean allActivation = activationRef != null && childRunId != null && fence != null;
        if (anyActivation && !allActivation) {
            throw new IllegalArgumentException("activationRef, childRunId and fence are all present or all absent");
        }
        if (allActivation) {
            if (activationRef.isBlank() || childRunId.isBlank()) {
                throw new IllegalArgumentException("activationRef and childRunId must not be blank");
            }
            if (!fence.activationRef().equals(activationRef)) {
                throw new IllegalArgumentException("fence belongs to a different activation");
            }
        }
    }

    /** Query: whether this delegation runs a host-taken-over activation under an exact child run id and fence. */
    public boolean isActivation() { return childRunId != null; }

    /** Query: whether the child's input is given directly rather than projected from the objective. */
    public boolean hasDirectInput() { return input != null; }

    /** Query: distinguishes an explicit empty tool scope from compatibility inheritance. */
    public boolean hasExplicitToolScope() { return toolScope != null; }
}
