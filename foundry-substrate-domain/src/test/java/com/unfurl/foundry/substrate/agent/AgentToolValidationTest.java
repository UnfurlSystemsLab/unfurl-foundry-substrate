package com.unfurl.foundry.substrate.agent;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Verifies agent-tool references, the delegation bound and input-policy references (substrate slice 8). */
class AgentToolValidationTest {
    private final AgentDefinitionValidator validator = new AgentDefinitionValidator();

    /** A pinned reference parses into its identity and back. */
    @Test
    void parsesPinnedAgentToolReference() {
        AgentToolRef ref = AgentToolRef.parse("agent:billing@1.2.0");
        assertThat(ref.agentId()).isEqualTo("billing");
        assertThat(ref.version()).isEqualTo("1.2.0");
        assertThat(ref.agentRef()).isEqualTo("billing@1.2.0");
        assertThat(ref.toolRef()).isEqualTo("agent:billing@1.2.0");
    }

    /** Anything under the prefix that is not exactly id@version is invalid. */
    @Test
    void refusesUnpinnedOrMalformedReferences() {
        for (String text : List.of("agent:billing", "agent:billing@", "agent:@1", "agent:a@b@c", "agent:a b@1", "search")) {
            assertThatThrownBy(() -> AgentToolRef.parse(text)).hasMessageStartingWith("AGENT_TOOL_REF_INVALID");
            assertThat(AgentToolRef.tryParse(text)).isEmpty();
        }
    }

    /** Agent tools are collected from agent and phase tools, once each, in declaration order. */
    @Test
    void collectsDeclaredAgentToolsInOrder() {
        AgentDefinition agent = agent("sup", List.of("search", "agent:b@1", "agent:a@1"),
                List.of("agent:a@1", "agent:c@1"), new DelegationPolicy(1));
        assertThat(AgentToolRef.declaredIn(agent)).containsExactly("agent:b@1", "agent:a@1", "agent:c@1");
        assertThat(AgentToolRef.of(agent)).extracting(AgentToolRef::agentRef).containsExactly("b@1", "a@1", "c@1");
    }

    /** A valid supervisor with a delegation bound passes. */
    @Test
    void acceptsSupervisorWithDelegationPolicy() {
        assertThatCode(() -> validator.validate(agent("sup", List.of("agent:worker@1"), List.of("agent:worker@1"),
                new DelegationPolicy(2)))).doesNotThrowAnyException();
    }

    /** An unpinned agent tool is AGENT_TOOL_REF_INVALID. */
    @Test
    void refusesUnpinnedAgentTool() {
        assertThatThrownBy(() -> validator.validate(agent("sup", List.of("agent:worker"), List.of(), new DelegationPolicy(1))))
                .hasMessageContaining("AGENT_TOOL_REF_INVALID");
    }

    /** Agent tools without a delegation bound are DELEGATION_POLICY_REQUIRED. */
    @Test
    void requiresDelegationPolicyForAgentTools() {
        assertThatThrownBy(() -> validator.validate(agent("sup", List.of("agent:worker@1"), List.of(), null)))
                .hasMessageContaining("DELEGATION_POLICY_REQUIRED");
    }

    /** An agent naming itself is AGENT_TOOL_SELF_REFERENCE. */
    @Test
    void refusesSelfReference() {
        assertThatThrownBy(() -> validator.validate(agent("sup", List.of("agent:sup@1"), List.of(), new DelegationPolicy(1))))
                .hasMessageContaining("AGENT_TOOL_SELF_REFERENCE");
    }

    /** The delegation bound allows at least one level. */
    @Test
    void delegationDepthMustBePositive() {
        assertThatThrownBy(() -> new DelegationPolicy(0)).isInstanceOf(IllegalArgumentException.class);
    }

    /** Blank and repeated input-policy references are INPUT_POLICY_REF_INVALID; distinct ones pass. */
    @Test
    void validatesInputPolicyReferences() {
        assertThatThrownBy(() -> validator.validate(withPolicies(List.of("pii", "pii"))))
                .hasMessageContaining("INPUT_POLICY_REF_INVALID");
        assertThatThrownBy(() -> validator.validate(withPolicies(List.of(" "))))
                .hasMessageContaining("INPUT_POLICY_REF_INVALID");
        assertThatCode(() -> validator.validate(withPolicies(List.of("pii", "length"))))
                .doesNotThrowAnyException();
    }

    /** Compatibility constructors declare neither input policies nor a delegation bound. */
    @Test
    void compatibilityConstructorsDeclareNeitherAddition() {
        AgentDefinition legacy = new AgentDefinition("a", "1", Map.of(), List.of(phase(List.of())), List.of(),
                Map.of(), "m", List.of());
        assertThat(legacy.inputPolicyRefs()).isEmpty();
        assertThat(legacy.delegationPolicy()).isNull();
    }

    /** Fixture Factory: an agent version 1 with agent-level and phase-level tools and an optional delegation bound. */
    private AgentDefinition agent(String id, List<String> toolRefs, List<String> phaseTools, DelegationPolicy policy) {
        return new AgentDefinition(id, "1", Map.of(), List.of(phase(phaseTools)), List.of(), Map.of(), "m",
                toolRefs, BudgetPolicy.none(), List.of(), List.of(), policy);
    }

    /** Fixture Factory: a tool-less agent with the given input-policy references. */
    private AgentDefinition withPolicies(List<String> refs) {
        return new AgentDefinition("a", "1", Map.of(), List.of(phase(List.of())), List.of(), Map.of(), "m",
                List.of(), BudgetPolicy.none(), List.of(), refs, null);
    }

    /** Fixture Factory: one phase allowing the given tools. */
    private AgentPhase phase(List<String> tools) {
        return new AgentPhase("p", null, null, tools, null, Map.of("prompt", "x"), Map.of(), List.of(), 2);
    }
}
