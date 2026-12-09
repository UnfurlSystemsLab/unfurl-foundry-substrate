package com.unfurl.foundry.substrate.agent;

import com.unfurl.substrate.domain.EdgeDefinition;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static com.unfurl.foundry.substrate.agent.AgentDefinitionIssue.pointer;

/**
 * Structural validator for {@link AgentDefinition}, mirroring the substrate WorkflowDefinitionValidator: unique phase ids,
 * valid edge and dependency endpoints, declared references, the agent-tool and input-policy rules, and no dependency
 * cycles (conditional edges may still route on data).
 *
 * <p>Notification pattern (LLD, <em>Validation issues</em>): {@link #issues} collects every finding as an
 * {@link AgentDefinitionIssue} with a stable code and the JSON Pointer of the element it concerns, in a fixed order;
 * {@link #validate} is the throwing form every runtime uses. Whether references resolve is the host's check, not this
 * one's.</p>
 */
public final class AgentDefinitionValidator {
    private static final Pattern PHASE_ID = Pattern.compile("^[a-zA-Z_][a-zA-Z0-9_-]*$");

    /**
     * Refuses an invalid definition.
     *
     * @throws IllegalArgumentException {@code "Invalid agent definition: "} followed by every issue as {@code <code>: <message>},
     *                                  joined by {@code "; "}, when {@link #issues} finds any
     */
    public void validate(AgentDefinition agent) {
        List<AgentDefinitionIssue> issues = issues(agent);
        if (!issues.isEmpty()) {
            throw new IllegalArgumentException("Invalid agent definition: "
                    + issues.stream().map(AgentDefinitionIssue::describe).collect(Collectors.joining("; ")));
        }
    }

    /**
     * Every issue of the definition, never throwing: phase ids, dependencies, edges, references, agent tools, input policies
     * and cycles, in that order. An empty list means the definition is structurally valid.
     */
    public List<AgentDefinitionIssue> issues(AgentDefinition agent) {
        List<AgentDefinitionIssue> issues = new ArrayList<>();
        Map<String, AgentPhase> phasesById = new HashMap<>();
        for (int index = 0; index < agent.phases().size(); index++) {
            AgentPhase phase = agent.phases().get(index);
            if (phase.id() == null || !PHASE_ID.matcher(phase.id()).matches()) {
                issues.add(new AgentDefinitionIssue("PHASE_ID_INVALID", pointer("phases", index, "id"), "Invalid phase id: " + phase.id()));
                continue;
            }
            if (phasesById.put(phase.id(), phase) != null) {
                issues.add(new AgentDefinitionIssue("PHASE_ID_DUPLICATE", pointer("phases", index, "id"), "Duplicate phase id: " + phase.id()));
            }
        }

        if (agent.phases().isEmpty()) {
            issues.add(new AgentDefinitionIssue("PHASES_REQUIRED", pointer("phases"),
                    "Agent '" + agent.id() + "' must declare at least one phase"));
        }

        validateDependencies(agent, phasesById.keySet(), issues);
        validateEdges(agent, phasesById.keySet(), issues);
        validateReferences(agent, issues);
        validateAgentTools(agent, issues);
        validateInputPolicies(agent, issues);
        validateNoCycles(agent, phasesById.keySet(), issues);
        return List.copyOf(issues);
    }

    /**
     * Declared-reference rules: when the definition declares its models ({@code metadata.modelRefs}), prompt templates
     * ({@code metadata.promptTemplateRefs}) or tools ({@code toolRefs}), each use must be one of the declared values. An
     * undeclared list means no restriction here; resolution is the host's check.
     */
    private void validateReferences(AgentDefinition agent, List<AgentDefinitionIssue> issues) {
        Set<String> declaredTools = Set.copyOf(agent.toolRefs());
        Set<String> declaredModels = declaredSet(agent.metadata().get("modelRefs"));
        Set<String> declaredPrompts = declaredSet(agent.metadata().get("promptTemplateRefs"));

        if (agent.defaultModelRef() != null && !declaredModels.isEmpty() && !declaredModels.contains(agent.defaultModelRef())) {
            issues.add(new AgentDefinitionIssue("MODEL_REF_UNDECLARED", pointer("defaultModelRef"),
                    "defaultModelRef references unknown model '" + agent.defaultModelRef() + "'"));
        }

        for (int index = 0; index < agent.phases().size(); index++) {
            AgentPhase phase = agent.phases().get(index);
            if (phase.modelRef() != null && !declaredModels.isEmpty() && !declaredModels.contains(phase.modelRef())) {
                issues.add(new AgentDefinitionIssue("MODEL_REF_UNDECLARED", pointer("phases", index, "modelRef"),
                        "Phase '" + phase.id() + "' references unknown model '" + phase.modelRef() + "'"));
            }
            if (phase.promptTemplateRef() != null && !declaredPrompts.isEmpty()
                    && !declaredPrompts.contains(phase.promptTemplateRef())) {
                issues.add(new AgentDefinitionIssue("PROMPT_TEMPLATE_REF_UNDECLARED", pointer("phases", index, "promptTemplateRef"),
                        "Phase '" + phase.id() + "' references unknown prompt template '" + phase.promptTemplateRef() + "'"));
            }
            for (int tool = 0; tool < phase.allowedToolRefs().size(); tool++) {
                String toolRef = phase.allowedToolRefs().get(tool);
                if (!declaredTools.isEmpty() && !declaredTools.contains(toolRef)) {
                    issues.add(new AgentDefinitionIssue("TOOL_REF_UNDECLARED", pointer("phases", index, "allowedToolRefs", tool),
                            "Phase '" + phase.id() + "' allows unknown tool '" + toolRef + "'"));
                }
            }
        }
    }

    /**
     * Agent-tool rules (substrate LLD, Configurator and Console additions): every {@code agent:} reference is exactly
     * pinned ({@code AGENT_TOOL_REF_INVALID}), never names the agent itself ({@code AGENT_TOOL_SELF_REFERENCE}), and an
     * agent with any agent tool declares a {@link DelegationPolicy} ({@code DELEGATION_POLICY_REQUIRED}). Each distinct
     * reference is reported once, at its first declaration ({@link #agentToolLocations}). Whether the referenced worker
     * exists is the host's check against its definition store; it is not knowable here.
     */
    private void validateAgentTools(AgentDefinition agent, List<AgentDefinitionIssue> issues) {
        Map<String, String> declared = agentToolLocations(agent);
        boolean anyValid = false;
        for (Map.Entry<String, String> entry : declared.entrySet()) {
            String toolRef = entry.getKey();
            var parsed = AgentToolRef.tryParse(toolRef);
            if (parsed.isEmpty()) {
                issues.add(new AgentDefinitionIssue("AGENT_TOOL_REF_INVALID", entry.getValue(),
                        "agent tool '" + toolRef + "' must be pinned as agent:<id>@<version>"));
                continue;
            }
            anyValid = true;
            if (parsed.get().agentRef().equals(agent.agentRef())) {
                issues.add(new AgentDefinitionIssue("AGENT_TOOL_SELF_REFERENCE", entry.getValue(),
                        "agent '" + agent.agentRef() + "' cannot be its own agent tool"));
            }
        }
        if (anyValid && agent.delegationPolicy() == null) {
            issues.add(new AgentDefinitionIssue("DELEGATION_POLICY_REQUIRED", pointer("delegationPolicy"),
                    "agent '" + agent.agentRef() + "' declares agent tools and must declare delegationPolicy"));
        }
    }

    /**
     * The first declaration of each distinct agent-tool reference, in {@link AgentToolRef#declaredIn} order ({@code toolRefs},
     * then each phase's {@code allowedToolRefs}), mapped to its JSON Pointer.
     */
    private static Map<String, String> agentToolLocations(AgentDefinition agent) {
        Map<String, String> locations = new LinkedHashMap<>();
        for (int index = 0; index < agent.toolRefs().size(); index++) {
            String toolRef = agent.toolRefs().get(index);
            if (AgentToolRef.isAgentTool(toolRef)) locations.putIfAbsent(toolRef, pointer("toolRefs", index));
        }
        for (int phase = 0; phase < agent.phases().size(); phase++) {
            List<String> allowed = agent.phases().get(phase).allowedToolRefs();
            for (int index = 0; index < allowed.size(); index++) {
                String toolRef = allowed.get(index);
                if (AgentToolRef.isAgentTool(toolRef)) locations.putIfAbsent(toolRef, pointer("phases", phase, "allowedToolRefs", index));
            }
        }
        return locations;
    }

    /**
     * Input-policy reference rules: references are non-blank and unique ({@code INPUT_POLICY_REF_INVALID}); order is
     * meaningful (policies apply in declaration order), so a repeat would apply one policy twice.
     */
    private void validateInputPolicies(AgentDefinition agent, List<AgentDefinitionIssue> issues) {
        Set<String> seen = new HashSet<>();
        for (int index = 0; index < agent.inputPolicyRefs().size(); index++) {
            String policyRef = agent.inputPolicyRefs().get(index);
            if (policyRef == null || policyRef.isBlank()) {
                issues.add(new AgentDefinitionIssue("INPUT_POLICY_REF_INVALID", pointer("inputPolicyRefs", index),
                        "input policy references must not be blank"));
            } else if (!seen.add(policyRef)) {
                issues.add(new AgentDefinitionIssue("INPUT_POLICY_REF_INVALID", pointer("inputPolicyRefs", index),
                        "input policy '" + policyRef + "' is listed more than once"));
            }
        }
    }

    /** Reads a declared reference list from metadata; anything but a list declares nothing. */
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

    /** Dependency rule: every phase dependency names a phase with a valid id. */
    private void validateDependencies(AgentDefinition agent, Set<String> phaseIds, List<AgentDefinitionIssue> issues) {
        for (int index = 0; index < agent.phases().size(); index++) {
            AgentPhase phase = agent.phases().get(index);
            for (int dependency = 0; dependency < phase.dependencies().size(); dependency++) {
                String name = phase.dependencies().get(dependency);
                if (!phaseIds.contains(name)) {
                    issues.add(new AgentDefinitionIssue("PHASE_DEPENDENCY_UNKNOWN", pointer("phases", index, "dependencies", dependency),
                            "Phase '" + phase.id() + "' depends on unknown phase '" + name + "'"));
                }
            }
        }
    }

    /** Edge rule: both ends of every edge name a phase with a valid id. */
    private void validateEdges(AgentDefinition agent, Set<String> phaseIds, List<AgentDefinitionIssue> issues) {
        for (int index = 0; index < agent.edges().size(); index++) {
            EdgeDefinition edge = agent.edges().get(index);
            if (!phaseIds.contains(edge.from())) {
                issues.add(new AgentDefinitionIssue("EDGE_PHASE_UNKNOWN", pointer("edges", index, "from"),
                        "Edge references unknown from phase '" + edge.from() + "'"));
            }
            if (!phaseIds.contains(edge.to())) {
                issues.add(new AgentDefinitionIssue("EDGE_PHASE_UNKNOWN", pointer("edges", index, "to"),
                        "Edge references unknown to phase '" + edge.to() + "'"));
            }
        }
    }

    /**
     * Acyclicity rule (Kahn's algorithm over dependencies and edges between known phases): a phase that never becomes ready
     * lies on a cycle, reported once for the whole phase graph.
     */
    private void validateNoCycles(AgentDefinition agent, Set<String> phaseIds, List<AgentDefinitionIssue> issues) {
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
            issues.add(new AgentDefinitionIssue("PHASE_CYCLE", pointer("phases"), "Agent contains a phase dependency/edge cycle"));
        }
    }

    /** Graph helper: records one edge between two known phases; edges touching an unknown phase are reported elsewhere. */
    private void addGraphEdge(String from, String to, Set<String> phaseIds, Map<String, List<String>> adjacency,
                              Map<String, Integer> inDegree) {
        if (!phaseIds.contains(from) || !phaseIds.contains(to)) {
            return;
        }
        adjacency.get(from).add(to);
        inDegree.computeIfPresent(to, (id, value) -> value + 1);
    }
}
