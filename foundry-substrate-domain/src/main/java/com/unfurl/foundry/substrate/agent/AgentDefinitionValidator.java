package com.unfurl.foundry.substrate.agent;

import com.unfurl.substrate.domain.EdgeDefinition;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Structural validator for {@link AgentDefinition}, mirroring the substrate
 * WorkflowDefinitionValidator: unique phase ids, valid edge/dependency endpoints, and
 * no dependency cycles (conditional edges may still route on data).
 */
public final class AgentDefinitionValidator {
    private static final Pattern PHASE_ID = Pattern.compile("^[a-zA-Z_][a-zA-Z0-9_-]*$");

/**
 * Performs the validate operation for this component, translating validated inputs into the domain result expected by callers.
 */
    public void validate(AgentDefinition agent) {
        List<String> errors = new ArrayList<>();
        Map<String, AgentPhase> phasesById = new HashMap<>();
        for (AgentPhase phase : agent.phases()) {
            if (phase.id() == null || !PHASE_ID.matcher(phase.id()).matches()) {
                errors.add("Invalid phase id: " + phase.id());
                continue;
            }
            if (phasesById.put(phase.id(), phase) != null) {
                errors.add("Duplicate phase id: " + phase.id());
            }
        }

        if (agent.phases().isEmpty()) {
            errors.add("Agent '" + agent.id() + "' must declare at least one phase");
        }

        validateDependencies(agent, phasesById.keySet(), errors);
        validateEdges(agent, phasesById.keySet(), errors);
        validateReferences(agent, errors);
        validateAgentTools(agent, errors);
        validateInputPolicies(agent, errors);
        validateNoCycles(agent, phasesById.keySet(), errors);

        if (!errors.isEmpty()) {
            throw new IllegalArgumentException("Invalid agent definition: " + String.join("; ", errors));
        }
    }

/**
 * Performs the validateReferences operation for this component, translating validated inputs into the domain result expected by callers.
 */
    private void validateReferences(AgentDefinition agent, List<String> errors) {
        Set<String> declaredTools = Set.copyOf(agent.toolRefs());
        Set<String> declaredModels = declaredSet(agent.metadata().get("modelRefs"));
        Set<String> declaredPrompts = declaredSet(agent.metadata().get("promptTemplateRefs"));

        if (agent.defaultModelRef() != null && !declaredModels.isEmpty() && !declaredModels.contains(agent.defaultModelRef())) {
            errors.add("defaultModelRef references unknown model '" + agent.defaultModelRef() + "'");
        }

        for (AgentPhase phase : agent.phases()) {
            if (phase.modelRef() != null && !declaredModels.isEmpty() && !declaredModels.contains(phase.modelRef())) {
                errors.add("Phase '" + phase.id() + "' references unknown model '" + phase.modelRef() + "'");
            }
            if (phase.promptTemplateRef() != null && !declaredPrompts.isEmpty()
                    && !declaredPrompts.contains(phase.promptTemplateRef())) {
                errors.add("Phase '" + phase.id() + "' references unknown prompt template '" + phase.promptTemplateRef() + "'");
            }
            for (String toolRef : phase.allowedToolRefs()) {
                if (!declaredTools.isEmpty() && !declaredTools.contains(toolRef)) {
                    errors.add("Phase '" + phase.id() + "' allows unknown tool '" + toolRef + "'");
                }
            }
        }
    }

/**
 * Agent-tool rules (substrate LLD, Configurator and Console additions): every {@code agent:} reference is exactly
 * pinned ({@code AGENT_TOOL_REF_INVALID}), never names the agent itself ({@code AGENT_TOOL_SELF_REFERENCE}), and an
 * agent with any agent tool declares a {@link DelegationPolicy} ({@code DELEGATION_POLICY_REQUIRED}). Whether the
 * referenced worker exists is the host's check against its definition store; it is not knowable here.
 */
    private void validateAgentTools(AgentDefinition agent, List<String> errors) {
        List<String> declared = AgentToolRef.declaredIn(agent);
        boolean anyValid = false;
        for (String toolRef : declared) {
            var parsed = AgentToolRef.tryParse(toolRef);
            if (parsed.isEmpty()) {
                errors.add("AGENT_TOOL_REF_INVALID: agent tool '" + toolRef + "' must be pinned as agent:<id>@<version>");
                continue;
            }
            anyValid = true;
            if (parsed.get().agentRef().equals(agent.agentRef())) {
                errors.add("AGENT_TOOL_SELF_REFERENCE: agent '" + agent.agentRef() + "' cannot be its own agent tool");
            }
        }
        if (anyValid && agent.delegationPolicy() == null) {
            errors.add("DELEGATION_POLICY_REQUIRED: agent '" + agent.agentRef()
                    + "' declares agent tools and must declare delegationPolicy");
        }
    }

/**
 * Input-policy reference rules: references are non-blank and unique ({@code INPUT_POLICY_REF_INVALID}); order is
 * meaningful (policies apply in declaration order), so a repeat would apply one policy twice.
 */
    private void validateInputPolicies(AgentDefinition agent, List<String> errors) {
        Set<String> seen = new HashSet<>();
        for (String policyRef : agent.inputPolicyRefs()) {
            if (policyRef == null || policyRef.isBlank()) {
                errors.add("INPUT_POLICY_REF_INVALID: input policy references must not be blank");
            } else if (!seen.add(policyRef)) {
                errors.add("INPUT_POLICY_REF_INVALID: input policy '" + policyRef + "' is listed more than once");
            }
        }
    }

/**
 * Implements the declaredSet helper for this component, preserving the surrounding input, output, and edge-case contract.
 */
    private Set<String> declaredSet(Object value) {
        if (value instanceof Iterable<?> iterable) {
            Set<String> values = new HashSet<>();
            for (Object item : iterable) {
                if (item != null) {
                    values.add(String.valueOf(item));
                }
            }
            return values;
        }
        return Set.of();
    }

/**
 * Performs the validateDependencies operation for this component, translating validated inputs into the domain result expected by callers.
 */
    private void validateDependencies(AgentDefinition agent, Set<String> phaseIds, List<String> errors) {
        for (AgentPhase phase : agent.phases()) {
            for (String dependency : phase.dependencies()) {
                if (!phaseIds.contains(dependency)) {
                    errors.add("Phase '" + phase.id() + "' depends on unknown phase '" + dependency + "'");
                }
            }
        }
    }

/**
 * Performs the validateEdges operation for this component, translating validated inputs into the domain result expected by callers.
 */
    private void validateEdges(AgentDefinition agent, Set<String> phaseIds, List<String> errors) {
        for (EdgeDefinition edge : agent.edges()) {
            if (!phaseIds.contains(edge.from())) {
                errors.add("Edge references unknown from phase '" + edge.from() + "'");
            }
            if (!phaseIds.contains(edge.to())) {
                errors.add("Edge references unknown to phase '" + edge.to() + "'");
            }
        }
    }

/**
 * Performs the validateNoCycles operation for this component, translating validated inputs into the domain result expected by callers.
 */
    private void validateNoCycles(AgentDefinition agent, Set<String> phaseIds, List<String> errors) {
        Map<String, Integer> inDegree = phaseIds.stream().collect(Collectors.toMap(id -> id, id -> 0));
        Map<String, List<String>> adjacency = phaseIds.stream().collect(Collectors.toMap(id -> id, id -> new ArrayList<>()));
        for (AgentPhase phase : agent.phases()) {
            for (String dependency : phase.dependencies()) {
                addGraphEdge(dependency, phase.id(), phaseIds, adjacency, inDegree);
            }
        }
        for (EdgeDefinition edge : agent.edges()) {
            addGraphEdge(edge.from(), edge.to(), phaseIds, adjacency, inDegree);
        }

        ArrayDeque<String> ready = new ArrayDeque<>();
        inDegree.forEach((id, degree) -> {
            if (degree == 0) {
                ready.add(id);
            }
        });

        Set<String> processed = new HashSet<>();
        while (!ready.isEmpty()) {
            String phaseId = ready.removeFirst();
            processed.add(phaseId);
            for (String downstream : adjacency.getOrDefault(phaseId, List.of())) {
                int next = inDegree.computeIfPresent(downstream, (id, value) -> value - 1);
                if (next == 0) {
                    ready.add(downstream);
                }
            }
        }

        if (processed.size() != phaseIds.size()) {
            errors.add("Agent contains a phase dependency/edge cycle");
        }
    }

/**
 * Implements the addGraphEdge helper for this component, preserving the surrounding input, output, and edge-case contract.
 */
    private void addGraphEdge(String from, String to, Set<String> phaseIds, Map<String, List<String>> adjacency,
                              Map<String, Integer> inDegree) {
        if (!phaseIds.contains(from) || !phaseIds.contains(to)) {
            return;
        }
        adjacency.get(from).add(to);
        inDegree.computeIfPresent(to, (id, value) -> value + 1);
    }
}
