package com.unfurl.foundry.substrate.engine;

import com.unfurl.foundry.substrate.agent.AgentDefinition;
import com.unfurl.foundry.substrate.model.Message;
import com.unfurl.foundry.substrate.model.ModelRequest;
import com.unfurl.foundry.substrate.model.ModelResponse;
import com.unfurl.foundry.substrate.model.ModelToolCall;
import com.unfurl.foundry.substrate.model.ModelUsage;
import com.unfurl.foundry.substrate.ports.InputPolicyRegistry;
import com.unfurl.foundry.substrate.ports.ModelProvider;
import com.unfurl.foundry.substrate.ports.ToolCallRequest;
import com.unfurl.foundry.substrate.ports.ToolCallResult;
import com.unfurl.foundry.substrate.ports.ToolDescription;
import com.unfurl.foundry.substrate.ports.ToolExecutor;
import com.unfurl.foundry.substrate.ports.ToolRegistry;
import com.unfurl.foundry.substrate.runstate.AgentRunStatus;
import com.unfurl.substrate.policy.ExecutionContext;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

import static com.unfurl.foundry.substrate.engine.EmbeddedFixtures.agent;
import static com.unfurl.foundry.substrate.engine.EmbeddedFixtures.reply;
import static com.unfurl.foundry.substrate.engine.EmbeddedFixtures.runtime;
import static com.unfurl.foundry.substrate.engine.EmbeddedFixtures.tools;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tool descriptions (LLD, <em>Tool descriptions</em>, build-spec slice 11): a described tool is offered to the model with
 * its own description and argument schema, undescribed tools and registries that describe nothing are offered exactly as
 * before, and a description never changes how a call is resolved or executed.
 */
class EmbeddedToolDescriptionTest {
    private static final ExecutionContext CONTEXT = new ExecutionContext("tenant", "user", List.of(), List.of(), null,
            null, Map.of(), Map.of());
    private static final Map<String, Object> WORKER_SCHEMA = Map.of("type", "object",
            "properties", Map.of("question", Map.of("type", "string")), "required", List.of("question"));
    private static final Map<String, Object> OPEN_SCHEMA = Map.of("type", "object", "additionalProperties", true);

    private final List<ModelRequest> requests = new CopyOnWriteArrayList<>();
    private final List<ToolCallRequest> executed = new CopyOnWriteArrayList<>();

    /** The described tool carries its description and schema; the undescribed one keeps the open default entry. */
    @Test
    void offersADescribedToolWithItsDescriptionAndSchema() {
        run(describing(Map.of("ask", executor(), "plain", executor())), List.of("ask", "plain"), replyOnly());

        assertThat(requests.getFirst().toolSchemas()).containsExactly(
                Map.of("name", "ask", "description", "Ask the research worker", "inputSchema", WORKER_SCHEMA),
                Map.of("name", "plain", "description", "Foundry registered tool: plain", "inputSchema", OPEN_SCHEMA));
    }

    /** Adapters without native tool calls read the same list: the textual instructions carry the description too. */
    @Test
    void textualInstructionsCarryTheDescription() {
        run(describing(Map.of("ask", executor())), List.of("ask"), replyOnly());

        Message instructions = requests.getFirst().messages().getFirst();
        assertThat(instructions.content()).contains("Ask the research worker").contains("question");
    }

    /** A registry that does not override describeTool offers every tool exactly as before the change. */
    @Test
    void registryWithoutDescriptionsIsUnchanged() {
        run(tools(Map.of("ask", executor(), "plain", executor())), List.of("ask", "plain"), replyOnly());

        assertThat(requests.getFirst().toolSchemas()).containsExactly(
                Map.of("name", "ask", "description", "Foundry registered tool: ask", "inputSchema", OPEN_SCHEMA),
                Map.of("name", "plain", "description", "Foundry registered tool: plain", "inputSchema", OPEN_SCHEMA));
    }

    /** A description of a tool the registry does not have offers nothing: availability is still hasTool's. */
    @Test
    void descriptionNeverOffersAMissingTool() {
        ToolRegistry onlyDescribes = new ToolRegistry() {
            @Override public boolean hasTool(String toolName, ExecutionContext context) { return false; }
            @Override public Optional<ToolExecutor> resolveTool(String toolName, ExecutionContext context) {
                return Optional.empty();
            }
            @Override public Optional<ToolDescription> describeTool(String toolName, ExecutionContext context) {
                return Optional.of(new ToolDescription("Ask the research worker", WORKER_SCHEMA));
            }
        };
        run(onlyDescribes, List.of("ask"), replyOnly());

        assertThat(requests.getFirst().toolSchemas()).isEmpty();
    }

    /** A described tool's call resolves and executes as any call: the executor receives the model's arguments. */
    @Test
    void descriptionDoesNotChangeExecution() {
        List<ModelResponse> script = List.of(
                new ModelResponse(Message.assistant("asking"),
                        List.of(new ModelToolCall("provider-1", "ask", Map.of("question", "why"))), "tool_use",
                        ModelUsage.zero(), Map.of()),
                reply("done"));
        var run = run(describing(Map.of("ask", executor())), List.of("ask"), script);

        assertThat(run.status()).isEqualTo(AgentRunStatus.COMPLETED);
        assertThat(executed).singleElement().satisfies(call -> {
            assertThat(call.toolName()).isEqualTo("ask");
            assertThat(call.arguments()).isEqualTo(Map.of("question", "why"));
        });
    }

    /** Runs a one-phase agent over the registry, recording every model request; the model answers from the script. */
    private com.unfurl.foundry.substrate.runstate.AgentRunState run(ToolRegistry registry, List<String> toolRefs,
                                                                    List<ModelResponse> script) {
        ModelProvider model = new ModelProvider() {
            @Override public ModelResponse complete(ModelRequest request, ExecutionContext context) {
                requests.add(request);
                return script.get(Math.min(requests.size(), script.size()) - 1);
            }
        };
        AgentDefinition agent = agent("described", toolRefs, List.of(), null);
        return runtime(model, registry, new EmbeddedFixtures.RecordingSink(), new EmbeddedFixtures.RecordingStore(),
                ExternalCallBoundary.direct(), InputPolicyRegistry.none(), new InMemoryActivationFencing())
                .start(agent, Map.of("prompt", "task"), CONTEXT);
    }

    /** Script: a single terminal reply with no tool calls. */
    private static List<ModelResponse> replyOnly() {
        return List.of(reply("done"));
    }

    /** Fixture Factory: a registry over the executors that describes {@code ask} and nothing else. */
    private static ToolRegistry describing(Map<String, ToolExecutor> executors) {
        ToolRegistry base = tools(executors);
        return new ToolRegistry() {
            @Override public boolean hasTool(String toolName, ExecutionContext context) {
                return base.hasTool(toolName, context);
            }
            @Override public Optional<ToolExecutor> resolveTool(String toolName, ExecutionContext context) {
                return base.resolveTool(toolName, context);
            }
            @Override public Optional<ToolDescription> describeTool(String toolName, ExecutionContext context) {
                return "ask".equals(toolName)
                        ? Optional.of(new ToolDescription("Ask the research worker", WORKER_SCHEMA))
                        : Optional.empty();
            }
        };
    }

    /** Fixture Factory: an executor that records each call and answers a fixed output. */
    private ToolExecutor executor() {
        return (request, context) -> {
            executed.add(request);
            return ToolCallResult.success(Map.of("answer", "because"));
        };
    }
}
