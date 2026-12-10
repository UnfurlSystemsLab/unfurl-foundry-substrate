package com.unfurl.foundry.substrate.ports;

import com.unfurl.substrate.policy.ExecutionContext;

import java.util.Optional;

/** Port: resolves named input policies within the active tenant/runtime profile, as validators are resolved. */
@FunctionalInterface
public interface InputPolicyRegistry {
    /** Returns the policy bound to a stable reference, or empty when none is bound (the run fails INPUT_POLICY_UNBOUND). */
    Optional<InputPolicy> resolve(String policyRef, ExecutionContext context);

    /** Null Object: binds no policy, so an agent that declares one fails at start instead of running unfiltered. */
    static InputPolicyRegistry none() {
        return (policyRef, context) -> Optional.empty();
    }
}
