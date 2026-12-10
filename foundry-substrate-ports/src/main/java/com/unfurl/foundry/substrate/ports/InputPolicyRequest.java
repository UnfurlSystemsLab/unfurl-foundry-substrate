package com.unfurl.foundry.substrate.ports;

import java.util.Map;

/**
 * Value Object: what an input policy evaluates, the pinned agent reference ({@code id@version}) and the input as the
 * previous policy left it (the caller's input for the first policy).
 */
public record InputPolicyRequest(String agentRef, Map<String, Object> input) {
    /** Validating constructor: the agent is named and the input is frozen. */
    public InputPolicyRequest {
        if (agentRef == null || agentRef.isBlank()) throw new IllegalArgumentException("agentRef is required");
        input = input == null ? Map.of() : Map.copyOf(input);
    }
}
