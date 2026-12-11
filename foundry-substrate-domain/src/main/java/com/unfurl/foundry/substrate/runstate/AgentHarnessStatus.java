package com.unfurl.foundry.substrate.runstate;

/**
 * State vocabulary for a bounded agent harness run. Durable products may
 * persist these states, while the substrate uses them for in-memory execution. {@code WAITING_FOR_WORKER}: the
 * harness's child agent run waits on a delegated worker (substrate LLD, <em>Worker waits</em>); the host continues the
 * same child once the worker has finished.
 */
public enum AgentHarnessStatus {
    RUNNING,
    COMPLETED,
    WAITING_FOR_USER,
    WAITING_FOR_APPROVAL,
    WAITING_FOR_WORKER,
    ESCALATED,
    GAP,
    FAILED,
    CANCELLED
}
