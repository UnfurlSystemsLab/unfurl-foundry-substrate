package com.unfurl.foundry.substrate.engine;

import com.unfurl.foundry.substrate.agent.AgentDefinition;
import com.unfurl.foundry.substrate.agent.DelegationPolicy;
import com.unfurl.foundry.substrate.delegation.ActivationFence;
import com.unfurl.foundry.substrate.delegation.AgentDelegationRequest;
import com.unfurl.foundry.substrate.ports.InputPolicyDecision;
import com.unfurl.foundry.substrate.ports.InputPolicyRegistry;
import com.unfurl.foundry.substrate.runstate.AgentRunState;
import com.unfurl.substrate.policy.ExecutionContext;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static com.unfurl.foundry.substrate.engine.EmbeddedFixtures.agent;
import static com.unfurl.foundry.substrate.engine.EmbeddedFixtures.reply;
import static com.unfurl.foundry.substrate.engine.EmbeddedFixtures.runtime;
import static com.unfurl.foundry.substrate.engine.EmbeddedFixtures.tools;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Activation requests through the sequential delegate: conflicts, narrowing and the request's own invariants. */
class SequentialAgentDelegateActivationTest {
    private final InMemoryActivationFencing fencing = new InMemoryActivationFencing();

    /** A different input under an existing child run id is returned as the structured failure CHILD_RUN_CONFLICT. */
    @Test
    void differentChildUnderTheSameRunIdIsAConflict() {
        AgentDefinition worker = agent("worker", List.of(), List.of(), null);
        SequentialAgentDelegate delegate = new SequentialAgentDelegate((id, v, c) -> Optional.of(worker), runtime(
                (request, context) -> reply("ok"), tools(Map.of()), new EmbeddedFixtures.RecordingSink(),
                new EmbeddedFixtures.RecordingStore(), ExternalCallBoundary.direct(), InputPolicyRegistry.none(), fencing));
        ActivationFence fence = new ActivationFence("act", 1);
        assertThat(fencing.takeOver("t", "child-1", Optional.empty(), fence)).isTrue();
        ExecutionContext context = new ExecutionContext("t", null, List.of(), List.of(), null, null, Map.of(), Map.of());

        assertThat(delegate.invoke(activation(Map.of("prompt", "a"), fence), context).success()).isTrue();
        var conflict = delegate.invoke(activation(Map.of("prompt", "b"), fence), context);
        assertThat(conflict.failure().code()).isEqualTo("CHILD_RUN_CONFLICT");
    }

    /** Narrowing a child's tools keeps its input policies and delegation bound. */
    @Test
    void narrowingKeepsInputPoliciesAndDelegationPolicy() {
        AgentDefinition worker = agent("worker", List.of("search", "agent:leaf@1"), List.of("mask"), new DelegationPolicy(2));
        AtomicReference<AgentDefinition> started = new AtomicReference<>();
        EmbeddedAgentRuntime real = runtime((request, context) -> reply("ok"), tools(Map.of()),
                new EmbeddedFixtures.RecordingSink(), new EmbeddedFixtures.RecordingStore(), ExternalCallBoundary.direct(),
                (ref, context) -> Optional.of((request, ctx) -> InputPolicyDecision.allow()), fencing);
        var capturing = new com.unfurl.foundry.substrate.ports.AgentRuntime() {
            @Override public AgentRunState start(AgentDefinition agent, Map<String, Object> input, ExecutionContext context) {
                started.set(agent);
                return real.start(agent, input, context);
            }

            @Override public AgentRunState resume(String runId, Map<String, Object> signal, ExecutionContext context) {
                return real.resume(runId, signal, context);
            }

            @Override public AgentRunState cancel(String runId, ExecutionContext context) {
                return real.cancel(runId, context);
            }
        };
        new SequentialAgentDelegate((id, v, c) -> Optional.of(worker), capturing).invoke(new AgentDelegationRequest(
                "worker@1", "task", Map.of(), List.of(), null, null, List.of(), List.of("search"), Map.of()),
                ExecutionContext.empty());
        assertThat(started.get().toolRefs()).containsExactly("search");
        assertThat(started.get().inputPolicyRefs()).containsExactly("mask");
        assertThat(started.get().delegationPolicy()).isEqualTo(new DelegationPolicy(2));
    }

    /** The activation fields are all present or all absent, and the fence must name the same activation. */
    @Test
    void activationFieldsAreAllOrNone() {
        assertThatThrownBy(() -> new AgentDelegationRequest("w@1", "o", Map.of(), List.of(), null, null, List.of(),
                null, Map.of(), null, "act", null, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AgentDelegationRequest("w@1", "o", Map.of(), List.of(), null, null, List.of(),
                null, Map.of(), null, "act", "child", new ActivationFence("other", 1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(activation(Map.of(), new ActivationFence("act", 1)).isActivation()).isTrue();
    }

    /** Fixture Factory: an activation delegation with direct input. */
    private static AgentDelegationRequest activation(Map<String, Object> input, ActivationFence fence) {
        return new AgentDelegationRequest("worker@1", "agent tool", Map.of(), List.of(), null, null, List.of(), null,
                Map.of(), input, "act", "child-1", fence);
    }
}
