package com.unfurl.foundry.substrate.ports;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Value Object: an input policy's decision.
 *
 * <ul>
 *   <li>{@code ALLOW}: the input passes unchanged.</li>
 *   <li>{@code TRANSFORM}: {@code input} replaces it; {@code redactions} lists what changed as paths and rules, never
 *       values.</li>
 *   <li>{@code DENY}: the run fails with {@code INPUT_POLICY_DENIED} before any model call; {@code code} and the safe
 *       {@code message} explain why.</li>
 * </ul>
 */
public record InputPolicyDecision(Kind kind, Map<String, Object> input, List<InputRedaction> redactions,
                                  String code, String message) {
    /** The decision kinds. */
    public enum Kind { ALLOW, TRANSFORM, DENY }

    /** Validating constructor: each kind carries exactly its own fields. */
    public InputPolicyDecision {
        Objects.requireNonNull(kind, "decision kind is required");
        redactions = redactions == null ? List.of() : List.copyOf(redactions);
        switch (kind) {
            case ALLOW -> {
                if (input != null || !redactions.isEmpty() || code != null || message != null)
                    throw new IllegalArgumentException("ALLOW carries no input, redactions or denial");
            }
            case TRANSFORM -> {
                Objects.requireNonNull(input, "TRANSFORM requires the replaced input");
                input = Map.copyOf(input);
                if (code != null || message != null) throw new IllegalArgumentException("TRANSFORM carries no denial");
            }
            case DENY -> {
                if (code == null || code.isBlank()) throw new IllegalArgumentException("DENY requires a code");
                if (input != null || !redactions.isEmpty()) throw new IllegalArgumentException("DENY carries no input");
                message = message == null ? "" : message;
            }
        }
    }

    /** Factory: the input passes unchanged. */
    public static InputPolicyDecision allow() {
        return new InputPolicyDecision(Kind.ALLOW, null, List.of(), null, null);
    }

    /** Factory: the input is replaced, with the redactions that describe the change. */
    public static InputPolicyDecision transform(Map<String, Object> input, List<InputRedaction> redactions) {
        return new InputPolicyDecision(Kind.TRANSFORM, input, redactions, null, null);
    }

    /** Factory: the input is refused with a stable code and a safe message. */
    public static InputPolicyDecision deny(String code, String message) {
        return new InputPolicyDecision(Kind.DENY, null, List.of(), code, message);
    }
}
