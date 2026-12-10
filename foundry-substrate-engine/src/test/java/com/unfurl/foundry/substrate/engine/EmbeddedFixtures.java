package com.unfurl.foundry.substrate.engine;

import com.unfurl.foundry.substrate.agent.AgentDefinition;
import com.unfurl.foundry.substrate.agent.AgentDefinitionValidator;
import com.unfurl.foundry.substrate.agent.AgentPhase;
import com.unfurl.foundry.substrate.agent.BudgetPolicy;
import com.unfurl.foundry.substrate.agent.DelegationPolicy;
import com.unfurl.foundry.substrate.model.Message;
import com.unfurl.foundry.substrate.model.ModelResponse;
import com.unfurl.foundry.substrate.model.ModelUsage;
import com.unfurl.foundry.substrate.ports.AgentEventSink;
import com.unfurl.foundry.substrate.ports.CorrectionProgressObserver;
import com.unfurl.foundry.substrate.ports.InputPolicyRegistry;
import com.unfurl.foundry.substrate.ports.ModelProvider;
import com.unfurl.foundry.substrate.ports.ModelRequestProjector;
import com.unfurl.foundry.substrate.ports.ToolCallInterceptorChain;
import com.unfurl.foundry.substrate.ports.ToolExecutor;
import com.unfurl.foundry.substrate.ports.ToolRegistry;
import com.unfurl.foundry.substrate.prompt.PromptAssembler;
import com.unfurl.foundry.substrate.resolver.DataReferenceResolver;
import com.unfurl.foundry.substrate.runstate.AgentRunState;
import com.unfurl.foundry.substrate.testing.StaticProviderRegistry;
import com.unfurl.substrate.policy.ExecutionContext;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/** Test Fixture Factory: embedded runtimes, agents and recording ports shared by the slice-8 engine tests. */
final class EmbeddedFixtures {
    private EmbeddedFixtures() {
    }

    /** Fixture Factory: an embedded runtime over the given ports, with input policies and fencing bound. */
    static EmbeddedAgentRuntime runtime(ModelProvider provider, ToolRegistry tools, AgentEventSink sink,
                                        AgentRunStore store, ExternalCallBoundary boundary,
                                        InputPolicyRegistry policies, com.unfurl.foundry.substrate.ports.ActivationFencing fencing) {
        return new EmbeddedAgentRuntime(new StaticProviderRegistry().registerModel("model", provider), tools, null,
                (cost, context) -> com.unfurl.foundry.substrate.guardrail.GuardrailDecision.allow(),
                (tool, args, context) -> com.unfurl.foundry.substrate.guardrail.PermissionDecision.allow(),
                sink, new PromptAssembler(), new DataReferenceResolver(), new AgentDefinitionValidator(), store,
                Map.of(), ToolCallInterceptorChain.empty(), null, null, boundary, ModelRequestProjector.identity(),
                CorrectionProgressObserver.noop(), null, policies, fencing);
    }

    /** Fixture Factory: a one-phase agent that calls the model once and may use the given tools. */
    static AgentDefinition agent(String id, List<String> tools, List<String> inputPolicies, DelegationPolicy delegation) {
        return new AgentDefinition(id, "1", Map.of(),
                List.of(new AgentPhase("work", null, "model", tools, null, Map.of("prompt", "$.agent.input.prompt"),
                        Map.of(), List.of(), tools.isEmpty() ? 0 : 2)),
                List.of(), Map.of("type", "object"), "model", tools, BudgetPolicy.none(), List.of(),
                inputPolicies, delegation);
    }

    /** Fixture Factory: an assistant reply with no tool calls. */
    static ModelResponse reply(String text) {
        return new ModelResponse(Message.assistant(text), List.of(), "stop", ModelUsage.zero(), Map.of());
    }

    /** Fixture Factory: a tool registry over named executors. */
    static ToolRegistry tools(Map<String, ToolExecutor> executors) {
        return new ToolRegistry() {
            @Override public boolean hasTool(String toolName, ExecutionContext context) {
                return executors.containsKey(toolName);
            }

            @Override public Optional<ToolExecutor> resolveTool(String toolName, ExecutionContext context) {
                return Optional.ofNullable(executors.get(toolName));
            }
        };
    }

    /** Recording Test Double: an in-memory run store that records which thread saved which status. */
    static final class RecordingStore implements AgentRunStore {
        final ConcurrentHashMap<String, AgentRunState> runs = new ConcurrentHashMap<>();
        final List<String> saves = new CopyOnWriteArrayList<>();

        @Override public void save(AgentRunState run, ExecutionContext context) {
            runs.put(run.runId(), run);
            saves.add(Thread.currentThread().getName() + ":" + run.status());
        }

        @Override public Optional<AgentRunState> load(String runId, ExecutionContext context) {
            return Optional.ofNullable(runs.get(runId));
        }

        /** Query: saves made by a thread whose name starts with the prefix. */
        long savesBy(String threadPrefix) {
            return saves.stream().filter(save -> save.startsWith(threadPrefix)).count();
        }
    }

    /** Recording Test Double: collects every published event. */
    static final class RecordingSink implements AgentEventSink {
        final List<com.unfurl.foundry.substrate.events.AgentEvent> events = new CopyOnWriteArrayList<>();

        @Override public void publish(com.unfurl.foundry.substrate.events.AgentEvent event, ExecutionContext context) {
            events.add(event);
        }
    }
}
