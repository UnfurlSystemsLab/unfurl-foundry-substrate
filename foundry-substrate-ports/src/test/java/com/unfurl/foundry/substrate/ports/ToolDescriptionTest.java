package com.unfurl.foundry.substrate.ports;

import com.unfurl.substrate.policy.ExecutionContext;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Contract tests for {@link ToolDescription} and the default {@link ToolRegistry#describeTool} (build-spec slice 11). */
class ToolDescriptionTest {
    /** Both parts are required: a blank description or a missing schema is refused. */
    @Test
    void refusesABlankDescriptionAndAMissingSchema() {
        assertThatThrownBy(() -> new ToolDescription(" ", Map.of("type", "object")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("description");
        assertThatThrownBy(() -> new ToolDescription(null, Map.of("type", "object")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("description");
        assertThatThrownBy(() -> new ToolDescription("Ask", null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("schema");
    }

    /** The schema is a deep copy: changing the source afterwards does not change the description, nor can a reader. */
    @Test
    void freezesTheSchema() {
        List<Object> required = new ArrayList<>(List.of("question"));
        Map<String, Object> schema = new LinkedHashMap<>(Map.of("type", "object", "required", required));
        ToolDescription description = new ToolDescription("Ask", schema);

        required.add("extra");
        schema.put("type", "array");

        assertThat(description.inputSchema()).isEqualTo(Map.of("type", "object", "required", List.of("question")));
        assertThatThrownBy(() -> description.inputSchema().put("type", "string"))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> ((List<Object>) description.inputSchema().get("required")).add("x"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    /** A registry that does not override describeTool describes nothing, so its tools keep the engine's default entry. */
    @Test
    void registriesDescribeNothingByDefault() {
        ToolRegistry registry = new ToolRegistry() {
            @Override public boolean hasTool(String toolName, ExecutionContext context) { return true; }
            @Override public Optional<ToolExecutor> resolveTool(String toolName, ExecutionContext context) {
                return Optional.of((request, ctx) -> ToolCallResult.success(Map.of()));
            }
        };
        assertThat(registry.describeTool("any", ExecutionContext.empty())).isEmpty();
    }
}
