package com.unfurl.foundry.substrate.terminal;

/**
 * Provider-neutral terminal status returned by an agent harness or DCP agent invocation. {@code WAITING_FOR_WORKER}
 * (substrate LLD, <em>Worker waits</em>): the agent's phase is suspended on a delegated worker that waits.
 */
public enum AgentTerminalStatus {
    COMPLETED,
    WAITING_FOR_USER,
    WAITING_FOR_APPROVAL,
    WAITING_FOR_WORKER,
    ESCALATED,
    GAP,
    FAILED,
    CANCELLED
}
