package com.unfurl.foundry.substrate.engine;

import com.unfurl.foundry.substrate.events.AgentEventType;
import com.unfurl.foundry.substrate.model.Message;
import com.unfurl.foundry.substrate.model.MessageRole;
import com.unfurl.foundry.substrate.model.ModelRequest;
import com.unfurl.foundry.substrate.model.ModelResponse;
import com.unfurl.foundry.substrate.ports.InputPolicy;
import com.unfurl.foundry.substrate.ports.InputPolicyDecision;
import com.unfurl.foundry.substrate.ports.InputPolicyRegistry;
import com.unfurl.foundry.substrate.ports.InputRedaction;
import com.unfurl.foundry.substrate.ports.ModelProvider;
import com.unfurl.foundry.substrate.runstate.AgentRunStatus;
import com.unfurl.substrate.policy.ExecutionContext;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static com.unfurl.foundry.substrate.engine.EmbeddedFixtures.agent;
import static com.unfurl.foundry.substrate.engine.EmbeddedFixtures.reply;
import static com.unfurl.foundry.substrate.engine.EmbeddedFixtures.runtime;
import static com.unfurl.foundry.substrate.engine.EmbeddedFixtures.tools;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/** Input policies in the embedded runtime: order, transform, deny, unbound, events and what run state keeps. */
class EmbeddedInputPolicyTest {
    private final AtomicInteger modelCalls = new AtomicInteger();
    private final List<ModelRequest> requests = new CopyOnWriteArrayList<>();
    private final ModelProvider provider = new ModelProvider() {
        @Override public ModelResponse complete(ModelRequest request, ExecutionContext context) {
            modelCalls.incrementAndGet();
            requests.add(request);
            return reply("done");
        }
    };

    /** Policies apply in order over each other's output; the run stores and the model sees only the result. */
    @Test
    void transformsInOrderAndStoresOnlyTheTransformedInput() {
        InputPolicy mask = (request, context) -> InputPolicyDecision.transform(
                Map.of("prompt", "card ****"), List.of(new InputRedaction("$.prompt", "card-number")));
        InputPolicy upper = (request, context) -> InputPolicyDecision.transform(
                Map.of("prompt", String.valueOf(request.input().get("prompt")).toUpperCase()), List.of());
        var store = new EmbeddedFixtures.RecordingStore();
        var sink = new EmbeddedFixtures.RecordingSink();
        var run = runtime(provider, tools(Map.of()), sink, store, ExternalCallBoundary.direct(),
                registry(Map.of("mask", mask, "upper", upper)), new InMemoryActivationFencing())
                .start(agent("a", List.of(), List.of("mask", "upper"), null), Map.of("prompt", "card 4111"),
                        ExecutionContext.empty());

        assertThat(run.status()).isEqualTo(AgentRunStatus.COMPLETED);
        assertThat(run.agentInput()).isEqualTo(Map.of("prompt", "CARD ****"));
        assertThat(store.runs.values()).allSatisfy(saved -> assertThat(saved.agentInput().toString()).doesNotContain("4111"));
        // The model must receive the transformed prompt itself: checking only for the absence of "4111" would also
        // pass if the phase input resolved to nothing and the model saw an empty prompt.
        assertThat(requests.get(0).messages()).extracting(Message::role, Message::content)
                .containsExactly(tuple(MessageRole.USER, "CARD ****"));
        assertThat(requests.get(0).messages().toString()).doesNotContain("4111");
        var applied = sink.events.stream().filter(e -> e.eventType() == AgentEventType.INPUT_POLICY_APPLIED).toList();
        assertThat(applied).hasSize(2);
        assertThat(applied.get(0).payload()).containsEntry("policyRef", "mask").containsEntry("decision", "TRANSFORM")
                .containsEntry("redactions", List.of(Map.of("path", "$.prompt", "rule", "card-number")));
        assertThat(applied.get(0).payload().toString()).doesNotContain("4111").doesNotContain("****");
    }

    /** A refusal fails the run before any model call, stores no input and stops the chain. */
    @Test
    void denyFailsBeforeAnyModelCallAndKeepsNoInput() {
        AtomicInteger later = new AtomicInteger();
        InputPolicy deny = (request, context) -> InputPolicyDecision.deny("PII_FOUND", "personal data in input");
        InputPolicy after = (request, context) -> {
            later.incrementAndGet();
            return InputPolicyDecision.allow();
        };
        var store = new EmbeddedFixtures.RecordingStore();
        var sink = new EmbeddedFixtures.RecordingSink();
        var run = runtime(provider, tools(Map.of()), sink, store, ExternalCallBoundary.direct(),
                registry(Map.of("deny", deny, "after", after)), new InMemoryActivationFencing())
                .start(agent("a", List.of(), List.of("deny", "after"), null), Map.of("prompt", "ssn 123"),
                        ExecutionContext.empty());

        assertThat(run.status()).isEqualTo(AgentRunStatus.FAILED);
        assertThat(run.errorCode()).isEqualTo("INPUT_POLICY_DENIED");
        assertThat(run.agentInput()).isEmpty();
        assertThat(modelCalls).hasValue(0);
        assertThat(later).hasValue(0);
        assertThat(store.runs.values()).allSatisfy(saved -> assertThat(saved.agentInput()).isEmpty());
        assertThat(sink.events).extracting(e -> e.eventType()).containsSubsequence(
                AgentEventType.AGENT_STARTED, AgentEventType.INPUT_POLICY_DENIED, AgentEventType.AGENT_FAILED);
        assertThat(sink.events.toString()).doesNotContain("ssn 123");
    }

    /** A policy the registry cannot resolve fails the run at start, without evaluating any policy. */
    @Test
    void unboundPolicyFailsAtStart() {
        AtomicInteger evaluated = new AtomicInteger();
        InputPolicy counted = (request, context) -> {
            evaluated.incrementAndGet();
            return InputPolicyDecision.allow();
        };
        var run = runtime(provider, tools(Map.of()), new EmbeddedFixtures.RecordingSink(),
                new EmbeddedFixtures.RecordingStore(), ExternalCallBoundary.direct(),
                registry(Map.of("first", counted)), new InMemoryActivationFencing())
                .start(agent("a", List.of(), List.of("first", "missing"), null), Map.of("prompt", "x"),
                        ExecutionContext.empty());

        assertThat(run.errorCode()).isEqualTo("INPUT_POLICY_UNBOUND");
        assertThat(evaluated).hasValue(0);
        assertThat(modelCalls).hasValue(0);
    }

    /** Without a registry, an agent declaring a policy cannot run unfiltered: it fails INPUT_POLICY_UNBOUND. */
    @Test
    void noRegistryMeansDeclaredPoliciesAreUnbound() {
        var run = runtime(provider, tools(Map.of()), new EmbeddedFixtures.RecordingSink(),
                new EmbeddedFixtures.RecordingStore(), ExternalCallBoundary.direct(), InputPolicyRegistry.none(),
                new InMemoryActivationFencing())
                .start(agent("a", List.of(), List.of("mask"), null), Map.of("prompt", "x"), ExecutionContext.empty());
        assertThat(run.errorCode()).isEqualTo("INPUT_POLICY_UNBOUND");
    }

    /** An agent without input policies runs exactly as before and publishes no policy event. */
    @Test
    void agentsWithoutPoliciesAreUnchanged() {
        var sink = new EmbeddedFixtures.RecordingSink();
        var run = runtime(provider, tools(Map.of()), sink, new EmbeddedFixtures.RecordingStore(),
                ExternalCallBoundary.direct(), InputPolicyRegistry.none(), new InMemoryActivationFencing())
                .start(agent("a", List.of(), List.of(), null), Map.of("prompt", "x"), ExecutionContext.empty());
        assertThat(run.status()).isEqualTo(AgentRunStatus.COMPLETED);
        assertThat(run.agentInput()).isEqualTo(Map.of("prompt", "x"));
        assertThat(sink.events).noneMatch(e -> e.eventType().name().startsWith("INPUT_POLICY"));
    }

    /** Fixture Factory: a registry over named policies. */
    private static InputPolicyRegistry registry(Map<String, InputPolicy> policies) {
        return (policyRef, context) -> Optional.ofNullable(policies.get(policyRef));
    }
}
