# REPO: unfurl-foundry-substrate Build Spec

`unfurl-foundry-substrate` is a coordinated Maven module set for Foundry substrate contracts and helpers.

## Build

```bash
mvn test
```

From the workspace root:

```bash
mvn -pl unfurl-foundry-substrate -am test
```

## Test Focus

- Agent substrate record round trips.
- Agent harness definition/state round trips and validation.
- Embedded agent harness turn loop behavior: continue, clarification wait, gap, completion, policy exhaustion.
- Tool, prompt, event, and model boundary contracts.
- Compatibility with `unfurl-foundry` runtime consumers.

## Target Architecture

The canonical representation remains a versioned `AgentDefinition` phase graph. An Anthropic/Codex-style experience is provided by `AgentHarnessRuntime`, which wraps the graph with bounded model/tool/observation turns, clarification, escalation, cancellation, and resume. These are complementary layers, not competing formats.

Flow invokes the complete construct through `uses: agent.run` plus a pinned `agentRef`. Flow owns its surrounding deterministic workflow; Foundry owns the internal agent graph, harness turns, tools, and child-agent calls. The dependency runs one way: Flow calls Foundry, and nothing in the agent substrate or Foundry calls Flow. A process that needs Flow-owned durability or coordination is a Flow workflow whose agent steps call `agent.run`. The neutral external-call boundary identifies provider, tool, and child-agent dispatches; Foundry binds its journal and recovery policy.

The embedded harness uses an injected neutral `AgentHarnessStateStore` Strategy. Its default adapter
is process-local; Foundry may bridge the seam to its versioned checkpoint repository. This is state
access inversion only: durable persistence formats, recovery validation, and migration remain above
the substrate.

## Planned Contract Slices

Slice 8A.2b.4b extends domain runstate with a deeply immutable bounded `ToolSuspension` and
WAITING statuses. The embedded engine captures a real pending transaction through its existing
state-store port, without persistence or authorization code. Harness/delegate adapters retain wait
semantics and do not treat a suspended child as permission to start another turn. Atomic claims,
durable receipt validation, approvals and external-result reconciliation remain product concerns.

4c.3c.2 adds a separate neutral continuation SPI and explicit host-owned pending-result Strategy.
Refactor rather than duplicate the existing loop and scheduler outcome handling. Continue from
saved normalized first request, residual batch, transcript, cost and original timestamps; do not
rerun initial model/RAG/prompt assembly or grant checks in the neutral layer. Shared current budget,
allowlist/permission, after-policy, later-call before-policy, mapping, validation/correction and graph
scheduling still apply. Test restart in a new engine, normalization/scope retention, repeated waits,
loop bounds, failure/uncertainty, guardrails, tenant/state/definition drift and no duplicate model
usage. Install the complete substrate reactor before building Foundry; product dispatch wiring and
durable lifecycle/evidence recovery remain 4c.3c.3.

The implementation-ready file/type/test backlog and migration order are maintained in
[`IMPLEMENTATION-agent-harness-contract-backlog.md`](IMPLEMENTATION-agent-harness-contract-backlog.md).

1. **Neutral turn and terminal contracts:** add `ModelTurnOutcome`, `AgentTerminalEnvelope`, and compatibility decoding for current `finishReason`/`kind` fields.
2. **Structured failures:** extend tool/delegation results with category, retryability, retry delay, sanitized message, partial output, and provenance; preserve successful-empty semantics.
3. **Deterministic tool middleware:** add the `ToolCallInterceptor` Chain of Responsibility around every tool invocation, with monotone permission and approval behavior.
4. **Schema and semantic validation:** declare phase/terminal schemas, add `SemanticValidator`, and support bounded correction feedback before escalation/failure.
5. **Context policy:** add explicit history selection, pinned facts, summaries, tool-result retention, provenance retention, and token allocation without hidden memory.
6. **Governed delegation:** add `AgentDelegate` and explicit child context projection; child budgets use lower-of composition and permissions use intersection.
7. **Resolved `agentRef` view:** preserve `id@version`, definition digest, schema refs, harness policy, dependency provenance, governance, and DCP binding identity.
8. **Configurator and Console additions (implemented 2026-12-09):** `inputPolicyRefs`, `DelegationPolicy`, `AgentToolRef`, `ActivationFence`, `AgentStartRequest` and the fenced delegation fields; `InputPolicy` and its registry; `DelegatingAgentTool`; create-if-absent start in `EmbeddedAgentRuntime`; the four new event types; unchanged digests for existing definitions (LLD, *Configurator and Console additions*). Acceptance: the delegation and fencing scenarios of Foundry's LLD 11.1 pass against the embedded runtime, and every existing digest test passes unchanged. Install the substrate reactor before Foundry's slice 2. Evidence: `CanonicalAgentDefinitionDigestGoldenTest` (bytes and digests recorded before the change), `AgentToolValidationTest`, `EmbeddedInputPolicyTest`, `EmbeddedActivationFencingTest` (P1 to P6), `DelegatingAgentToolTest` (agent-tool rows and the end-to-end supervisor loop) and `SequentialAgentDelegateActivationTest`; `mvn -B -o install` passed for the whole reactor.
9. **Durable fencing hosts (Foundry slice 2; implemented 2026-12-09):** `ActivationFencing.whileCurrent` and `requireCurrent` on the port; `EmbeddedAgentRuntime` accepts any `ActivationFencing`; `ExternalCallBoundary.Call.writer` (`Writer(runId, fence)`, set by the engine for each call of a fenced run); a tool continuation reads the run's fence from the port; a fenced run's host hooks (tool-call interceptors and the correction observer) run inside `whileCurrent` with its writer fence; and the event order around a terminal save, which Foundry's run event history counts on: every save that moves a run to a terminal status is followed, before any other event of the run, by exactly one terminal run event (LLD, *Configurator and Console additions*). Acceptance: every slice 8 test passes unchanged, and the fencing rows also pass with a fencing implementation other than `InMemoryActivationFencing`, with the writer present on every call of a fenced run. Install the substrate reactor before Foundry's slice 2 part 3. Evidence: `EmbeddedActivationFencingTest` (every row with `InMemoryActivationFencing` and with a forwarding implementation of the port, the writer of every call, an unfenced run's calls without one, a tool continuation by a new engine instance staying fenced, the hooks of a fenced run running under its fence and an unfenced run's outside any, and a holder taken over during its tool recording nothing more from its hooks); `EmbeddedTerminalEventOrderTest` (completion, a failed phase and cancellation each followed by exactly one terminal event); `mvn -B -o install` passed for the whole reactor.
10. **Validation issues (Foundry slice 3, agent editing; implemented 2026-12-09):** `AgentDefinitionIssue` and `AgentDefinitionValidator.issues`, every finding with a stable code and a JSON Pointer path; `validate` keeps throwing on the same findings (LLD, *Validation issues*). Acceptance: every row of the LLD's table is reported with its code and path; `validate`'s refusals and every existing validator test are unchanged; a valid definition has no issues. Install the substrate reactor before Foundry's slice 3. Evidence: `AgentDefinitionIssuesTest` (every row's code and path, first-declaration reporting of agent tools, `validate`'s refusal text, pointer escaping); `AgentDefinitionValidatorTest` and `AgentToolValidationTest` unchanged; `mvn -B -o install` passed for the whole reactor.
11. **Tool descriptions and worker waits (Foundry slice 5, supervisor):** `ToolDescription` and the default method `ToolRegistry.describeTool`, and the engine offering a described tool with its description and input schema, so a supervisor's model sees each worker's `inputSchema` (LLD, *Tool descriptions*); `ToolCallWait`, `ToolCallResult.waiting`, worker suspensions (`ToolSuspension.waitKind`), `DelegatingAgentTool` returning a waiting worker as a wait, the engine suspending and continuing on it, and `WAITING_FOR_WORKER` for terminals and the harness (LLD, *Worker waits*). Acceptance: a described tool is offered with its description and schema, natively and in the textual instructions; undescribed tools, and registries that do not override `describeTool`, are offered exactly as before; a waiting worker suspends its supervisor, and a continuation after the worker finishes reattaches to the same child; stored approval suspensions and tool results encode as before; every existing test passes unchanged. Build Foundry's slice 5 against this reactor. Evidence: `EmbeddedToolDescriptionTest`, `ToolDescriptionTest`, `EmbeddedWorkerWaitTest`, the records' tests, `TerminalEnvelopeNormalizerTest`, the harness test.

Each slice must update public-record codec tests, architecture tests, event/error behavior, and Foundry consumer compatibility. No slice may introduce an SDK, transport, persistent store, MCP client, approval queue, or concurrent scheduler into this repository.

## GitHub Packages

Budget context projection must compose inherited and declared policies via `BudgetPolicy.lowerOf`,
not overwrite the caller's spend/token ceilings. Reject present malformed inherited policies before
dispatch. Foundry owns persisted caller authority and continuation authorization through product ports.

This repository participates in the `UnfurlSystemsLab` private Maven package chain.

- Publish: GitHub Actions verifies this repository, then dispatches `UnfurlSystemsLab/unfurl` `publish-lab-maven.yml` with `publish_scope=changed`; the root aggregator publishes this repository's Maven artifacts to `https://maven.pkg.github.com/unfurlsystemslab/unfurl` using Maven server id `github`.
- Consume: this repository resolves internal `com.unfurl...` artifacts through `https://maven.pkg.github.com/unfurlsystemslab/*`.
- Credentials: local and CI Maven settings must provide server id `github`; use `CI_REPO_TOKEN` or a PAT with `repo`, `workflow`, `read:packages`, and `write:packages` for central Lab package dispatch/publish and cross-repository private dependency reads.
- Component CI must use `CI_REPO_TOKEN` for internal package reads and root workflow dispatch; it must fail before Maven verify when that token is unavailable rather than falling back to the repository-scoped `GITHUB_TOKEN`.
- Bootstrap order: publish `unfurl-substrate` and `dcp` before publishing `unfurl-foundry-substrate`.

