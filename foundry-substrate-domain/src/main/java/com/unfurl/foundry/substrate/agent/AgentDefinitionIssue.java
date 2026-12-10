package com.unfurl.foundry.substrate.agent;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Value Object: one problem {@link AgentDefinitionValidator} finds in an agent definition, with the element it concerns
 * (LLD, <em>Validation issues</em>). A host answers these to an author, who sees each one on the element its path names.
 *
 * @param code    stable upper-case code, for example {@code PHASE_ID_DUPLICATE}
 * @param path    RFC 6901 JSON Pointer into the definition's JSON form; {@code ""} is the whole definition
 * @param message one sentence for a person, without the code
 */
public record AgentDefinitionIssue(String code, String path, String message) {
    private static final Pattern CODE = Pattern.compile("[A-Z][A-Z0-9_]*");

    /** Validating constructor: a well-formed code, a pointer (empty, or starting with {@code /}) and a message. */
    public AgentDefinitionIssue {
        if (code == null || !CODE.matcher(code).matches()) throw new IllegalArgumentException("issue code must be upper-case: " + code);
        Objects.requireNonNull(path, "path");
        if (!path.isEmpty() && !path.startsWith("/")) throw new IllegalArgumentException("issue path must be a JSON Pointer: " + path);
        if (message == null || message.isBlank()) throw new IllegalArgumentException("issue message is required");
    }

    /**
     * Builder helper: the JSON Pointer of the given segments, each escaped as RFC 6901 requires ({@code ~} as {@code ~0}, then
     * {@code /} as {@code ~1}). No segments is the whole document, {@code ""}.
     *
     * @param segments property names and array indices, outermost first
     */
    public static String pointer(Object... segments) {
        StringBuilder pointer = new StringBuilder();
        for (Object segment : segments) {
            pointer.append('/').append(String.valueOf(segment).replace("~", "~0").replace("/", "~1"));
        }
        return pointer.toString();
    }

    /** The issue as one line of {@link AgentDefinitionValidator#validate}'s refusal: {@code <code>: <message>}. */
    public String describe() {
        return code + ": " + message;
    }
}
