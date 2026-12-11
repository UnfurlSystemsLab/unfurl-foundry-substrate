package com.unfurl.foundry.substrate.engine;

import com.unfurl.foundry.substrate.agent.AgentDefinition;
import com.unfurl.foundry.substrate.agent.AgentDefinitionValidator;
import com.unfurl.foundry.substrate.agent.AgentToolRef;
import com.unfurl.foundry.substrate.agent.DelegationPolicy;
import com.unfurl.foundry.substrate.events.AgentEvent;
import com.unfurl.foundry.substrate.events.AgentEventType;
import com.unfurl.foundry.substrate.model.Message;
import com.unfurl.foundry.substrate.model.ModelRequest;
import com.unfurl.foundry.substrate.model.ModelResponse;
import com.unfurl.foundry.substrate.model.ModelToolCall;
import com.unfurl.foundry.substrate.model.ModelUsage;
import com.unfurl.foundry.substrate.ports.CorrectionProgressObserver;
import com.unfurl.foundry.substrate.ports.InputPolicyRegistry;
import com.unfurl.foundry.substrate.ports.ModelProvider;
import com.unfurl.foundry.substrate.ports.ModelRequestProjector;
import com.unfurl.foundry.substrate.ports.ToolCallDecision;
import com.unfurl.foundry.substrate.ports.ToolCallInterceptor;
import com.unfurl.foundry.substrate.ports.ToolCallInterceptorChain;
import com.unfurl.foundry.substrate.ports.ToolCallRequest;
import com.unfurl.foundry.substrate.ports.ToolCallResult;
import com.unfurl.foundry.substrate.ports.ToolCallWait;
import com.unfurl.foundry.substrate.ports.ToolExecutor;
import com.unfurl.foundry.substrate.ports.ToolRegistry;
import com.unfurl.foundry.substrate.prompt.PromptAssembler;
import com.unfurl.foundry.substrate.resolver.DataReferenceResolver;
import com.unfurl.foundry.substrate.runstate.AgentPhaseState;
import com.unfurl.foundry.substrate.runstate.AgentRunState;
import com.unfurl.foundry.substrate.runstate.AgentRunStatus;
import com.unfurl.foundry.substrate.testing.StaticProviderRegistry;
import com.unfurl.substrate.policy.ExecutionContext;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static com.unfurl.foundry.substrate.engine.EmbeddedFixtures.agent;
import static com.unfurl.foundry.substrate.engine.EmbeddedFixtures.reply;
import static com.unfurl.foundry.substrate.engine.EmbeddedFixtures.tools;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Worker waits (substrate LLD, <em>Worker waits</em>; build-spec slice 11): a supervisor whose worker stops to wait
 * waits too, on that worker, and once the worker has finished, continuing the supervisor reattaches to the same worker.
 */
class EmbeddedWorkerWaitTest {
    private static final ExecutionContext CONTEXT = new ExecutionContext("tenant", "user", List.of(),
            List.of("read"), "corr", null, Map.of(), Map.of());

    private final InMemoryActivationFencing fencing = new InMemoryActivationFencing();
    private final EmbeddedFixtures.RecordingSink sink = new EmbeddedFixtures.RecordingSink();
    private final EmbeddedFixtures.RecordingStore workerStore = new EmbeddedFixtures.RecordingStore();
    private final AtomicInteger workerSends = new AtomicInteger();
    private final AtomicInteger writes = new AtomicInteger();
    private final AgentDefinition worker = agent("worker", List.of("write"), List.of(), null);
    private final AgentDefinition supervisor = agent("sup", List.of("agent:worker@1"), List.of(), new DelegationPolicy(2));

    /** A worker waiting for an approval suspends its supervisor's phase on the worker, with no tool result. */
    @Test
    void aWaitingWorkerSuspendsItsSupervisorOnIt() {
        Graph graph = new Graph(Set.of());
        AgentRunState waiting = graph.supervisorRuntime.start(supervisor, Map.of("prompt", "task"), CONTEXT);

        assertThat(waiting.status()).isEqualTo(AgentRunStatus.WAITING);
        AgentPhaseState phase = waiting.phases().get("work");
        AgentRunState workerRun = workerStore.runs.values().stream().findFirst().orElseThrow();
        assertThat(workerRun.status()).isEqualTo(AgentRunStatus.WAITING);
        assertThat(phase.toolCalls()).isEmpty();
        assertThat(phase.suspension()).satisfies(suspension -> {
            assertThat(suspension.isApproval()).isFalse();
            assertThat(suspension.approvalId()).isNull();
            assertThat(suspension.waitKind()).isEqualTo(ToolCallWait.WORKER);
            assertThat(suspension.waitReference()).isEqualTo(workerRun.runId());
            assertThat(suspension.toolName()).isEqualTo("agent:worker@1");
        });
        assertThat(phase.output()).containsEntry("kind", "waiting_for_worker")
                .containsEntry("childRunId", workerRun.runId())
                .containsEntry("toolCallId", phase.suspension().toolCallId());
        assertThat(eventsOf("sup")).extracting(AgentEvent::eventType)
                .contains(AgentEventType.AGENT_WAITING).doesNotContain(AgentEventType.TOOL_APPROVAL_REQUIRED,
                        AgentEventType.TOOL_COMPLETED, AgentEventType.TOOL_FAILED);
        assertThat(delegationCompleted()).singleElement().satisfies(event -> assertThat(event.payload())
                .containsEntry("outcome", "WAITING").containsEntry("workerStatus", "WAITING_FOR_APPROVAL"));
    }

    /** Continuing while the worker still waits re-suspends under the same tool-call id and starts nothing new. */
    @Test
    void continuingBeforeTheWorkerFinishesWaitsAgain() {
        Graph graph = new Graph(Set.of());
        AgentRunState waiting = graph.supervisorRuntime.start(supervisor, Map.of("prompt", "task"), CONTEXT);
        String toolCallId = waiting.phases().get("work").suspension().toolCallId();

        AgentRunState again = graph.continueSupervisor(waiting);

        assertThat(again.status()).isEqualTo(AgentRunStatus.WAITING);
        assertThat(again.phases().get("work").suspension().toolCallId()).isEqualTo(toolCallId);
        assertThat(workerStore.runs).hasSize(1);
        assertThat(workerSends).hasValue(1);
    }

    /** Once the worker has finished, continuing reattaches to the same worker and its output reaches the model. */
    @Test
    void continuingAfterTheWorkerFinishesAdoptsItsOutcome() {
        Graph graph = new Graph(Set.of());
        AgentRunState waiting = graph.supervisorRuntime.start(supervisor, Map.of("prompt", "task"), CONTEXT);
        AgentRunState workerWaiting = workerStore.runs.values().stream().findFirst().orElseThrow();
        AgentRunState workerDone = graph.workerRuntime.continueTool(worker, workerWaiting,
                (pending, request, context) -> {
                    writes.incrementAndGet();
                    return ToolCallResult.success(Map.of("written", true));
                }, CONTEXT);
        assertThat(workerDone.status()).isEqualTo(AgentRunStatus.COMPLETED);

        AgentRunState done = graph.continueSupervisor(waiting);

        assertThat(done.status()).isEqualTo(AgentRunStatus.COMPLETED);
        assertThat(done.phases().get("work").toolCalls()).singleElement().satisfies(call -> {
            assertThat(call.toolName()).isEqualTo("agent:worker@1");
            assertThat(call.errorCode()).isNull();
            assertThat(call.result()).isNotEmpty();
        });
        assertThat(graph.supervisorRequests.getLast().messages()).anySatisfy(message ->
                assertThat(message.content()).contains("worker done"));
        assertThat(workerStore.runs).hasSize(1);
        assertThat(workerSends).hasValue(2);
        assertThat(writes).hasValue(1);
    }

    /** A supervisor of a supervisor waits in turn, with the inner supervisor's status WAITING_FOR_WORKER. */
    @Test
    void aSupervisorOfASupervisorWaitsInTurn() {
        Graph graph = new Graph(Set.of());
        AgentDefinition top = agent("top", List.of("agent:sup@1"), List.of(), new DelegationPolicy(2));
        EmbeddedFixtures.RecordingStore midStore = new EmbeddedFixtures.RecordingStore();
        EmbeddedAgentRuntime midRuntime = runtime(graph.supervisorModel(), toolsOf("agent:worker@1",
                new DelegatingAgentTool("sup", AgentToolRef.parse("agent:worker@1"), supervisor.delegationPolicy(),
                        new SequentialAgentDelegate((id, v, c) -> Optional.of(worker), graph.workerRuntime), fencing, sink)),
                midStore, ToolCallInterceptorChain.empty());
        DelegatingAgentTool topTool = new DelegatingAgentTool("top", AgentToolRef.parse("agent:sup@1"),
                top.delegationPolicy(), new SequentialAgentDelegate((id, v, c) -> Optional.of(supervisor), midRuntime),
                fencing, sink);
        EmbeddedAgentRuntime topRuntime = runtime(scripted("agent:sup@1"), toolsOf("agent:sup@1", topTool),
                new EmbeddedFixtures.RecordingStore(), ToolCallInterceptorChain.empty());

        AgentRunState waiting = topRuntime.start(top, Map.of("prompt", "task"), CONTEXT);

        AgentRunState mid = midStore.runs.values().stream().findFirst().orElseThrow();
        assertThat(waiting.status()).isEqualTo(AgentRunStatus.WAITING);
        assertThat(waiting.phases().get("work").suspension().waitReference()).isEqualTo(mid.runId());
        assertThat(mid.status()).isEqualTo(AgentRunStatus.WAITING);
        assertThat(delegationCompleted()).filteredOn(event -> event.agentId().equals("top")).singleElement()
                .satisfies(event -> assertThat(event.payload()).containsEntry("workerStatus", "WAITING_FOR_WORKER"));
    }

    /** An agent tool approved first and then waiting on its worker suspends as a worker wait keeping the approval id. */
    @Test
    void anApprovedAgentToolWhoseWorkerWaitsSuspendsOnTheWorker() {
        Graph graph = new Graph(Set.of("agent:worker@1"));
        AgentRunState approval = graph.supervisorRuntime.start(supervisor, Map.of("prompt", "task"), CONTEXT);
        assertThat(approval.phases().get("work").suspension().isApproval()).isTrue();
        assertThat(workerStore.runs).isEmpty();

        AgentRunState onWorker = graph.continueSupervisor(approval);

        assertThat(onWorker.status()).isEqualTo(AgentRunStatus.WAITING);
        assertThat(onWorker.phases().get("work").suspension()).satisfies(suspension -> {
            assertThat(suspension.isApproval()).isFalse();
            assertThat(suspension.waitKind()).isEqualTo(ToolCallWait.WORKER);
            assertThat(suspension.toolCallId()).isEqualTo(approval.phases().get("work").suspension().toolCallId());
            assertThat(suspension.requestMetadata()).containsEntry("approvalId", "approval-agent:worker@1");
        });
    }

    /** A wait of a kind the engine does not know is the failure it already is, never a suspension. */
    @Test
    void aWaitOfAnUnknownKindFailsTheCall() {
        ToolExecutor other = (request, context) -> ToolCallResult.waiting(new ToolCallWait("BATCH_JOB", "job-1", Map.of()));
        AgentDefinition agent = agent("agent", List.of("job"), List.of(), null);
        EmbeddedAgentRuntime runtime = runtime(scripted("job"), toolsOf("job", other),
                new EmbeddedFixtures.RecordingStore(), ToolCallInterceptorChain.empty());

        AgentRunState run = runtime.start(agent, Map.of("prompt", "task"), CONTEXT);

        assertThat(run.status()).isEqualTo(AgentRunStatus.FAILED);
        assertThat(run.phases().get("work").errorCode()).isEqualTo(ToolCallResult.TOOL_WAITING);
        assertThat(run.phases().get("work").suspension()).isNull();
    }

    /** The supervisor's events, in order. */
    private List<AgentEvent> eventsOf(String agentId) {
        return sink.events.stream().filter(event -> agentId.equals(event.agentId())).toList();
    }

    /** Every DELEGATION_COMPLETED event published. */
    private List<AgentEvent> delegationCompleted() {
        return sink.events.stream().filter(event -> event.eventType() == AgentEventType.DELEGATION_COMPLETED).toList();
    }

    /** Fixture Factory: a model that first calls {@code toolName}, then replies "final". */
    private static ModelProvider scripted(String toolName) {
        AtomicInteger turns = new AtomicInteger();
        return new ModelProvider() {
            @Override public ModelResponse complete(ModelRequest request, ExecutionContext context) {
                return turns.incrementAndGet() == 1
                        ? new ModelResponse(Message.assistant("calling"),
                        List.of(new ModelToolCall("provider-1", toolName, Map.of("prompt", "sub-task"))),
                        "tool_use", ModelUsage.zero(), Map.of())
                        : reply("final");
            }
        };
    }

    /** Fixture Factory: a registry with one named executor. */
    private static ToolRegistry toolsOf(String name, ToolExecutor executor) {
        return tools(Map.of(name, executor));
    }

    /** Fixture Factory: an embedded runtime with an interceptor chain, the test's sink and fencing. */
    private EmbeddedAgentRuntime runtime(ModelProvider provider, ToolRegistry tools, EmbeddedFixtures.RecordingStore store,
                                         ToolCallInterceptorChain chain) {
        return new EmbeddedAgentRuntime(new StaticProviderRegistry().registerModel("model", provider), tools, null,
                (cost, context) -> com.unfurl.foundry.substrate.guardrail.GuardrailDecision.allow(),
                (tool, args, context) -> com.unfurl.foundry.substrate.guardrail.PermissionDecision.allow(),
                sink, new PromptAssembler(), new DataReferenceResolver(), new AgentDefinitionValidator(), store,
                Map.of(), chain, null, null, ExternalCallBoundary.direct(), ModelRequestProjector.identity(),
                CorrectionProgressObserver.noop(), null, InputPolicyRegistry.none(), fencing);
    }

    /** Fixture Factory: an interceptor chain requiring an approval for the named tools, once per call. */
    private static ToolCallInterceptorChain approvalFor(Set<String> toolNames) {
        return new ToolCallInterceptorChain(List.of(new ToolCallInterceptor() {
            @Override public ToolCallDecision before(ToolCallRequest request, ExecutionContext context) {
                return toolNames.contains(request.toolName())
                        ? ToolCallDecision.requireApproval(request.arguments(), "approval-" + request.toolName(),
                        request.metadata())
                        : ToolCallDecision.allow(request.arguments());
            }

            @Override public ToolCallResult after(ToolCallRequest request, ToolCallResult result, ExecutionContext context) {
                return result;
            }
        }));
    }

    /**
     * Test Fixture: a supervisor runtime whose agent tool delegates to a worker runtime; the worker's {@code write} tool
     * always needs an approval, and {@code supervisorApprovals} names the supervisor's tools that do.
     */
    private final class Graph {
        final List<ModelRequest> supervisorRequests = new java.util.concurrent.CopyOnWriteArrayList<>();
        final EmbeddedAgentRuntime workerRuntime;
        final DelegatingAgentTool agentTool;
        final EmbeddedAgentRuntime supervisorRuntime;
        final EmbeddedFixtures.RecordingStore supervisorStore = new EmbeddedFixtures.RecordingStore();

        Graph(Set<String> supervisorApprovals) {
            workerRuntime = runtime(workerModel(), toolsOf("write", (request, context) -> {
                writes.incrementAndGet();
                return ToolCallResult.success(Map.of("written", true));
            }), workerStore, approvalFor(Set.of("write")));
            agentTool = new DelegatingAgentTool("sup", AgentToolRef.parse("agent:worker@1"),
                    supervisor.delegationPolicy(),
                    new SequentialAgentDelegate((id, version, context) -> Optional.of(worker), workerRuntime), fencing, sink);
            supervisorRuntime = runtime(supervisorModel(), toolsOf("agent:worker@1", agentTool), supervisorStore,
                    approvalFor(supervisorApprovals));
        }

        /** The host's continuation: the retained call is executed again through the agent tool. */
        AgentRunState continueSupervisor(AgentRunState waiting) {
            return supervisorRuntime.continueTool(supervisor, waiting,
                    (pending, request, context) -> agentTool.execute(request, context), CONTEXT);
        }

        /** The supervisor's model: delegates once, then replies "final", recording every request. */
        ModelProvider supervisorModel() {
            AtomicInteger turns = new AtomicInteger();
            return new ModelProvider() {
                @Override public ModelResponse complete(ModelRequest request, ExecutionContext context) {
                    supervisorRequests.add(request);
                    return turns.incrementAndGet() == 1
                            ? new ModelResponse(Message.assistant("delegating"),
                            List.of(new ModelToolCall("provider-1", "agent:worker@1", Map.of("prompt", "sub-task"))),
                            "tool_use", ModelUsage.zero(), Map.of())
                            : reply("final");
                }
            };
        }

        /** The worker's model: calls {@code write}, then replies "worker done". */
        ModelProvider workerModel() {
            AtomicInteger turns = new AtomicInteger();
            return new ModelProvider() {
                @Override public ModelResponse complete(ModelRequest request, ExecutionContext context) {
                    workerSends.incrementAndGet();
                    return turns.incrementAndGet() == 1
                            ? new ModelResponse(Message.assistant("writing"),
                            List.of(new ModelToolCall("w-1", "write", Map.of("value", 1))), "tool_use",
                            ModelUsage.zero(), Map.of())
                            : reply("worker done");
                }
            };
        }
    }
}
