package com.unfurl.foundry.substrate.serialization;

import com.unfurl.foundry.substrate.agent.AgentDefinition;
import com.unfurl.foundry.substrate.agent.AgentPhase;
import com.unfurl.foundry.substrate.agent.BudgetPolicy;
import com.unfurl.foundry.substrate.agent.CorrectionExhaustionAction;
import com.unfurl.foundry.substrate.agent.CorrectionPolicy;
import com.unfurl.substrate.domain.ConditionDefinition;
import com.unfurl.substrate.domain.EdgeDefinition;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Golden fixtures: pins the canonical JSON and SHA-256 digests of representative agent definitions, recorded before
 * the Configurator additions (substrate build-spec slice 8) added {@code inputPolicyRefs} and
 * {@code delegationPolicy}. A definition that sets neither must keep these exact bytes, so every checkpoint, plan and
 * created-agent identity recorded before the change stays valid.
 */
class CanonicalAgentDefinitionDigestGoldenTest {
    private final CanonicalAgentDefinitionDigest digest = new CanonicalAgentDefinitionDigest();

    /** The minimal one-phase agent keeps its recorded canonical bytes and digest. */
    @Test
    void minimalAgentKeepsRecordedDigest() {
        AgentDefinition agent = minimal();
        assertThat(digest.canonicalJson(agent)).isEqualTo(MINIMAL_JSON);
        assertThat(digest.digest(agent)).isEqualTo(MINIMAL_DIGEST);
    }

    /** A full agent (tools, edges, budget, skills, correction, schemas) keeps its recorded canonical bytes and digest. */
    @Test
    void fullAgentKeepsRecordedDigest() {
        AgentDefinition agent = full();
        assertThat(digest.canonicalJson(agent)).isEqualTo(FULL_JSON);
        assertThat(digest.digest(agent)).isEqualTo(FULL_DIGEST);
    }

    /** Input policies and a delegation bound are digest-bearing: setting either changes the identity. */
    @Test
    void inputPoliciesAndDelegationPolicyAreDigestBearing() {
        AgentDefinition base = minimal();
        AgentDefinition withPolicies = new AgentDefinition(base.id(), base.version(), base.metadata(), base.phases(),
                base.edges(), base.inputSchema(), base.defaultModelRef(), base.toolRefs(), base.budgetPolicy(),
                base.skillRefs(), List.of("pii-mask"), null);
        AgentDefinition withDelegation = new AgentDefinition(base.id(), base.version(), base.metadata(), base.phases(),
                base.edges(), base.inputSchema(), base.defaultModelRef(), base.toolRefs(), base.budgetPolicy(),
                base.skillRefs(), List.of(), new com.unfurl.foundry.substrate.agent.DelegationPolicy(2));
        assertThat(digest.digest(withPolicies)).isNotEqualTo(MINIMAL_DIGEST);
        assertThat(digest.digest(withDelegation)).isNotEqualTo(MINIMAL_DIGEST).isNotEqualTo(digest.digest(withPolicies));
        assertThat(digest.canonicalJson(withPolicies)).contains("\"inputPolicyRefs\":[\"pii-mask\"]");
        assertThat(digest.canonicalJson(withDelegation)).contains("\"delegationPolicy\":{\"maxDepth\":2}");
    }

    /** The codec round-trips the new components and still omits them when unset. */
    @Test
    void codecRoundTripsAndOmitsUnsetAdditions() {
        FoundrySubstrateCodec codec = new FoundrySubstrateCodec();
        AgentDefinition base = minimal();
        AgentDefinition set = new AgentDefinition(base.id(), base.version(), base.metadata(), base.phases(),
                base.edges(), base.inputSchema(), base.defaultModelRef(), base.toolRefs(), base.budgetPolicy(),
                base.skillRefs(), List.of("pii-mask", "length-cap"), new com.unfurl.foundry.substrate.agent.DelegationPolicy(3));
        assertThat(codec.fromJson(codec.toJson(set), AgentDefinition.class)).isEqualTo(set);
        assertThat(codec.toJson(base)).doesNotContain("inputPolicyRefs").doesNotContain("delegationPolicy");
        assertThat(codec.fromJson(MINIMAL_JSON, AgentDefinition.class)).isEqualTo(base);
    }

    /** Fixture Factory: the smallest valid agent, as most deployment examples declare it. */
    static AgentDefinition minimal() {
        return new AgentDefinition("assistant", "1.0.0", Map.of(),
                List.of(new AgentPhase("answer", "answer-prompt", null, List.of(), null,
                        Map.of("question", "$.input.question"), Map.of(), List.of(), 0)),
                List.of(), Map.of("type", "object"), "default-model", List.of());
    }

    /** Fixture Factory: an agent exercising every digest-bearing field that existed before slice 8. */
    static AgentDefinition full() {
        AgentPhase plan = new AgentPhase("plan", "plan-prompt", "planner-model", List.of("search"), "kb",
                Map.of("topic", "$.input.topic"), Map.of("plan", "$.output.plan"), List.of(), 3,
                List.of("skill-a"), "plan-schema", "plan-validator",
                new CorrectionPolicy(2, 30_000, CorrectionExhaustionAction.FAIL, Map.of("note", "bounded")));
        AgentPhase write = new AgentPhase("write", "write-prompt", null, List.of("search", "fetch"), null,
                Map.of("plan", "$.phases.plan.output.plan"), Map.of(), List.of("plan"), 2);
        BudgetPolicy budget = new BudgetPolicy(new BigDecimal("0.50"), new BigDecimal("2.00"), 10_000L, 2_000L,
                12_000L, Map.of("owner", "finance", "apiKey", "excluded"));
        return new AgentDefinition("researcher", "2.1.0",
                Map.of("modelRefs", List.of("planner-model", "default-model"), "owner", "platform"),
                List.of(plan, write),
                List.of(new EdgeDefinition("plan", "write", new ConditionDefinition("$.phases.plan.output.plan != null"))),
                Map.of("type", "object", "required", List.of("topic")), "default-model",
                List.of("search", "fetch"), budget, List.of("skill-b"));
    }

    static final String MINIMAL_JSON = """
            {"budgetPolicy":{"defaultBudgetUsd":null,"maxBudgetUsd":null,"maxCompletionTokens":null,"maxPromptTokens":null,"maxTotalTokens":null,"metadata":{}},"defaultModelRef":"default-model","edges":[],"id":"assistant","inputSchema":{"type":"object"},"metadata":{},"phases":[{"allowedToolRefs":[],"correctionPolicy":{"exhaustionAction":"FAIL","maxAttempts":0,"maxDurationMillis":0,"metadata":{}},"dependencies":[],"id":"answer","input":{"question":"$.input.question"},"maxToolIterations":0,"modelRef":null,"outputMapping":{},"outputSchemaRef":null,"promptTemplateRef":"answer-prompt","ragQueryRef":null,"semanticValidatorRef":null,"skillRefs":[]}],"skillRefs":[],"toolRefs":[],"version":"1.0.0"}""";
    static final String MINIMAL_DIGEST = "89fd9658d1776e09e8cca7b1d5df1b761a81bd05e219852e5c2838ad042e1771";
    static final String FULL_JSON = """
            {"budgetPolicy":{"defaultBudgetUsd":0.50,"maxBudgetUsd":2.00,"maxCompletionTokens":2000,"maxPromptTokens":10000,"maxTotalTokens":12000,"metadata":{"owner":"finance"}},"defaultModelRef":"default-model","edges":[{"from":"plan","to":"write","when":{"expression":"$.phases.plan.output.plan != null"}}],"id":"researcher","inputSchema":{"required":["topic"],"type":"object"},"metadata":{"modelRefs":["planner-model","default-model"],"owner":"platform"},"phases":[{"allowedToolRefs":["search"],"correctionPolicy":{"exhaustionAction":"FAIL","maxAttempts":2,"maxDurationMillis":30000,"metadata":{"note":"bounded"}},"dependencies":[],"id":"plan","input":{"topic":"$.input.topic"},"maxToolIterations":3,"modelRef":"planner-model","outputMapping":{"plan":"$.output.plan"},"outputSchemaRef":"plan-schema","promptTemplateRef":"plan-prompt","ragQueryRef":"kb","semanticValidatorRef":"plan-validator","skillRefs":["skill-a"]},{"allowedToolRefs":["search","fetch"],"correctionPolicy":{"exhaustionAction":"FAIL","maxAttempts":0,"maxDurationMillis":0,"metadata":{}},"dependencies":["plan"],"id":"write","input":{"plan":"$.phases.plan.output.plan"},"maxToolIterations":2,"modelRef":null,"outputMapping":{},"outputSchemaRef":null,"promptTemplateRef":"write-prompt","ragQueryRef":null,"semanticValidatorRef":null,"skillRefs":[]}],"skillRefs":["skill-b"],"toolRefs":["search","fetch"],"version":"2.1.0"}""";
    static final String FULL_DIGEST = "afd27142247f41c2a97c9b515550d1c6104bf3400f29a9543fd21d6e4380679e";
}
