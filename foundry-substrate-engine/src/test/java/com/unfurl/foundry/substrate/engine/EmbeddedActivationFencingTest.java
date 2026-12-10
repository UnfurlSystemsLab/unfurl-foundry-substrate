package com.unfurl.foundry.substrate.engine;

import com.unfurl.foundry.substrate.agent.AgentDefinition;
import com.unfurl.foundry.substrate.agent.AgentDefinitionValidator;
import com.unfurl.foundry.substrate.delegation.ActivationFence;
import com.unfurl.foundry.substrate.delegation.ActivationFencedException;
import com.unfurl.foundry.substrate.events.AgentEventType;
import com.unfurl.foundry.substrate.model.Message;
import com.unfurl.foundry.substrate.model.ModelRequest;
import com.unfurl.foundry.substrate.model.ModelResponse;
import com.unfurl.foundry.substrate.model.ModelToolCall;
import com.unfurl.foundry.substrate.model.ModelUsage;
import com.unfurl.foundry.substrate.ports.ActivationFencing;
import com.unfurl.foundry.substrate.ports.AgentEventSink;
import com.unfurl.foundry.substrate.ports.AgentRuntime;
import com.unfurl.foundry.substrate.ports.AgentStartRequest;
import com.unfurl.foundry.substrate.ports.CorrectionProgressObserver;
import com.unfurl.foundry.substrate.ports.InputPolicyRegistry;
import com.unfurl.foundry.substrate.ports.ModelProvider;
import com.unfurl.foundry.substrate.ports.ModelRequestProjector;
import com.unfurl.foundry.substrate.ports.ToolCallDecision;
import com.unfurl.foundry.substrate.ports.ToolCallInterceptor;
import com.unfurl.foundry.substrate.ports.ToolCallInterceptorChain;
import com.unfurl.foundry.substrate.ports.ToolCallRequest;
import com.unfurl.foundry.substrate.ports.ToolCallResult;
import com.unfurl.foundry.substrate.prompt.PromptAssembler;
import com.unfurl.foundry.substrate.resolver.DataReferenceResolver;
import com.unfurl.foundry.substrate.runstate.AgentRunState;
import com.unfurl.foundry.substrate.runstate.AgentRunStatus;
import com.unfurl.foundry.substrate.testing.ScriptedModelProvider;
import com.unfurl.foundry.substrate.testing.StaticProviderRegistry;
import com.unfurl.substrate.policy.ExecutionContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.stream.Stream;

import static com.unfurl.foundry.substrate.engine.EmbeddedFixtures.agent;
import static com.unfurl.foundry.substrate.engine.EmbeddedFixtures.reply;
import static com.unfurl.foundry.substrate.engine.EmbeddedFixtures.runtime;
import static com.unfurl.foundry.substrate.engine.EmbeddedFixtures.tools;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Fencing scenarios of Foundry's LLD 11.1 against the embedded runtime (substrate build-spec slices 8 and 9 acceptance).
 *
 * <p>Holder A owns the child run's activation and is paused at a point; holder B takes over and starts the same child
 * run; A is released. The embedded runtime has no journal, so B never continues A's execution: it receives the run as
 * it stands. Every row asserts that A commits nothing after the takeover, that at most one send happens, that the fence
 * token strictly increased, and that every call of the fenced run carried its writer. Each row runs with the shipped
 * {@link InMemoryActivationFencing} and with a different implementation of the port, so the engine depends on the port
 * alone (slice 9). No production hook is used: pausing decorators wrap the ports.
 */
class EmbeddedActivationFencingTest {
    private static final String RUN = "child-run";
    private static final ExecutionContext CONTEXT = new ExecutionContext("tenant", "user", List.of(), List.of(),
            null, null, Map.of(), Map.of());
    private final AgentDefinition child = agent("worker", List.of(), List.of(), null);

    /** Where holder A is paused. */
    enum Pause { BEFORE_CONFIRMATION, BEFORE_SEND, AFTER_SEND, AFTER_RESULT }

    /** Which implementation of the fencing port the engine is given. */
    enum Fencing {
        /** The engine's own in-process fencing. */
        IN_MEMORY,
        /** A different implementation of the port, as a durable host's store is. */
        PORT_ONLY;

        /** Factory: a fresh fencing of this kind. */
        ActivationFencing create() {
            return this == IN_MEMORY ? new InMemoryActivationFencing()
                    : new ForwardingFencing(new InMemoryActivationFencing());
        }
    }

    /** P1: A took the activation over but B takes it over again before A starts: A's start is fenced; B runs once. */
    @ParameterizedTest
    @EnumSource(Fencing.class)
    void p1StaleHolderCannotStart(Fencing fencing) {
        Harness harness = new Harness(null, fencing);
        ActivationFence a = takeOver(harness.fencing, "act");
        ActivationFence b = takeOver(harness.fencing, "act");

        AgentRunState byB = harness.runtime.start(new AgentStartRequest(child, Map.of("prompt", "go"), CONTEXT, RUN, b));
        assertThatThrownBy(() -> harness.runtime.start(new AgentStartRequest(child, Map.of("prompt", "go"), CONTEXT, RUN, a)))
                .isInstanceOf(ActivationFencedException.class)
                .hasMessageStartingWith("ACTIVATION_FENCED");

        assertThat(byB.status()).isEqualTo(AgentRunStatus.COMPLETED);
        assertThat(harness.sends).hasValue(1);
        assertThat(b.token()).isGreaterThan(a.token());
        assertThat(harness.calls).isNotEmpty().allSatisfy(call ->
                assertThat(call.writer()).isEqualTo(new ExternalCallBoundary.Writer(RUN, b)));
    }

    /** Row source: every pause point with every fencing implementation. */
    static Stream<Arguments> pausedRows() {
        return Arrays.stream(Pause.values()).flatMap(pause ->
                Arrays.stream(Fencing.values()).map(fencing -> Arguments.of(pause, fencing)));
    }

    /**
     * P2 to P6: A is paused after its start at each point; B takes over and receives the run as it stands; A, released,
     * either sends nothing (paused before confirmation) or sends once, and its next state write is fenced.
     */
    @ParameterizedTest
    @MethodSource("pausedRows")
    void stalePausedHolderNeverCommitsAndNeverSendsTwice(Pause pause, Fencing fencing) throws Exception {
        Harness harness = new Harness(pause, fencing);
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
        assertThat(harness.calls).isNotEmpty().allSatisfy(call ->
                assertThat(call.writer()).isEqualTo(new ExternalCallBoundary.Writer(RUN, a)));
    }

    /** An unfenced run's calls carry no writer, so a durable boundary journals them exactly as before. */
    @ParameterizedTest
    @EnumSource(Fencing.class)
    void unfencedRunCallsCarryNoWriter(Fencing fencing) {
        Harness harness = new Harness(null, fencing);
        AgentRunState run = harness.runtime.start(AgentStartRequest.of(child, Map.of("prompt", "go"), CONTEXT));

        assertThat(run.status()).isEqualTo(AgentRunStatus.COMPLETED);
        assertThat(harness.calls).isNotEmpty().allSatisfy(call -> assertThat(call.writer()).isNull());
    }

    /**
     * A tool continuation assembled by a new engine instance (as a durable host assembles one per continuation) continues
     * a fenced run under the run's current fence, read from the port: its saves run inside the guarded action and its
     * calls carry that writer. A continuation of an unfenced run stays unfenced.
     */
    @ParameterizedTest
    @EnumSource(Fencing.class)
    void toolContinuationByANewEngineStaysFenced(Fencing kind) {
        ActivationFencing fencing = kind.create();
        CountingFencing counting = new CountingFencing(fencing);
        EmbeddedFixtures.RecordingStore store = new EmbeddedFixtures.RecordingStore();
        List<ExternalCallBoundary.Call> calls = new CopyOnWriteArrayList<>();
        AgentDefinition writer = agent("writer", List.of("write"), List.of(), null);
        ActivationFence fence = takeOver(fencing, "act");

        AgentRunState waiting = approvalRuntime(List.of(new ModelResponse(Message.assistant("write it"),
                        List.of(new ModelToolCall("provider-1", "write", Map.of("value", "x"))), "tool_use",
                        ModelUsage.zero(), Map.of())), store, calls, counting)
                .start(new AgentStartRequest(writer, Map.of("prompt", "go"), CONTEXT, RUN, fence));
        assertThat(waiting.status()).isEqualTo(AgentRunStatus.WAITING);
        int guardedBefore = counting.guarded.get();
        calls.clear();

        AgentRunState done = approvalRuntime(List.of(reply("done")), store, calls, counting)
                .continueTool(writer, waiting, (pending, request, context) -> ToolCallResult.success(Map.of("ok", true)),
                        CONTEXT);

        assertThat(done.status()).isEqualTo(AgentRunStatus.COMPLETED);
        assertThat(counting.guarded.get()).isGreaterThan(guardedBefore);
        assertThat(counting.writers).allSatisfy(used -> assertThat(used).isEqualTo(fence));
        assertThat(calls).isNotEmpty().allSatisfy(call ->
                assertThat(call.writer()).isEqualTo(new ExternalCallBoundary.Writer(RUN, fence)));

        // Unfenced: the same continuation by a new engine neither guards its saves nor carries a writer.
        CountingFencing unfencedCounting = new CountingFencing(kind.create());
        EmbeddedFixtures.RecordingStore unfencedStore = new EmbeddedFixtures.RecordingStore();
        List<ExternalCallBoundary.Call> unfencedCalls = new CopyOnWriteArrayList<>();
        AgentRunState unfencedWait = approvalRuntime(List.of(new ModelResponse(Message.assistant("write it"),
                        List.of(new ModelToolCall("provider-1", "write", Map.of("value", "x"))), "tool_use",
                        ModelUsage.zero(), Map.of())), unfencedStore, unfencedCalls, unfencedCounting)
                .start(AgentStartRequest.of(writer, Map.of("prompt", "go"), CONTEXT));
        approvalRuntime(List.of(reply("done")), unfencedStore, unfencedCalls, unfencedCounting)
                .continueTool(writer, unfencedWait, (pending, request, context) -> ToolCallResult.success(Map.of()),
                        CONTEXT);
        assertThat(unfencedCounting.guarded).hasValue(0);
        assertThat(unfencedCalls).isNotEmpty().allSatisfy(call -> assertThat(call.writer()).isNull());
    }

    /**
     * The host hooks of a fenced run (tool-call interceptors before and after, the correction observer) run inside the
     * guarded action with the run's writer fence, so a host's evidence written from them is fenced; an unfenced run's
     * hooks run outside any guarded action.
     */
    @ParameterizedTest
    @EnumSource(Fencing.class)
    void hostHooksOfAFencedRunRunUnderItsFence(Fencing kind) {
        CountingFencing counting = new CountingFencing(kind.create());
        ActivationFence fence = takeOver(counting, "act");
        HookRecorder fenced = new HookRecorder(counting, null);
        AgentRunState run = hookRuntime(fenced, counting)
                .start(new AgentStartRequest(agent("worker", List.of("lookup"), List.of(), null),
                        Map.of("prompt", "go"), CONTEXT, RUN, fence));

        assertThat(run.status()).isEqualTo(AgentRunStatus.COMPLETED);
        assertThat(fenced.observed).containsKeys("before", "after", "correction")
                .allSatisfy((hook, writer) -> assertThat(writer).as(hook).isEqualTo(Optional.of(fence)));

        CountingFencing unfencedCounting = new CountingFencing(kind.create());
        HookRecorder unfenced = new HookRecorder(unfencedCounting, null);
        AgentRunState plain = hookRuntime(unfenced, unfencedCounting)
                .start(AgentStartRequest.of(agent("worker", List.of("lookup"), List.of(), null),
                        Map.of("prompt", "go"), CONTEXT));

        assertThat(plain.status()).isEqualTo(AgentRunStatus.COMPLETED);
        assertThat(unfenced.observed).containsKeys("before", "after", "correction")
                .allSatisfy((hook, writer) -> assertThat(writer).as(hook).isEmpty());
        assertThat(unfencedCounting.guarded).hasValue(0);
    }

    /**
     * A holder taken over while its tool runs records nothing more from its hooks: the interceptor's {@code after} is
     * refused before it runs, the run fails for that holder with {@code ACTIVATION_FENCED}, and no correction progress is
     * recorded.
     */
    @ParameterizedTest
    @EnumSource(Fencing.class)
    void hooksOfAStaleHolderRecordNothing(Fencing kind) {
        CountingFencing counting = new CountingFencing(kind.create());
        ActivationFence a = takeOver(counting, "act");
        HookRecorder recorder = new HookRecorder(counting, () -> takeOver(counting, "act"));

        assertThatThrownBy(() -> hookRuntime(recorder, counting)
                .start(new AgentStartRequest(agent("worker", List.of("lookup"), List.of(), null),
                        Map.of("prompt", "go"), CONTEXT, RUN, a)))
                .isInstanceOf(ActivationFencedException.class);

        assertThat(recorder.observed).containsOnlyKeys("before");
        assertThat(counting.fence("tenant", RUN).orElseThrow().token()).isGreaterThan(a.token());
    }

    /** The same definition and input reattach to the existing run; a different input under that id is a conflict. */
    @Test
    void idempotentStartReturnsTheRunOrRefusesAConflict() {
        Harness harness = new Harness(null, Fencing.IN_MEMORY);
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

    /** The port's default {@code requireCurrent} is the guarded action's check alone. */
    @Test
    void requireCurrentRefusesAStaleWriterThroughThePortDefault() {
        ForwardingFencing fencing = new ForwardingFencing(new InMemoryActivationFencing());
        ActivationFence a = takeOver(fencing, "act");
        fencing.requireCurrent("tenant", RUN, a);
        ActivationFence b = takeOver(fencing, "act");

        assertThatThrownBy(() -> fencing.requireCurrent("tenant", RUN, a))
                .isInstanceOf(ActivationFencedException.class);
        fencing.requireCurrent("tenant", RUN, b);
    }

    /** Helper: one holder's takeover of the child run, from whatever fence is current. */
    static ActivationFence takeOver(ActivationFencing fencing, String activation) {
        Optional<ActivationFence> current = fencing.fence("tenant", RUN);
        ActivationFence next = ActivationFence.next(current, activation);
        assertThat(fencing.takeOver("tenant", RUN, current, next)).isTrue();
        return next;
    }

    /**
     * Fixture Factory: a runtime whose interceptor requires approval for the tool {@code write}, so a run suspends on it,
     * with a boundary that records every call.
     */
    private static EmbeddedAgentRuntime approvalRuntime(List<ModelResponse> responses, EmbeddedFixtures.RecordingStore store,
                                                        List<ExternalCallBoundary.Call> calls, ActivationFencing fencing) {
        ToolCallInterceptor approval = new ToolCallInterceptor() {
            /** Policy: the write tool needs approval; nothing else is called. */
            @Override public ToolCallDecision before(ToolCallRequest request, ExecutionContext context) {
                return request.toolName().equals("write")
                        ? ToolCallDecision.requireApproval(request.arguments(), "approval", Map.of())
                        : ToolCallDecision.allow(request.arguments());
            }

            /** Result policy: unchanged. */
            @Override public ToolCallResult after(ToolCallRequest request, ToolCallResult result, ExecutionContext context) {
                return result;
            }
        };
        ExternalCallBoundary recording = new ExternalCallBoundary() {
            /** Recording boundary: notes the call, then invokes it once. */
            @Override public <T> T invoke(Call call, Supplier<T> invocation) {
                calls.add(call);
                return invocation.get();
            }
        };
        return new EmbeddedAgentRuntime(new StaticProviderRegistry().registerModel("model",
                new ScriptedModelProvider(responses)),
                tools(Map.of("write", (request, context) -> { throw new AssertionError("approval-gated tool sent"); })),
                null, (cost, context) -> com.unfurl.foundry.substrate.guardrail.GuardrailDecision.allow(),
                (tool, args, context) -> com.unfurl.foundry.substrate.guardrail.PermissionDecision.allow(),
                (event, context) -> { }, new PromptAssembler(), new DataReferenceResolver(), new AgentDefinitionValidator(),
                store, Map.of(), new ToolCallInterceptorChain(List.of(approval)), null, null, recording,
                ModelRequestProjector.identity(), CorrectionProgressObserver.noop(), null, InputPolicyRegistry.none(),
                fencing);
    }

    /**
     * Fixture Factory: a runtime whose model calls the tool {@code lookup} once and then replies, with the recorder's
     * interceptor and correction observer bound and a pass-through boundary.
     */
    private static EmbeddedAgentRuntime hookRuntime(HookRecorder recorder, ActivationFencing fencing) {
        ExternalCallBoundary direct = new ExternalCallBoundary() {
            /** Pass-through boundary: invokes the call once. */
            @Override public <T> T invoke(Call call, Supplier<T> invocation) {
                return invocation.get();
            }
        };
        return new EmbeddedAgentRuntime(new StaticProviderRegistry().registerModel("model",
                new ScriptedModelProvider(List.of(new ModelResponse(Message.assistant("look"),
                        List.of(new ModelToolCall("provider-1", "lookup", Map.of())), "tool_use", ModelUsage.zero(),
                        Map.of()), reply("done")))),
                tools(Map.of("lookup", (request, context) -> {
                    recorder.duringTool.run();
                    return ToolCallResult.success(Map.of("found", true));
                })),
                null, (cost, context) -> com.unfurl.foundry.substrate.guardrail.GuardrailDecision.allow(),
                (tool, args, context) -> com.unfurl.foundry.substrate.guardrail.PermissionDecision.allow(),
                (event, context) -> { }, new PromptAssembler(), new DataReferenceResolver(), new AgentDefinitionValidator(),
                new EmbeddedFixtures.RecordingStore(), Map.of(), new ToolCallInterceptorChain(List.of(recorder)), null, null,
                direct, ModelRequestProjector.identity(), recorder::correction, null, InputPolicyRegistry.none(), fencing);
    }

    /**
     * Recording interceptor and correction observer: notes, for each hook the engine calls, the writer fence of the
     * guarded action it ran inside (empty when it ran outside one); {@code duringTool} runs while the tool executes.
     */
    static final class HookRecorder implements ToolCallInterceptor {
        final Map<String, Optional<ActivationFence>> observed = new java.util.concurrent.ConcurrentHashMap<>();
        final Runnable duringTool;
        private final CountingFencing fencing;

        HookRecorder(CountingFencing fencing, Runnable duringTool) {
            this.fencing = fencing;
            this.duringTool = duringTool == null ? () -> { } : duringTool;
        }

        /** Interceptor: records the guarded scope, then allows the call unchanged. */
        @Override public ToolCallDecision before(ToolCallRequest request, ExecutionContext context) {
            observed.put("before", Optional.ofNullable(fencing.inside.get()));
            return ToolCallDecision.allow(request.arguments());
        }

        /** Interceptor: records the guarded scope, then returns the result unchanged. */
        @Override public ToolCallResult after(ToolCallRequest request, ToolCallResult result, ExecutionContext context) {
            observed.put("after", Optional.ofNullable(fencing.inside.get()));
            return result;
        }

        /** Correction observer: records the guarded scope of the progress save. */
        void correction(com.unfurl.foundry.substrate.ports.CorrectionProgress progress, ExecutionContext context) {
            observed.put("correction", Optional.ofNullable(fencing.inside.get()));
        }
    }

    /**
     * Decorator: a fencing implementation other than {@link InMemoryActivationFencing}, forwarding the port's abstract
     * operations and inheriting {@code requireCurrent} from the port's default, as a durable host's store may.
     */
    record ForwardingFencing(ActivationFencing delegate) implements ActivationFencing {
        /** Forwards the fence query. */
        @Override public Optional<ActivationFence> fence(String tenantId, String runId) {
            return delegate.fence(tenantId, runId);
        }

        /** Forwards the takeover compare-and-set. */
        @Override public boolean takeOver(String tenantId, String runId, Optional<ActivationFence> expected, ActivationFence next) {
            return delegate.takeOver(tenantId, runId, expected, next);
        }

        /** Forwards the guarded action. */
        @Override public <T> T whileCurrent(String tenantId, String runId, ActivationFence writer, Supplier<T> action) {
            return delegate.whileCurrent(tenantId, runId, writer, action);
        }
    }

    /**
     * Recording Decorator: counts guarded actions and the writers they ran for, and exposes the writer of the guarded
     * action the current thread is inside (null outside one).
     */
    static final class CountingFencing implements ActivationFencing {
        final AtomicInteger guarded = new AtomicInteger();
        final List<ActivationFence> writers = new CopyOnWriteArrayList<>();
        final ThreadLocal<ActivationFence> inside = new ThreadLocal<>();
        private final ActivationFencing delegate;

        CountingFencing(ActivationFencing delegate) {
            this.delegate = delegate;
        }

        /** Forwards the fence query. */
        @Override public Optional<ActivationFence> fence(String tenantId, String runId) {
            return delegate.fence(tenantId, runId);
        }

        /** Forwards the takeover compare-and-set. */
        @Override public boolean takeOver(String tenantId, String runId, Optional<ActivationFence> expected, ActivationFence next) {
            return delegate.takeOver(tenantId, runId, expected, next);
        }

        /** Records the writer, then forwards the guarded action. */
        @Override public <T> T whileCurrent(String tenantId, String runId, ActivationFence writer, Supplier<T> action) {
            guarded.incrementAndGet();
            writers.add(writer);
            return delegate.whileCurrent(tenantId, runId, writer, () -> {
                ActivationFence outer = inside.get();
                inside.set(writer);
                try {
                    return action.get();
                } finally {
                    if (outer == null) inside.remove();
                    else inside.set(outer);
                }
            });
        }
    }

    /** Test Harness: a runtime whose boundary, provider and event sink pause holder A at one point. */
    static final class Harness {
        final AtomicInteger sends = new AtomicInteger();
        final CountDownLatch reached = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final ActivationFencing fencing;
        final List<ExternalCallBoundary.Call> calls = new CopyOnWriteArrayList<>();
        final EmbeddedFixtures.RecordingStore store = new EmbeddedFixtures.RecordingStore();
        final EmbeddedAgentRuntime runtime;
        private final Pause pause;

        Harness(Pause pause, Fencing kind) {
            this.pause = pause;
            this.fencing = kind.create();
            ExternalCallBoundary boundary = new ExternalCallBoundary() {
                @Override public <T> T invoke(Call call, Supplier<T> invocation) {
                    calls.add(call);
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
