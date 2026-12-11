package com.unfurl.foundry.substrate.ports;

import com.unfurl.foundry.substrate.runstate.ExecutionJsonSnapshot;

import java.util.Map;

/**
 * Value Object: how a tool is offered to a model, its description and the JSON Schema of its arguments (LLD, <em>Tool
 * descriptions</em>, build-spec slice 11).
 *
 * <p>A registry describes a tool through {@link ToolRegistry#describeTool}; the engine sends the description to the
 * model in place of the open default entry. It is guidance for the model only: the executor still validates its own
 * arguments, so a description never widens what a call may do. The schema is frozen, so a registry cannot change a
 * description after handing it out.
 *
 * @param description what the tool does, in a sentence the model reads; required and not blank
 * @param inputSchema the JSON Schema object of the tool's arguments; required, frozen as an immutable deep copy
 */
public record ToolDescription(String description, Map<String, Object> inputSchema) {
    /** Validating constructor: both parts are required; the schema is frozen so the description is immutable. */
    public ToolDescription {
        if (description == null || description.isBlank()) {
            throw new IllegalArgumentException("tool description is required");
        }
        if (inputSchema == null) {
            throw new IllegalArgumentException("tool input schema is required");
        }
        inputSchema = ExecutionJsonSnapshot.freeze(inputSchema);
    }
}
