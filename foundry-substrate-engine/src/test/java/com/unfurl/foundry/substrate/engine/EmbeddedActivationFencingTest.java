package com.unfurl.foundry.substrate.engine;

import com.unfurl.foundry.substrate.agent.AgentDefinition;
import com.unfurl.foundry.substrate.delegation.ActivationFence;
import com.unfurl.foundry.substrate.delegation.ActivationFencedException;
import com.unfurl.foundry.substrate.events.AgentEventType;
import com.unfurl.foundry.substrate.model.ModelRequest;
import com.unfurl.foundry.substrate.model.ModelResponse;
import com.unfurl.foundry.substrate.ports.AgentEventSink;
import com.unfurl.foundry.substrate.ports.AgentRuntime;
import com.unfurl.foundry.substrate.ports.AgentStartRequest;
import com.unfurl.foundry.substrate.ports.InputPolicyRegistry;
import com.unfurl.foundry.substrate.ports.ModelProvider;
import com.unfurl.foundry.substrate.runstate.AgentRunState;
import com.unfurl.foundry.substrate.runstate.AgentRunStatus;
import com.unfurl.substrate.policy.ExecutionContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static com.unfurl.foundry.substrate.engine.EmbeddedFixtures.agent;
import static com.unfurl.foundry.substrate.engine.EmbeddedFixtures.reply;
import static com.unfurl.foundry.substrate.engine.EmbeddedFixtures.runtime;
import static com.unfurl.foundry.substrate.engine.EmbeddedFixtures.tools;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Fencing scenarios of Foundry's LLD 11.1 against the embedded runtime (substrate build-spec slice 8 acceptance).
 *
 * <p>Holder A owns the child run's activation and is paused at a point; holder B takes over and starts the same child
 * run; A is released. The embedded runtime has no journal, so B never continues A's execution: it receives the run as
 * it stands. Every row asserts that A commits nothing after the takeover, that at most one send happens, and that the
 * fence token strictly increased. No production hook is used: pausing decorators wrap the ports.
 */
class EmbeddedActivationFencingTest {
    private static final String RUN = "child-run";
    private static final ExecutionContext CONTEXT = new ExecutionContext("tenant", "user", List.of(), List.of(),
            null, null, Map.of(), Map.of());
    private final AgentDefinition child = agent("worker", List.of(), List.of(), null);

    /** Where holder A is paused. */
    enum Pause { BEFORE_CONFIRMATION, BEFORE_SEND, AFTER_SEND, AFTER_RESULT }

    /** P1: A took the activation over but B takes it over again before A starts: A's start is fenced; B runs once. */
    @Test
    void p1StaleHolderCannotStart() {
        Harness harness = new Harness(null);
        ActivationFence a = takeOver(harness.fencing, "act");
        ActivationFence b = takeOver(harness.fencing, "act");

        AgentRunState byB = harness.runtime.start(new AgentStartRequest(child, Map.of("prompt", "go"), CONTEXT, RUN, b));
        assertThatThrownBy(() -> harness.runtime.start(new AgentStartRequest(child, Map.of("prompt", "go"), CONTEXT, RUN, a)))
                .isInstanceOf(ActivationFencedException.class)
                .hasMessageStartingWith("ACTIVATION_FENCED");

        assertThat(byB.status()).isEqualTo(AgentRunStatus.COMPLETED);
        assertThat(harness.sends).hasValue(1);
        assertThat(b.token()).isGreaterThan(a.token());
    }

    /**
     * P2 to P6: A is paused after its start at each point; B takes over and receives the run as it stands; A, released,
     * either sends nothing (paused before confirmation) or sends once, and its next state write is fenced.
     */
    @ParameterizedTest
    @EnumSource(Pause.class)
    void stalePausedHolderNeverCommitsAndNeverSendsTwice(Pause pause) throws Exception {
        Harness harness = new Harness(pause);
        ActivationFence a = takeOver(harness.fencing, "act");
        CompletableFuture<AgentRunState> holderA = harness.inThread("holder-A",
                () -> harness.runtime.start(new AgentStartRequest(child, Map.of("prompt", "go"), CONTEXT, RUN, a)));
        assertThat(harness.reached.await(10, TimeUnit.SECONDS)).isTrue();
        long savesByABeforeTakeover = harness.store.savesBy("holder-A");

        ActivationFence b = takeOver(harness.fencing, "act");
        AgentRunState byB = harness.runtime.start(new AgentStartRequest(child, Map.of("prompt", "go"), CONTEXT, RUN, b));
        harness.release.countDown();

        assertThat(byB.status()).isEqualTo(AgentRunStatus.RUNNING); // adopted as it stands, never re-executed
        assertThatThrownBy(() -> holderA.get(10, TimeUnit.SECONDS))
                .hasCauseInstanceOf(ActivationFencedException.class);
        assertThat(harness.store.savesBy("holder-A")).isEqualTo(savesByABeforeTakeover);
        assertThat(harness.sends.get()).isEqualTo(pause == Pause.BEFORE_CONFIRMATION ? 0 : 1);
        assertThat(b.token()).isGreaterThan(a.token());
        assertThat(harness.store.runs.get(RUN).status()).isEqualTo(AgentRunStatus.RUNNING);
    }

    /** The same definition and input reattach to the existing run; a different input under that id is a conflict. */
    @Test
    void idempotentStartReturnsTheRunOrRefusesAConflict() {
        Harness harness = new Harness(null);
        ActivationFence fence = takeOver(harness.fencing, "act");
        AgentRunState first = harness.runtime.start(new AgentStartRequest(child, Map.of("prompt", "go"), CONTEXT, RUN, fence));
        AgentRunState again = harness.runtime.start(new AgentStartRequest(child, Map.of("prompt", "go"), CONTEXT, RUN, fence));

        assertThat(again).isEqualTo(first);
        assertThat(harness.sends).hasValue(1);
        assertThatThrownBy(() -> harness.runtime.start(
                new AgentStartRequest(child, Map.of("prompt", "other"), CONTEXT, RUN, fence)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageStartingWith(AgentRuntime.CHILD_RUN_CONFLICT);
        assertThat(first.runId()).isEqualTo(RUN);
    }

    /** A runtime that cannot honour a caller-given run id says so instead of starting a second run. */
    @Test
    void defaultStartRefusesACallerGivenRunId() {
        AtomicInteger starts = new AtomicInteger();
        AgentRuntime plain = new AgentRuntime() {
            @Override public AgentRunState start(AgentDefinition agent, Map<String, Object> input, ExecutionContext context) {
                starts.incrementAndGet();
                return null;
            }

            @Override public AgentRunState resume(String runId, Map<String, Object> signal, ExecutionContext context) {
                return null;
            }

            @Override public AgentRunState cancel(String runId, ExecutionContext context) {
                return null;
            }
        };
        assertThatThrownBy(() -> plain.start(new AgentStartRequest(child, Map.of(), CONTEXT, RUN, new ActivationFence("a", 1))))
                .hasMessageStartingWith(AgentRuntime.RUN_ID_NOT_SUPPORTED);
        plain.start(AgentStartRequest.of(child, Map.of(), CONTEXT));
        assertThat(starts).hasValue(1);
    }

    /** A takeover is a compare-and-set: a stale expectation or a skipped token changes nothing. */
    @Test
    void takeOverIsACompareAndSet() {
        InMemoryActivationFencing fencing = new InMemoryActivationFencing();
        ActivationFence first = new ActivationFence("act", 1);
        assertThat(fencing.takeOver("tenant", RUN, Optional.empty(), first)).isTrue();
        assertThat(fencing.takeOver("tenant", RUN, Optional.empty(), first)).isFalse();
        assertThatThrownBy(() -> fencing.takeOver("tenant", RUN, Optional.of(first), new ActivationFence("act", 3)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(fencing.fence("tenant", RUN)).contains(first);
        assertThat(fencing.fence("other-tenant", RUN)).isEmpty();
    }

    /** Helper: one holder's takeover of the child run, from whatever fence is current. */
    static ActivationFence takeOver(InMemoryActivationFencing fencing, String activation) {
        Optional<ActivationFence> current = fencing.fence("tenant", RUN);
        ActivationFence next = ActivationFence.next(current, activation);
        assertThat(fencing.takeOver("tenant", RUN, current, next)).isTrue();
        return next;
    }

    /** Test Harness: a runtime whose boundary, provider and event sink pause holder A at one point. */
    static final class Harness {
        final AtomicInteger sends = new AtomicInteger();
        final CountDownLatch reached = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final InMemoryActivationFencing fencing = new InMemoryActivationFencing();
        final EmbeddedFixtures.RecordingStore store = new EmbeddedFixtures.RecordingStore();
        final EmbeddedAgentRuntime runtime;
        private final Pause pause;

        Harness(Pause pause) {
            this.pause = pause;
            ExternalCallBoundary boundary = new ExternalCallBoundary() {
                @Override public <T> T invoke(Call call, Supplier<T> invocation) {
                    pauseAt(Pause.BEFORE_CONFIRMATION);
                    return invocation.get();
                }
            };
            ModelProvider provider = new ModelProvider() {
                @Override public ModelResponse complete(ModelRequest request, ExecutionContext context) {
                    pauseAt(Pause.BEFORE_SEND);
                    sends.incrementAndGet();
                    pauseAt(Pause.AFTER_SEND);
                    return reply("done");
                }
            };
            AgentEventSink sink = (event, context) -> {
                if (event.eventType() == AgentEventType.MODEL_INVOKED) pauseAt(Pause.AFTER_RESULT);
            };
            runtime = runtime(provider, tools(Map.of()), sink, store, boundary, InputPolicyRegistry.none(), fencing);
        }

        /** Latch: holder A stops here once, at the harness's pause point. */
        void pauseAt(Pause point) {
            if (point != pause || !Thread.currentThread().getName().equals("holder-A") || reached.getCount() == 0) return;
            reached.countDown();
            try {
                if (!release.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("holder A was never released");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(interrupted);
            }
        }

        /** Runs an action on a named thread, as one holder. */
        <T> CompletableFuture<T> inThread(String name, Supplier<T> action) {
            CompletableFuture<T> result = new CompletableFuture<>();
            Thread thread = new Thread(() -> {
                try {
                    result.complete(action.get());
                } catch (Throwable failure) {
                    result.completeExceptionally(failure);
                }
            }, name);
            thread.start();
            return result;
        }
    }
}
