package com.unfurl.foundry.substrate.agent;

import com.unfurl.substrate.domain.EdgeDefinition;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Specification tests of {@link AgentDefinitionValidator#issues} (LLD, <em>Validation issues</em>): every row of the LLD's
 * table is reported with its code and JSON Pointer path, in the fixed order, and {@link AgentDefinitionValidator#validate}
 * refuses exactly the same findings.
 */
class AgentDefinitionIssuesTest {
    private final AgentDefinitionValidator validator = new AgentDefinitionValidator();

    @Test
    void aValidDefinitionHasNoIssues() {
        AgentDefinition agent = agent(List.of(phase("plan", List.of()), phase("act", List.of("plan"))), List.of(), List.of("search"),
                Map.of(), List.of(), null);

        assertThat(validator.issues(agent)).isEmpty();
        validator.validate(agent);
    }

    @Test
    void reportsPhaseIdsDependenciesAndEdgesAtTheirIndices() {
        AgentDefinition agent = agent(List.of(phase("plan", List.of()), phase("plan", List.of()), phase("bad id", List.of()),
                        phase("act", List.of("plan", "missing"))),
                List.of(new EdgeDefinition("plan", "nowhere", null), new EdgeDefinition("ghost", "act", null)),
                List.of(), Map.of(), List.of(), null);

        assertThat(validator.issues(agent)).extracting(AgentDefinitionIssue::code, AgentDefinitionIssue::path).containsExactly(
                org.assertj.core.groups.Tuple.tuple("PHASE_ID_DUPLICATE", "/phases/1/id"),
                org.assertj.core.groups.Tuple.tuple("PHASE_ID_INVALID", "/phases/2/id"),
                org.assertj.core.groups.Tuple.tuple("PHASE_DEPENDENCY_UNKNOWN", "/phases/3/dependencies/1"),
                org.assertj.core.groups.Tuple.tuple("EDGE_PHASE_UNKNOWN", "/edges/0/to"),
                org.assertj.core.groups.Tuple.tuple("EDGE_PHASE_UNKNOWN", "/edges/1/from"));
    }

    @Test
    void reportsAnAgentWithoutPhasesAndACycle() {
        assertThat(validator.issues(agent(List.of(), List.of(), List.of(), Map.of(), List.of(), null)))
                .extracting(AgentDefinitionIssue::code, AgentDefinitionIssue::path)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("PHASES_REQUIRED", "/phases"));

        AgentDefinition cyclic = agent(List.of(phase("a", List.of("b")), phase("b", List.of())),
                List.of(new EdgeDefinition("a", "b", null)), List.of(), Map.of(), List.of(), null);
        assertThat(validator.issues(cyclic)).extracting(AgentDefinitionIssue::code, AgentDefinitionIssue::path)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("PHASE_CYCLE", "/phases"));
    }

    @Test
    void reportsUndeclaredModelsPromptsAndTools() {
        AgentPhase phase = new AgentPhase("plan", "other-prompt", "other-model", List.of("search", "write"), null, Map.of(),
                Map.of(), List.of(), 2);
        AgentDefinition agent = new AgentDefinition("agent", "1", Map.of("modelRefs", List.of("model"), "promptTemplateRefs",
                List.of("prompt")), List.of(phase), List.of(), Map.of(), "absent-model", List.of("search"));

        assertThat(validator.issues(agent)).extracting(AgentDefinitionIssue::code, AgentDefinitionIssue::path).containsExactly(
                org.assertj.core.groups.Tuple.tuple("MODEL_REF_UNDECLARED", "/defaultModelRef"),
                org.assertj.core.groups.Tuple.tuple("MODEL_REF_UNDECLARED", "/phases/0/modelRef"),
                org.assertj.core.groups.Tuple.tuple("PROMPT_TEMPLATE_REF_UNDECLARED", "/phases/0/promptTemplateRef"),
                org.assertj.core.groups.Tuple.tuple("TOOL_REF_UNDECLARED", "/phases/0/allowedToolRefs/1"));
    }

    @Test
    void reportsAgentToolsOnceAtTheirFirstDeclaration() {
        AgentPhase phase = new AgentPhase("plan", null, null, List.of("agent:worker", "agent:agent@1", "agent:other@2"), null,
                Map.of(), Map.of(), List.of(), 2);
        AgentDefinition agent = agent(List.of(phase), List.of(), List.of("agent:worker", "agent:other@2", "agent:agent@1"),
                Map.of(), List.of(), null);

        assertThat(validator.issues(agent)).extracting(AgentDefinitionIssue::code, AgentDefinitionIssue::path).containsExactly(
                org.assertj.core.groups.Tuple.tuple("AGENT_TOOL_REF_INVALID", "/toolRefs/0"),
                org.assertj.core.groups.Tuple.tuple("AGENT_TOOL_SELF_REFERENCE", "/toolRefs/2"),
                org.assertj.core.groups.Tuple.tuple("DELEGATION_POLICY_REQUIRED", "/delegationPolicy"));

        AgentPhase onlyInPhase = new AgentPhase("plan", null, null, List.of("search", "agent:bad"), null, Map.of(), Map.of(), List.of(), 2);
        assertThat(validator.issues(agent(List.of(onlyInPhase), List.of(), List.of(), Map.of(), List.of(), null)))
                .extracting(AgentDefinitionIssue::code, AgentDefinitionIssue::path)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("AGENT_TOOL_REF_INVALID", "/phases/0/allowedToolRefs/1"));
    }

    @Test
    void reportsBlankAndRepeatedInputPolicies() {
        AgentDefinition agent = agent(List.of(phase("plan", List.of())), List.of(), List.of(), Map.of(),
                java.util.Arrays.asList("pii", " ", "pii"), null);

        assertThat(validator.issues(agent)).extracting(AgentDefinitionIssue::code, AgentDefinitionIssue::path).containsExactly(
                org.assertj.core.groups.Tuple.tuple("INPUT_POLICY_REF_INVALID", "/inputPolicyRefs/1"),
                org.assertj.core.groups.Tuple.tuple("INPUT_POLICY_REF_INVALID", "/inputPolicyRefs/2"));
    }

    @Test
    void validateRefusesTheSameIssuesEachWithItsCode() {
        AgentDefinition agent = agent(List.of(phase("plan", List.of()), phase("plan", List.of())), List.of(),
                List.of("agent:worker"), Map.of(), List.of(), null);

        assertThatThrownBy(() -> validator.validate(agent))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Invalid agent definition: PHASE_ID_DUPLICATE: Duplicate phase id: plan; "
                        + "AGENT_TOOL_REF_INVALID: agent tool 'agent:worker' must be pinned as agent:<id>@<version>");
    }

    @Test
    void pointersEscapeTheirSegments() {
        assertThat(AgentDefinitionIssue.pointer()).isEmpty();
        assertThat(AgentDefinitionIssue.pointer("metadata", "a/b~c", 3)).isEqualTo("/metadata/a~1b~0c/3");
        assertThatThrownBy(() -> new AgentDefinitionIssue("bad", "/x", "m")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AgentDefinitionIssue("CODE", "x", "m")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AgentDefinitionIssue("CODE", "/x", " ")).isInstanceOf(IllegalArgumentException.class);
    }

    private static AgentPhase phase(String id, List<String> dependencies) {
        return new AgentPhase(id, null, null, List.of(), null, Map.of(), Map.of(), dependencies, 2);
    }

    private static AgentDefinition agent(List<AgentPhase> phases, List<EdgeDefinition> edges, List<String> toolRefs,
                                         Map<String, Object> metadata, List<String> inputPolicyRefs, DelegationPolicy delegation) {
        return new AgentDefinition("agent", "1", metadata, phases, edges, Map.of(), null, toolRefs, BudgetPolicy.none(), List.of(),
                inputPolicyRefs, delegation);
    }
}
