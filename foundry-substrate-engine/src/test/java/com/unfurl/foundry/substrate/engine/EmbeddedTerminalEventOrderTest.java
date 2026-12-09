package com.unfurl.foundry.substrate.engine;

import com.unfurl.foundry.substrate.agent.AgentDefinition;
import com.unfurl.foundry.substrate.events.AgentEvent;
import com.unfurl.foundry.substrate.events.AgentEventType;
import com.unfurl.foundry.substrate.ports.AgentEventSink;
import com.unfurl.foundry.substrate.ports.AgentStartRequest;
import com.unfurl.foundry.substrate.ports.InputPolicyRegistry;
import com.unfurl.foundry.substrate.ports.ModelProvider;
import com.unfurl.foundry.substrate.runstate.AgentRunState;
import com.unfurl.foundry.substrate.runstate.AgentRunStatus;
import com.unfurl.substrate.policy.ExecutionContext;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import static com.unfurl.foundry.substrate.engine.EmbeddedFixtures.agent;
import static com.unfurl.foundry.substrate.engine.EmbeddedFixtures.reply;
import static com.unfurl.foundry.substrate.engine.EmbeddedFixtures.tools;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The event-order contract around a terminal save (substrate LLD, embedded runtime; Foundry
 * LLD-agent-configurator-and-console 8 counts on it): every save that moves a run to a terminal status is followed, before
 * any other event of that run, by exactly one terminal run event of that run. Checked on each way a run ends: completion,
 * a failed phase, and cancellation.
 */
class EmbeddedTerminalEventOrderTest {
    private static final ExecutionContext CONTEXT = new ExecutionContext("tenant", "user", List.of(), List.of(),
            null, null, Map.of(), Map.of());
    private static final Set<AgentEventType> TERMINAL_EVENTS =
            Set.of(AgentEventType.AGENT_COMPLETED, AgentEventType.AGENT_FAILED, AgentEventType.AGENT_CANCELLED);
    private static final Set<AgentRunStatus> TERMINAL_STATUSES =
            Set.of(AgentRunStatus.COMPLETED, AgentRunStatus.FAILED, AgentRunStatus.CANCELLED);

    private final List<String> log = new CopyOnWriteArrayList<>();
    private final OrderedStore store = new OrderedStore();
    private final AgentDefinition definition = agent("worker", List.of(), List.of(), null);

    /** Completion: the COMPLETED save, then AGENT_COMPLETED, and nothing after it. */
    @Test
    void completionIsFollowedByOneTerminalEvent() {
        AgentRunState run = runtime((request, context) -> reply("done"))
                .start(AgentStartRequest.of(definition, Map.of("prompt", "go"), CONTEXT));
        assertThat(run.status()).isEqualTo(AgentRunStatus.COMPLETED);
        assertTerminalOrder(run.runId(), "AGENT_COMPLETED");
    }

    /** A failed phase: the FAILED save, then AGENT_FAILED, and nothing after it. */
    @Test
    void failureIsFollowedByOneTerminalEvent() {
        AgentRunState run = runtime((request, context) -> {
            throw new IllegalStateException("provider unavailable");
        }).start(AgentStartRequest.of(definition, Map.of("prompt", "go"), CONTEXT));
        assertThat(run.status()).isEqualTo(AgentRunStatus.FAILED);
        assertTerminalOrder(run.runId(), "AGENT_FAILED");
    }

    /** Cancellation of a running run: the CANCELLED save, then AGENT_CANCELLED, and nothing after it. */
    @Test
    void cancellationIsFollowedByOneTerminalEvent() {
        Instant now = Instant.now();
        store.save(new AgentRunState("tenant", "running-run", "worker", "1", AgentRunStatus.RUNNING, Map.of(), Map.of(), null,
                null, null, now, now), CONTEXT);
        AgentRunState cancelled = runtime((request, context) -> reply("unused")).cancel("running-run", CONTEXT);
        assertThat(cancelled.status()).isEqualTo(AgentRunStatus.CANCELLED);
        assertTerminalOrder("running-run", "AGENT_CANCELLED");
    }

    /**
     * The contract on the recorded order of one run: exactly one terminal transition save, immediately followed among
     * the run's entries by the one terminal event, which is the run's last entry.
     */
    private void assertTerminalOrder(String runId, String terminalEvent) {
        List<String> entries = log.stream().filter(entry -> entry.endsWith("@" + runId)).toList();
        List<Integer> transitions = new java.util.ArrayList<>();
        String previous = null;
        for (int index = 0; index < entries.size(); index++) {
            String entry = entries.get(index);
            if (!entry.startsWith("SAVE:")) continue;
            String status = entry.substring("SAVE:".length(), entry.indexOf('@'));
            boolean terminal = TERMINAL_STATUSES.contains(AgentRunStatus.valueOf(status));
            if (terminal && (previous == null || !TERMINAL_STATUSES.contains(AgentRunStatus.valueOf(previous)))) transitions.add(index);
            previous = status;
        }
        assertThat(transitions).as(entries.toString()).hasSize(1);
        int save = transitions.getFirst();
        assertThat(entries.subList(save + 1, entries.size())).as(entries.toString())
                .containsExactly("EVENT:" + terminalEvent + "@" + runId);
        assertThat(entries).filteredOn(entry -> entry.startsWith("EVENT:") && TERMINAL_EVENTS.stream()
                .anyMatch(type -> entry.startsWith("EVENT:" + type.name() + "@"))).hasSize(1);
    }

    /** Fixture Factory: an embedded runtime over the given model, logging saves and events in one order. */
    private EmbeddedAgentRuntime runtime(ModelProvider provider) {
        AgentEventSink sink = (AgentEvent event, ExecutionContext context) -> log.add("EVENT:" + event.eventType() + "@" + event.runId());
        return EmbeddedFixtures.runtime(provider, tools(Map.of()), sink, store, ExternalCallBoundary.direct(), InputPolicyRegistry.none(),
                new InMemoryActivationFencing());
    }

    /** Recording Test Double: an in-memory run store that logs each save into the shared order. */
    private final class OrderedStore implements AgentRunStore {
        private final Map<String, AgentRunState> runs = new ConcurrentHashMap<>();

        @Override public void save(AgentRunState run, ExecutionContext context) {
            runs.put(run.runId(), run);
            log.add("SAVE:" + run.status() + "@" + run.runId());
        }

        @Override public Optional<AgentRunState> load(String runId, ExecutionContext context) {
            return Optional.ofNullable(runs.get(runId));
        }
    }
}
