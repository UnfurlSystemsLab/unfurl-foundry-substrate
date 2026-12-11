package com.unfurl.foundry.substrate.ports;

import com.unfurl.substrate.policy.ExecutionContext;

import java.util.Optional;

/**
 * Port (Registry): the tools a run may call, by name, for the run's context.
 *
 * <p>{@link #hasTool} says whether a name is offered, {@link #resolveTool} hands out its executor, and
 * {@link #describeTool} (build-spec slice 11) optionally says how the tool is offered to a model. A registry that
 * decorates another forwards every name it does not own, for all three operations.
 */
public interface ToolRegistry {
    /** Whether the tool is available to a run with this context. */
    boolean hasTool(String toolName, ExecutionContext context);

    /** The tool's executor for this context, or empty when the tool is not available to it. */
    Optional<ToolExecutor> resolveTool(String toolName, ExecutionContext context);

    /**
     * How the tool is offered to a model: its description and argument schema, or empty to offer it with the engine's
     * open default entry. The default answers empty, so a registry that describes nothing is unchanged. A registry
     * describes only a tool it would also resolve for the same context.
     */
    default Optional<ToolDescription> describeTool(String toolName, ExecutionContext context) {
        return Optional.empty();
    }
}
