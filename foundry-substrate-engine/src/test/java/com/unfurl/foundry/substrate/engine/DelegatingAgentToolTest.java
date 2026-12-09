package com.unfurl.foundry.substrate.engine;

import com.unfurl.foundry.substrate.agent.AgentDefinition;
import com.unfurl.foundry.substrate.agent.AgentToolRef;
import com.unfurl.foundry.substrate.agent.DelegationPolicy;
import com.unfurl.foundry.substrate.delegation.AgentDelegationRequest;
import com.unfurl.foundry.substrate.delegation.AgentDelegationResult;
import com.unfurl.foundry.substrate.events.AgentEventType;
import com.unfurl.foundry.substrate.model.Message;
import com.unfurl.foundry.substrate.model.ModelRequest;
import com.unfurl.foundry.substrate.model.ModelResponse;
import com.unfurl.foundry.substrate.model.ModelToolCall;
import com.unfurl.foundry.substrate.model.ModelUsage;
import com.unfurl.foundry.substrate.ports.AgentDelegate;
import com.unfurl.foundry.substrate.ports.InputPolicyRegistry;
import com.unfurl.foundry.substrate.ports.ModelProvider;
import com.unfurl.foundry.substrate.ports.ToolCallRequest;
import com.unfurl.foundry.substrate.ports.ToolCallResult;
import com.unfurl.foundry.substrate.ports.ToolCallScope;
import com.unfurl.foundry.substrate.runstate.AgentRunStatus;
import com.unfurl.substrate.policy.ExecutionContext;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static com.unfurl.foundry.substrate.engine.EmbeddedFixtures.agent;
import static com.unfurl.foundry.substrate.engine.EmbeddedFixtures.reply;
import static com.unfurl.foundry.substrate.engine.EmbeddedFixtures.runtime;
import static com.unfurl.foundry.substrate.engine.EmbeddedFixtures.tools;
import static org.assertj.core.api.Assertions.assertThat;

/** The agent-tool Adapter: activation identity, depth, takeover, events and the fencing rows through a tool call. */
class DelegatingAgentToolTest {
    private static final ExecutionContext CONTEXT = new ExecutionContext("tenant", "user", List.of(),
            List.of("read"), "corr", null, Map.of(), Map.of());
    private final AgentDefinition worker = agent("worker", List.of(), List.of(), null);
    private final AtomicInteger workerSends = new AtomicInteger();
    private final List<ExecutionContext> workerContexts = new CopyOnWriteArrayList<>();
    private final InMemoryActivationFencing fencing = new InMemoryActivationFencing();
    private final EmbeddedFixtures.RecordingStore store = new EmbeddedFixtures.RecordingStore();
    private final EmbeddedFixtures.RecordingSink sink = new EmbeddedFixtures.RecordingSink();

    /** A request without the engine's tool-call scope is refused and takes nothing over. */
    @Test
    void refusesACallWithoutToolCallScope() {
        ToolCallResult result = tool(new DelegationPolicy(1), delegate())
                .execute(new ToolCallRequest("p1", "agent:worker@1", Map.of("prompt", "x"), Map.of()), CONTEXT);
        assertThat(result.errorCode()).isEqualTo("TOOL_CALL_SCOPE_MISSING");
        assertThat(workerSends).hasValue(0);
    }

    /** A call beyond the supervisor's depth is refused before any takeover or start. */
    @Test
    void refusesBeyondMaxDepthBeforeAnyStart() {
        ExecutionContext deep = new ExecutionContext("tenant", "user", List.of(), List.of(), null, null, Map.of(),
                Map.of(DelegatingAgentTool.DEPTH_KEY, 1));
        ToolCallScope scope = scope("call-1");
        ToolCallResult result = tool(new DelegationPolicy(1), delegate()).execute(request(scope, "p1"), deep);
        assertThat(result.errorCode()).isEqualTo("DELEGATION_DEPTH_EXCEEDED");
        assertThat(fencing.fence("tenant", DelegatingAgentTool.childRunId("tenant",
                DelegatingAgentTool.activationId(scope)))).isEmpty();
        assertThat(workerSends).hasValue(0);
    }

    /** The worker receives the arguments as its input and the next depth; the result is the worker's output. */
    @Test
    void runsTheWorkerWithItsOwnInputAtTheNextDepth() {
        ToolCallResult result = tool(new DelegationPolicy(2), delegate()).execute(request(scope("call-1"), "p1"), CONTEXT);
        assertThat(result.success()).isTrue();
        assertThat(result.output()).isNotNull();
        assertThat(store.runs.values()).singleElement().satisfies(run -> {
            assertThat(run.agentInput()).isEqualTo(Map.of("prompt", "hello"));
            assertThat(run.runId()).startsWith("child-");
        });
        assertThat(workerContexts).singleElement()
                .satisfies(context -> assertThat(context.metadata()).containsEntry(DelegatingAgentTool.DEPTH_KEY, 1));
    }

    /** Two calls in one phase with the same provider id are two attempts: two activations and two children. */
    @Test
    void repeatedProviderCallIdStartsSeparateChildren() {
        DelegatingAgentTool tool = tool(new DelegationPolicy(1), delegate());
        assertThat(tool.execute(request(scope("attempt-1"), "same-provider-id"), CONTEXT).success()).isTrue();
        assertThat(tool.execute(request(scope("attempt-2"), "same-provider-id"), CONTEXT).success()).isTrue();
        assertThat(store.runs).hasSize(2);
        assertThat(store.runs.keySet()).noneMatch(runId -> runId.contains("same-provider-id"));
        assertThat(workerSends).hasValue(2);
    }

    /** The same tool attempt again (a continuation) reattaches to its child without sending again. */
    @Test
    void sameAttemptReattachesToTheSameChild() {
        DelegatingAgentTool tool = tool(new DelegationPolicy(1), delegate());
        ToolCallScope scope = scope("attempt-1");
        ToolCallResult first = tool.execute(request(scope, "p1"), CONTEXT);
        ToolCallResult again = tool.execute(request(scope, "p1"), CONTEXT);
        assertThat(again.output()).isEqualTo(first.output());
        assertThat(store.runs).hasSize(1);
        assertThat(workerSends).hasValue(1);
        assertThat(fencing.fence("tenant", DelegatingAgentTool.childRunId("tenant",
                DelegatingAgentTool.activationId(scope)))).get().extracting(f -> f.token()).isEqualTo(2L);
    }

    /** Ids follow the documented derivation; events carry only identities on the supervisor's run and phase. */
    @Test
    void identitiesAndEventsFollowTheDesign() throws Exception {
        ToolCallScope scope = scope("attempt-9");
        tool(new DelegationPolicy(1), delegate()).execute(request(scope, "p1"), CONTEXT);
        String activationId = "sup-run/plan/attempt-9";
        String expectedChild = "child-" + Base64.getUrlEncoder().withoutPadding().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(("tenant\n" + activationId).getBytes(StandardCharsets.UTF_8)));
        assertThat(DelegatingAgentTool.activationId(scope)).isEqualTo(activationId);
        assertThat(DelegatingAgentTool.childRunId("tenant", activationId)).isEqualTo(expectedChild);
        assertThat(DelegatingAgentTool.childRunId(null, activationId)).isNotEqualTo(expectedChild);
        var delegation = sink.events.stream().filter(e -> e.eventType().name().startsWith("DELEGATION")).toList();
        assertThat(delegation).extracting(e -> e.eventType())
                .containsExactly(AgentEventType.DELEGATION_STARTED, AgentEventType.DELEGATION_COMPLETED);
        assertThat(delegation).allSatisfy(event -> {
            assertThat(event.agentId()).isEqualTo("sup");
            assertThat(event.runId()).isEqualTo("sup-run");
            assertThat(event.phaseId()).isEqualTo("plan");
            assertThat(event.payload()).containsEntry("workerRef", "worker@1")
                    .containsEntry("childRunId", expectedChild).containsEntry("activationId", activationId)
                    .doesNotContainKey("prompt");
        });
        assertThat(delegation.get(1).payload()).containsEntry("outcome", "SUCCEEDED");
    }

    /** P1 through the tool: A took over but is paused before starting; B takes over and runs; A is fenced. */
    @Test
    void p1ThroughTheToolFencesTheStaleCall() throws Exception {
        CountDownLatch reached = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AgentDelegate real = delegate();
        AgentDelegate pausing = (request, context) -> {
            if (Thread.currentThread().getName().equals("holder-A")) {
                reached.countDown();
                await(release);
            }
            return real.invoke(request, context);
        };
        DelegatingAgentTool tool = tool(new DelegationPolicy(1), pausing);
        ToolCallScope scope = scope("attempt-1");
        CompletableFuture<ToolCallResult> a = inThread("holder-A", () -> tool.execute(request(scope, "p1"), CONTEXT));
        assertThat(reached.await(10, TimeUnit.SECONDS)).isTrue();
        ToolCallResult b = tool.execute(request(scope, "p1"), CONTEXT);
        release.countDown();

        assertThat(b.success()).isTrue();
        assertThat(a.get(10, TimeUnit.SECONDS).errorCode()).isEqualTo("ACTIVATION_FENCED");
        assertThat(workerSends).hasValue(1);
    }

    /** P4 through the tool: A is past confirmation in the worker's send; B adopts the run unresolved; one send. */
    @Test
    void p4ThroughTheToolSendsOnceAndFabricatesNothing() throws Exception {
        CountDownLatch reached = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ModelProvider pausing = new ModelProvider() {
            @Override public ModelResponse complete(ModelRequest request, ExecutionContext context) {
                if (Thread.currentThread().getName().equals("holder-A")) {
                    reached.countDown();
                    await(release);
                }
                workerSends.incrementAndGet();
                return reply("done");
            }
        };
        EmbeddedAgentRuntime workerRuntime = runtime(pausing, tools(Map.of()), sink, store,
                ExternalCallBoundary.direct(), InputPolicyRegistry.none(), fencing);
        DelegatingAgentTool tool = tool(new DelegationPolicy(1), new SequentialAgentDelegate(
                (id, version, context) -> Optional.of(worker), workerRuntime));
        ToolCallScope scope = scope("attempt-1");
        CompletableFuture<ToolCallResult> a = inThread("holder-A", () -> tool.execute(request(scope, "p1"), CONTEXT));
        assertThat(reached.await(10, TimeUnit.SECONDS)).isTrue();
        ToolCallResult b = tool.execute(request(scope, "p1"), CONTEXT);
        release.countDown();

        assertThat(b.errorCode()).isEqualTo("CHILD_OUTCOME_UNRESOLVED");
        assertThat(a.get(10, TimeUnit.SECONDS).errorCode()).isEqualTo("ACTIVATION_FENCED");
        assertThat(workerSends).hasValue(1);
        assertThat(store.runs.values()).singleElement().extracting(run -> run.status()).isEqualTo(AgentRunStatus.RUNNING);
    }

    /** End to end: a supervisor's tool loop calls its agent tool, and the worker's output returns to the supervisor. */
    @Test
    void supervisorToolLoopDelegatesToTheWorker() {
        AtomicInteger supervisorTurns = new AtomicInteger();
        ModelProvider supervisorModel = new ModelProvider() {
            @Override public ModelResponse complete(ModelRequest request, ExecutionContext context) {
                return supervisorTurns.incrementAndGet() == 1
                        ? new ModelResponse(Message.assistant("delegating"),
                        List.of(new ModelToolCall("provider-1", "agent:worker@1", Map.of("prompt", "sub-task"))),
                        "tool_use", ModelUsage.zero(), Map.of())
                        : reply("final");
            }
        };
        EmbeddedAgentRuntime workerRuntime = runtime(workerModel(), tools(Map.of()), sink, store,
                ExternalCallBoundary.direct(), InputPolicyRegistry.none(), fencing);
        AgentDefinition supervisor = agent("sup", List.of("agent:worker@1"), List.of(), new DelegationPolicy(1));
        DelegatingAgentTool agentTool = new DelegatingAgentTool("sup", AgentToolRef.parse("agent:worker@1"),
                supervisor.delegationPolicy(), new SequentialAgentDelegate((id, v, c) -> Optional.of(worker), workerRuntime),
                fencing, sink);
        EmbeddedAgentRuntime supervisorRuntime = runtime(supervisorModel, tools(Map.of("agent:worker@1", agentTool)),
                sink, new EmbeddedFixtures.RecordingStore(), ExternalCallBoundary.direct(), InputPolicyRegistry.none(),
                fencing);

        var run = supervisorRuntime.start(supervisor, Map.of("prompt", "task"), CONTEXT);

        assertThat(run.status()).isEqualTo(AgentRunStatus.COMPLETED);
        assertThat(run.phases().get("work").toolCalls()).singleElement()
                .satisfies(call -> assertThat(call.errorCode()).isNull());
        assertThat(store.runs.values()).singleElement().satisfies(child -> {
            assertThat(child.agentInput()).isEqualTo(Map.of("prompt", "sub-task"));
            assertThat(child.status()).isEqualTo(AgentRunStatus.COMPLETED);
        });
        assertThat(sink.events).extracting(e -> e.eventType()).contains(AgentEventType.DELEGATION_STARTED,
                AgentEventType.DELEGATION_COMPLETED);
    }

    /** Fixture Factory: the tool under test over the given delegate, with the test's fencing and sink. */
    private DelegatingAgentTool tool(DelegationPolicy policy, AgentDelegate delegate) {
        return new DelegatingAgentTool("sup", AgentToolRef.parse("agent:worker@1"), policy, delegate, fencing, sink);
    }

    /** Fixture Factory: the real delegate over an embedded worker runtime sharing the test's fencing. */
    private AgentDelegate delegate() {
        EmbeddedAgentRuntime workerRuntime = runtime(workerModel(), tools(Map.of()), sink, store,
                ExternalCallBoundary.direct(), InputPolicyRegistry.none(), fencing);
        AgentDelegate real = new SequentialAgentDelegate((id, version, context) -> Optional.of(worker), workerRuntime);
        return (AgentDelegationRequest request, ExecutionContext context) -> {
            workerContexts.add(context);
            AgentDelegationResult result = real.invoke(request, context);
            return result;
        };
    }

    /** Fixture: the worker's model, counting sends. */
    private ModelProvider workerModel() {
        return new ModelProvider() {
            @Override public ModelResponse complete(ModelRequest request, ExecutionContext context) {
                workerSends.incrementAndGet();
                return reply("worker done");
            }
        };
    }

    /** Fixture Factory: the engine's scope of one tool attempt of the supervisor's phase "plan". */
    private static ToolCallScope scope(String toolCallId) {
        return new ToolCallScope("tenant", "sup-run", "plan", toolCallId);
    }

    /** Fixture Factory: a tool request carrying the engine scope and a provider correlation id. */
    private static ToolCallRequest request(ToolCallScope scope, String providerCallId) {
        return new ToolCallRequest(providerCallId, "agent:worker@1", Map.of("prompt", "hello"), scope.metadata());
    }

    /** Helper: awaits a latch or fails the test thread. */
    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("never released");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
        }
    }

    /** Helper: runs an action on a named thread. */
    private static <T> CompletableFuture<T> inThread(String name, java.util.function.Supplier<T> action) {
        CompletableFuture<T> result = new CompletableFuture<>();
        new Thread(() -> {
            try {
                result.complete(action.get());
            } catch (Throwable failure) {
                result.completeExceptionally(failure);
            }
        }, name).start();
        return result;
    }
}
