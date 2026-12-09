package com.unfurl.foundry.substrate.ports;

import com.unfurl.substrate.policy.ExecutionContext;

/**
 * Port (Chain of Responsibility link): one input policy, applied to an agent's input before its first phase.
 *
 * <p>The runtime applies an agent's {@code inputPolicyRefs} in order, each seeing the previous one's output; the
 * first {@code DENY} ends the chain and fails the run. Policies are product components (for example PII masking) bound
 * through an {@link InputPolicyRegistry}; the substrate ships none.
 */
@FunctionalInterface
public interface InputPolicy {
    /** Evaluates the input; never returns null. */
    InputPolicyDecision evaluate(InputPolicyRequest request, ExecutionContext context);
}
