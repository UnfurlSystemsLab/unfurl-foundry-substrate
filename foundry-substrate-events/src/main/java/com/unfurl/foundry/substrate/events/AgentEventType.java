package com.unfurl.foundry.substrate.events;

/**
 * enum for the Foundry AI substrate surface; documents the AgentEventType contract used by DCP ports, adapters, or domain code.
 * Inputs and outputs remain defined by the declared fields and methods, with validation kept inside this type where present.
 */
public enum AgentEventType {
    AGENT_STARTED,
    AGENT_WAITING,
    AGENT_COMPLETED,
    AGENT_FAILED,
    AGENT_CANCELLED,
    PHASE_STARTED,
    PHASE_COMPLETED,
    PHASE_FAILED,
    PHASE_SKIPPED,
    MODEL_INVOKED,
    TOKENS_CONSUMED,
    TOOL_CALLED,
    TOOL_APPROVAL_REQUIRED,
    TOOL_COMPLETED,
    TOOL_FAILED,
    RAG_RETRIEVED,
    GUARDRAIL_TRIPPED,
    OUTPUT_VALIDATION_FAILED,
    OUTPUT_CORRECTION_REQUESTED,
    /** An input policy allowed or transformed the input; payload: policyRef, decision, redactions as {path, rule}. */
    INPUT_POLICY_APPLIED,
    /** An input policy refused the input; payload: policyRef, code. The run then fails INPUT_POLICY_DENIED. */
    INPUT_POLICY_DENIED,
    /** An agent tool started (or reattached to) its worker; payload: workerRef, childRunId, activationId. */
    DELEGATION_STARTED,
    /** An agent tool's worker returned; payload: workerRef, childRunId, activationId, outcome (and failure code). */
    DELEGATION_COMPLETED
}
