package com.unfurl.foundry.substrate.agent;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Value Object: a tool reference that names another agent, {@code agent:<id>@<version>}, exactly pinned.
 *
 * <p>An agent tool lets a supervisor delegate to a worker agent through its ordinary tool loop. The reference is
 * deliberately strict: anything under the {@code agent:} prefix that is not exactly one id and one version is invalid,
 * so a supervisor can never float to a different worker version. Whether the referenced agent exists is a product
 * check made by the host's definition store, not by this type.
 */
public record AgentToolRef(String agentId, String version) {
    /** The reserved tool-reference prefix that marks an agent tool. */
    public static final String PREFIX = "agent:";
    private static final Pattern SEGMENT = Pattern.compile("[^@\\s]+");

    /** Validating constructor: both segments are required and may not contain {@code @} or whitespace, the same pin rule as delegation requests. */
    public AgentToolRef {
        if (agentId == null || !SEGMENT.matcher(agentId).matches()) {
            throw new IllegalArgumentException("AGENT_TOOL_REF_INVALID: agent tool id is invalid: " + agentId);
        }
        if (version == null || !SEGMENT.matcher(version).matches()) {
            throw new IllegalArgumentException("AGENT_TOOL_REF_INVALID: agent tool version is invalid: " + version);
        }
    }

    /** Query: whether a tool reference is under the reserved agent-tool prefix, valid or not. */
    public static boolean isAgentTool(String toolRef) {
        return toolRef != null && toolRef.startsWith(PREFIX);
    }

    /**
     * Factory (parser): reads {@code agent:<id>@<version>}.
     *
     * @throws IllegalArgumentException with code {@code AGENT_TOOL_REF_INVALID} for any other shape
     */
    public static AgentToolRef parse(String toolRef) {
        if (!isAgentTool(toolRef)) {
            throw new IllegalArgumentException("AGENT_TOOL_REF_INVALID: not an agent tool reference: " + toolRef);
        }
        String pinned = toolRef.substring(PREFIX.length());
        int at = pinned.indexOf('@');
        if (at <= 0 || at != pinned.lastIndexOf('@') || at == pinned.length() - 1) {
            throw new IllegalArgumentException(
                    "AGENT_TOOL_REF_INVALID: agent tool must be pinned as agent:<id>@<version>: " + toolRef);
        }
        return new AgentToolRef(pinned.substring(0, at), pinned.substring(at + 1));
    }

    /** Factory (lenient parser): the parsed reference, or empty when the text is not a valid agent tool reference. */
    public static Optional<AgentToolRef> tryParse(String toolRef) {
        try {
            return Optional.of(parse(toolRef));
        } catch (IllegalArgumentException invalid) {
            return Optional.empty();
        }
    }

    /**
     * Collector: every agent-tool reference text an agent declares, in {@code toolRefs} and then in each phase's
     * {@code allowedToolRefs}, in declaration order without duplicates. Invalid {@code agent:} texts are included, so
     * a validator can report them; parse each with {@link #parse} to obtain the reference.
     */
    public static List<String> declaredIn(AgentDefinition agent) {
        LinkedHashSet<String> refs = new LinkedHashSet<>();
        agent.toolRefs().stream().filter(AgentToolRef::isAgentTool).forEach(refs::add);
        agent.phases().forEach(phase -> phase.allowedToolRefs().stream()
                .filter(AgentToolRef::isAgentTool).forEach(refs::add));
        return List.copyOf(new ArrayList<>(refs));
    }

    /** Collector: the valid agent-tool references an agent declares (see {@link #declaredIn}); invalid texts are skipped. */
    public static List<AgentToolRef> of(AgentDefinition agent) {
        return declaredIn(agent).stream().map(AgentToolRef::tryParse).flatMap(Optional::stream).toList();
    }

    /** The pinned agent identity, {@code id@version}, as delegation requests and definition stores name it. */
    public String agentRef() {
        return agentId + "@" + version;
    }

    /** The tool reference text, {@code agent:<id>@<version>}. */
    public String toolRef() {
        return PREFIX + agentRef();
    }
}
