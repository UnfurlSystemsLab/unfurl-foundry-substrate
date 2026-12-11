# Low-Level Design: `unfurl-foundry-substrate` Java

**Document status:** Implementation LLD for the Java AI-substrate library path.
**Audience:** Engineers implementing `unfurl-foundry-substrate`.
**Primary sources:**

- `00-product-architecture.md`
- `HLD-unfurl-foundry-substrate.md`
- `LLD-unfurl-substrate-java.md` (the deterministic-side template this mirrors)
- `HLD-C-dcp-v0.2-internal.md`, `HLD-C2-dcp-schema-spec-updated.md`
- `HLD-B-intelligent-components-v3-GPT.md`

---

## Purpose And Sources

This document translates the foundry-substrate HLD into implementation-level design for the embedded AI-substrate library family. The layer is the AI peer of `unfurl-substrate`: a JDK 21 Maven multi-module repository under `com.unfurl.foundry.substrate` that depends on `unfurl-substrate` and (narrowly) on `unfurl-dcp`, with no internal dependency on any host product and no deployable runtime of its own. It publishes multiple narrow artifacts that version and release together.

`LLD-unfurl-substrate-java.md` is the structural template. Where this document diverges from it, the divergence is AI-specific (agents, tools, models, retrieval, embeddings) and never relaxes the substrate's enterprise posture.

The design preserves the enterprise posture of the deterministic substrate:

- No runtime callbacks to Unfurl.
- No Unfurl design-time AI/model reasoning in the perimeter; runtime model invocation is the customer's own, behind a port.
- No product-to-product shortcuts when co-packaged.
- Capability exposure and contract execution through the `unfurl-dcp` broker and `ContractInvocable` only.
- Audit and telemetry are shaped through ports; concrete bindings live outside substrate.
- Trust, signature verification, credential storage, and offline licensing are product/DCP/Fabric concerns, but substrate types carry the neutral metadata those layers need.

---

## Non-Goals And Enterprise Guardrails

`unfurl-foundry-substrate` must not implement:

- Concrete model, embedding, or vector SDKs/clients; HTTP clients; sockets; or any network transport.
- The DCP runtime composition broker (claim → disposition → contract → capability exposure). That is `unfurl-dcp`.
- Negotiation or accept/reject/refusal reasoning, or any intelligence in the runtime path. That is `unfurl-fabric`, at design time.
- DCP claim/contract/disposition schemas. Those are `unfurl-dcp`; this layer fills in AI offer fragments only.
- Per-tenant credential storage, encryption, rotation, or secret management.
- Cost aggregation/rollup, usage persistence, dashboards, quota/budget state, metering sinks, or billing/usage export.
- Durable, distributed, streaming, or parallel agent execution; retries; work queues; checkpoint stores.
- Model hosting, fine-tuning, LoRA training, or prompt-content policy.
- Servers, REST endpoints, containers, databases, cloud SDKs, or auth/OIDC implementations.

`unfurl-foundry-substrate` must provide:

- Stable agent/tool/model/rag/embedding domain shapes and AI execution-state metadata needed by flow and foundry.
- AI ports with no-op/fake defaults that perform no I/O and never phone home.
- AI capability offer fragments and `ContractInvocable` implementations the `unfurl-dcp` broker can register into a host `CapabilityRegistry`.
- A `correlationId` path through `ExecutionContext`, AI events, and contract invocation.
- A minimal in-process embedded agent runner sufficient to execute a multi-phase agent against injected ports, leaving durability and concrete providers to foundry.
- The embedded runner exposes a neutral external-call boundary Strategy around admitted provider and
  tool dispatch. Its default in-process binding invokes directly; durable hosts inject a journaled
  binding. The substrate does not own persistence, idempotency, or replay decisions.
  The neutral call-kind vocabulary also includes `CHILD_AGENT` and `WORKFLOW` for host-owned
  composition dispatch; the substrate itself does not schedule those calls through this port.
- Cost/guardrail and permission **port** shapes, without enforcing budgets or policies itself.
- A `CostAccounting` shape and metering-grade event metadata (with attribution dimensions) sufficient for a reporting layer above to attribute and aggregate spend, without aggregating or persisting it here.

---

## Package And Module Design

`unfurl-foundry-substrate` is one cohesive layer, not one fat jar. It is a single repository, one coordinated version, and multiple publishable artifacts:

```text
group: com.unfurl.foundry.substrate
java: 21
root package: com.unfurl.foundry.substrate

artifacts:
  foundry-substrate-domain
  foundry-substrate-events
  foundry-substrate-ports
  foundry-substrate-prompt
  foundry-substrate-tools
  foundry-substrate-rag
  foundry-substrate-resolver
  foundry-substrate-serialization
  foundry-substrate-offers
  foundry-substrate-engine
  foundry-substrate-testing
```

The split is load-bearing:

- Flow can depend on `foundry-substrate-ports` + `foundry-substrate-offers` to register AI capability without pulling the embedded runner.
- Adapters that implement model/embedding/vector ports depend on `foundry-substrate-ports` and avoid engine code.
- `unfurl-dcp` is imported by exactly one module (`foundry-substrate-offers`), keeping the DCP coupling auditable.
- ArchUnit and Maven enforcer checks enforce architecture as structure: no model SDK, no host imports, dcp confined to `offers`.

Module contents and dependency direction:

```text
foundry-substrate-domain
  packages:
    com.unfurl.foundry.substrate.agent
    com.unfurl.foundry.substrate.tool
    com.unfurl.foundry.substrate.model
    com.unfurl.foundry.substrate.rag
    com.unfurl.foundry.substrate.embedding
    com.unfurl.foundry.substrate.runstate
  contains:
    AgentDefinition, AgentPhase, ToolDefinition, Message, PromptTemplate,
    ModelRequest/ModelResponse, ModelTurnOutcome, RagQuery/RagResult/Chunk,
    EmbeddingRequest/EmbeddingResult, ContextPolicy, AgentTerminalEnvelope,
    StructuredFailure, ValidationResult, AgentDelegationRequest/Result,
    AgentHarnessDefinition, AgentHarnessLoopPolicy,
    AgentRunState, AgentHarnessRunState, AgentHarnessObservation,
    AgentPhaseState, ToolCall, CostAccounting, statuses, identities,
    AgentDefinitionValidator
  may depend on:
    substrate-domain, Jackson annotations/datatype support, Jakarta Validation API

foundry-substrate-events
  package:
    com.unfurl.foundry.substrate.events
  contains:
    AgentEventType and AI event builders (or AgentEvent over substrate Event)
  may depend on:
    substrate-events

foundry-substrate-ports
  packages:
    com.unfurl.foundry.substrate.ports
    com.unfurl.foundry.substrate.ports.adapters
    com.unfurl.foundry.substrate.guardrail
  contains:
    ModelProvider, EmbeddingProvider, VectorStore, ToolExecutor, ToolRegistry,
    RagRetriever, AgentRuntime, ProviderRegistry, CostGuardrail, PermissionBridge,
    AgentHarnessRuntime, ToolCallInterceptor, SemanticValidator, AgentDelegate,
    ContextResourceProvider,
    NodeExecutor adapters for agent.run/tool.call/rag.search/provider.call,
    no-op/default port types
  may depend on:
    foundry-substrate-domain, substrate-ports, substrate-events

foundry-substrate-prompt
  package:
    com.unfurl.foundry.substrate.prompt
  contains:
    pure prompt/message assembly and template rendering services
  may depend on:
    foundry-substrate-domain

foundry-substrate-tools
  package:
    com.unfurl.foundry.substrate.tools
  contains:
    tool invocation request/result shapes, DefaultToolRegistry
  may depend on:
    foundry-substrate-ports

foundry-substrate-rag
  package:
    com.unfurl.foundry.substrate.rag
  contains:
    RAG query/result/provenance shapes, retrieval request model
  may depend on:
    foundry-substrate-ports

foundry-substrate-resolver
  package:
    com.unfurl.foundry.substrate.resolver
  contains:
    agentRef/toolRef reference resolution services and located resolution errors
  may depend on:
    foundry-substrate-domain, substrate-resolver

foundry-substrate-serialization
  package:
    com.unfurl.foundry.substrate.serialization
  contains:
    FoundrySubstrateCodec for stable JSON/YAML round trips of public models
  may depend on:
    foundry-substrate-domain, Jackson databind, Jackson YAML

foundry-substrate-offers
  package:
    com.unfurl.foundry.substrate.offers
  contains:
    AI capability offer fragments (DCP claim shapes for agent.run/tool.call/rag.search/provider.call),
    AgentInvocation/ToolInvocation as ContractInvocable implementations,
    FlowClaimProjector and FoundryClaimProjector for recursive Dynamic DCP inspection claims
  may depend on:
    foundry-substrate-domain, upstream substrate-domain flow definitions for projection, unfurl-dcp,
    substrate-composition-api, Jackson databind/YAML/JSR310 for projection request generation

foundry-substrate-engine
  package:
    com.unfurl.foundry.substrate.engine
  contains:
    EmbeddedAgentRuntime, EmbeddedAgentHarnessRuntime, in-memory AgentRunStore, no-op providers
  may depend on:
    foundry-substrate-domain, foundry-substrate-ports, foundry-substrate-prompt,
    foundry-substrate-tools, foundry-substrate-rag, foundry-substrate-resolver,
    foundry-substrate-offers, foundry-substrate-events, substrate-engine

foundry-substrate-testing
  package:
    com.unfurl.foundry.substrate.testing
  contains:
    EchoModelProvider, StaticEmbeddingProvider, InMemoryVectorStore,
    RecordingToolExecutor, NoopGuardrail, event collectors, fixtures
  may depend on:
    foundry-substrate-domain, foundry-substrate-ports, foundry-substrate-tools,
    foundry-substrate-rag; it intentionally excludes foundry-substrate-engine to
    avoid a reactor cycle because engine consumes testing at test scope
```

Implementation rules:

- Prefer Java records for immutable data. Use immutable classes with builders only when Jackson/Jakarta Validation ergonomics require them.
- Use defensive copies for collections and map-like payloads.
- Use Jackson for JSON/YAML serialization and Jakarta Validation for object validation.
- Keep service classes stateless unless they are explicitly registry/store/runtime implementations.
- Production modules must not depend on `foundry-substrate-testing`.
- `unfurl-dcp` may be imported only by `foundry-substrate-offers` (and transitively by `foundry-substrate-engine`).
- No module may import `unfurl-flow`, `unfurl-foundry`, or `unfurl-fabric`.
- No module may import a model, embedding, or vector SDK, or an HTTP client.
- The parent Maven POM owns dependency/plugin versions and publishes all modules with the same version.

---

## Core Types And Interfaces

### Domain

Core domain types live under `com.unfurl.foundry.substrate.*`. Agent topology reuses the substrate's static-DAG model: an agent is a set of phases joined by conditional edges, not an open-ended reasoning loop.

`AgentDefinition`

- Fields: `id`, `version`, `metadata`, `phases`, `edges`, `inputSchema`, `defaultModelRef`, `toolRefs`, `budgetPolicy`.
- A multi-phase agent. `phases` are keyed by unique id after validation; `edges` are conditional, reusing the substrate `EdgeDefinition`/`ConditionDefinition` shapes.
- Topology is static. Runtime data affects routing only through conditional edges between phases.
- The graph is the canonical agent intermediate representation. A chat-like or coding-agent API is a harness over this definition, not an alternative definition format.
- `budgetPolicy` is the agent-owned execution ceiling carried with a resolved `agentRef`. It is the source of truth for agent-specific cost caps: default/max USD budget and optional token ceilings (`maxPromptTokens`, `maxCompletionTokens`, `maxTotalTokens`). A host may provide a stricter outer run envelope, but it must not invent a looser agent cap.

`BudgetPolicy`

- Fields: `defaultBudgetUsd`, `maxBudgetUsd`, `maxPromptTokens`, `maxCompletionTokens`, `maxTotalTokens`, `metadata`.
- This is policy metadata, not spend persistence. Concrete rate tables, quota state, rollups, dashboards, and billing exports remain in `unfurl-foundry`.
- When an agent is invoked from flow through `agentRef`, the effective budget is `min(resolvedAgentBudget, remainingWorkflowRunBudget)` for USD ceilings, plus any token ceilings declared here.

`AgentHarnessDefinition`

- Fields: `id`, `version`, `metadata`, `agent`, `loopPolicy`.
- A bounded control loop around one `AgentDefinition`. The wrapped agent still owns phase topology, prompt assembly, model/tool/RAG calls, and phase output. The harness owns repeated turns around that agent.
- The harness never invents a tool or executor surface. A turn is always an `AgentRuntime.start(...)` call through the port boundary.

`AgentHarnessLoopPolicy`

- Fields: `maxTurns`, `maxDurationMillis`, `metadata`.
- `maxTurns` is required to be positive and defaults to one turn for simple embedded execution. `maxDurationMillis` is optional (`0` means no wall-clock deadline inside the embedded runner). Hosts may impose stricter outer envelopes, but not looser ones.

Harness terminal output convention:

- `kind: continue` with object-valued `nextInput`: run another turn with that input.
- `kind: clarify` or a non-empty `questions` list: stop in `WAITING_FOR_USER`.
- `kind: gap` or a non-empty `unmet` list: stop in `GAP`.
- any other completed agent output: stop in `COMPLETED`.

The target terminal contract is `AgentTerminalEnvelope`, with `status`, `output`, `questions`, `handoff`, `confidence`, `provenance`, `error`, `metering`, and reserved `metadata`. During migration the embedded harness continues accepting the existing `kind` convention and normalizes it to the envelope. Approval kinds take precedence over a generic non-empty question list; clarification requires at least one question; malformed terminal shapes fail closed as `AGENT_OUTPUT_INVALID`. `AgentHarnessRunState` and each terminal `AgentHarnessObservation` retain the normalized envelope so product runtimes can checkpoint it without reconstructing agent semantics. Provider-native stop reasons never appear in this contract.

`AgentHarnessRunState` and `AgentHarnessObservation`

- `AgentHarnessRunState`: harness run id, harness id/version, tenant, status, current turn, original input, latest input, observations, output, failure details, timestamps.
- `AgentHarnessObservation`: turn number, agent run id/status, agent output, decision kind, message, timestamps.
- These are execution snapshots for a bounded embedded loop. Durable checkpoints, external waits, streaming, queue ownership, and persisted recovery remain in `unfurl-foundry`.

`ResolvedAgentReference`

- Fields: pinned reference, agent id/version, SHA-256 canonical definition digest, input-schema ref, terminal-output-schema ref, harness loop policy, dependency provenance, agent budget policy, permission constraints, governance constraints, DCP binding identity, and extension metadata.
- `ResolvedAgentReferenceFactory` validates that the resolved definition id/version exactly match the requested pinned reference. Schema refs default to stable inline refs when the agent metadata does not declare external refs.
- Dependency provenance is derived deterministically from the agent graph and metadata and groups tool, skill, model, prompt, and RAG references without exposing provider credentials.
- `CanonicalAgentDefinitionDigest` hashes the UTF-8 stable JSON representation with alphabetically ordered properties/map keys. It recursively removes only raw mutable secret/runtime metadata keys (`apiKey`, `accessToken`, `password`, `clientSecret`, `secret`, `secrets`, `credentials`, `runtimeState`, `deploymentState`, `lastUpdated`, and `updatedAt`); credential references and all executable semantics remain digest-bearing.

`AgentPhase`

- Fields: `id`, `promptTemplateRef`, `modelRef`, `allowedToolRefs`, `ragQueryRef`, `input`, `outputMapping`, `dependencies`, `maxToolIterations`, `skillRefs`, optional `outputSchemaRef`, optional `semanticValidatorRef`, and `correctionPolicy`.
- A phase is one bounded reasoning step: assemble a prompt, optionally retrieve, call the model, optionally call tools, produce structured output.
- `maxToolIterations` bounds the tool-call loop within a phase. It is a control-flow primitive, not a capability name.
- `CorrectionPolicy` bounds validation repair by both attempt count and elapsed duration and selects fail or escalation on exhaustion. A zero-attempt policy performs validation without another model call.

`ToolDefinition`

- Fields: `name`, `version`, `description`, `inputSchema`, `outputSchema`, `uses`, `metadata`.
- `uses` is opaque; the substrate never interprets it. The concrete tool handler is an executor resolved through the registry.

`Message` and `PromptTemplate`

- `Message` fields: `role` (`SYSTEM`, `USER`, `ASSISTANT`, `TOOL`), `content`, `toolCallId`, `metadata`.
- `PromptTemplate` fields: `id`, `version`, `segments`, `variables`. Rendering resolves `$.x.y` references and produces an ordered `List<Message>`.

`ModelRequest` and `ModelResponse`

- `ModelRequest` fields: `messages`, `modelRef`, `parameters` (temperature, maxTokens, …), `toolSchemas`, `metadata`.
- The provider-neutral parameter vocabulary is `ModelRequest.OPTION_PARAMETERS`: `temperature`, `topP`,
  `topK`, `maxTokens` and `stopSequences`. The agent runtime builds a phase's request parameters with
  `ModelRequest.optionParameters(phase.input())`. Only those option keys are sent as provider parameters.
  Every other phase-input entry is data: it reaches the model through prompt templates or a host
  projector's selected context, never as a provider option.
- The optional Spring AI adapter accepts exactly `ModelRequest.OPTION_PARAMETERS`. Unknown parameters fail
  closed.
- Streaming is optional. `StreamingModelProvider extends ModelProvider` adds
  `stream(request, context, Consumer<ModelDelta>)`:
  - it delivers ordered `ModelDelta(index, text)` fragments of the assistant text;
  - it returns the same authoritative `ModelResponse` that `complete` would;
  - it disposes the underlying stream on thread interruption or timeout.

  `EmbeddedAgentRuntime` streams only when the provider supports it and a `ModelStreamObserver` is
  bound (an optional constructor argument; the default is none). Each delta is reported with its run,
  phase and model-call identity. Observer failures are isolated, so streaming can never change a
  run's result, journal or checkpoints. `SpringAiModelProvider` implements streaming over
  `ChatModel.stream` and falls back to `complete` for models without streaming support.
  Neutral tool schemas are exposed as native Spring AI tool definitions with internal SDK tool
  execution disabled; tool calls therefore return to the substrate runtime for policy-governed
  execution. `metadata.timeoutMs` may shorten the adapter's finite default call timeout. Provider
  exceptions and timeout failures are translated to sanitized boundary errors that never include
  prompt, tool arguments, credentials, or provider response bodies.
- `ModelResponse` fields: `message`, `toolCalls`, `outcome`, `usage` (prompt/completion tokens), `metadata`, `providerName`, `estimatedCostUsd`.
- `ModelTurnOutcome`: `TOOL_REQUESTED`, `COMPLETED`, `MAX_OUTPUT_REACHED`, `CONTENT_FILTERED`, `PROVIDER_ERROR`. Provider adapters map Anthropic, OpenAI, Spring AI, and local-provider completion reasons into this closed neutral vocabulary. The legacy `finishReason` field is read only during a compatibility migration and must not drive new runtime branching.
- `providerName` and `estimatedCostUsd` are typed fields. The legacy metadata keys `providerName`, `estimatedCostUsd`, and `costUsd` are accepted as a compatibility fallback, but providers should set the typed fields.
- These are neutral shapes. No provider-specific fields; adapters map to/from concrete SDK types outside the substrate.
- Provider adapters may normalize the neutral message list to satisfy provider SDK constraints without changing Foundry semantics. For example, an adapter may merge multiple `SYSTEM` messages into one provider system instruction while preserving `USER`, `ASSISTANT`, and `TOOL` conversation messages in order.

`RagQuery`, `RagResult`, `Chunk`

- `RagQuery` fields: `query`, `topK`, `filters`, `collectionRef`, `metadata`.
- `RagResult` fields: `chunks`, `metadata`. `Chunk` fields: `id`, `text`, `score`, `source` (provenance: document id, location, uri), `metadata`.

`EmbeddingRequest` and `EmbeddingResult`

- `EmbeddingRequest` fields: `inputs`, `modelRef`, `metadata`.
- `EmbeddingResult` fields: `vectors`, `usage`, `metadata`.

`AgentRunState`, `AgentPhaseState`, `ToolCall`, `CostAccounting`

- `AgentRunState`: agent run id, agent id/version, status, per-phase states, original agent input, resolved phase inputs, phase outputs, cost accounting, failure details, timestamps, context metadata.
- `AgentPhaseState`: phase id, status, resolved input, messages, model responses, tool calls, output, failure details, timestamps.
- `ToolCall`: call id, tool name, arguments, result or error, timestamps.
- `CostAccounting`: accumulated prompt/completion tokens, per-provider/model token tallies, `estimatedCostUsd`, and attribution dimensions (`tenantId`, `runId`, `agentId`, `phaseId`, `modelRef`, `providerName`, `contractId`, `correlationId`). Accounting only — capture, not enforcement (that is the `CostGuardrail` port) and not aggregation/persistence/billing (that is the reporting layer in `unfurl-foundry`). The attribution dimensions exist so a reporting layer above can roll spend up by tenant, agent, model, or contract without the substrate doing any aggregation.
- Must never require business payloads to be logged; outputs are held in run state for execution only.

`ContextPolicy`

- Fields: selected history refs, pinned-fact refs, summary refs, tool-result retention flag, provenance retention flag, positive token allocation, and metadata.
- Context assembly is explicit and reproducible from invocation input, prior structured outputs, selected history, summaries, and retrieved material. No port may silently read or write global model memory.

`ContextSelectionRequest`, `ContextSelectionResult`, and `ContextResource`

- The request carries only explicitly supplied input, history, pinned facts, summaries, tool results, provenance, resource refs, already-retrieved records (`retrieved`, rank-ordered), unresolved waits, and `ContextPolicy`. A compatibility constructor without `retrieved` supplies an empty list. Retrieved records are optional material: a selector may include a rank-order prefix that fits the allocation but must not reorder, alter, or invent records. The substrate performs no retrieval for this field; the host binds retrieval (Foundry: `LLD-vector-rag.md`).
- The result carries the compacted context map, selected read-only resources, retained provenance, estimated token count, unresolved waits, and metadata.
- Pinned facts, unresolved questions/approvals, governance metadata, definition digest, and retained provenance are mandatory compaction invariants. If mandatory material exceeds the token allocation, selection fails closed rather than dropping it.

`ModelRequestProjector`

- `project(AgentDefinition, AgentPhase, Map<String,Object> invocationInput, Map<String,Object> resolvedInput, ModelRequest, ExecutionContext)`
  returns the final neutral request before journaling/dispatch. It runs for initial, tool-follow-up,
  and correction calls. The engine never sends the unprojected request to a provider or journal.
- Foundry requires an exact `CONTEXT_SELECTOR` service binding and each agent's typed
  `metadata.contextPolicy`. Explicit candidates are mapped into `phase.input.contextCandidates`:
  history, pinnedFacts, summaries, toolResults, provenance (maps), resourceRefs (strings), and
  unresolvedWaits (object list). No parent transcript or host metadata is searched implicitly.
- Already-rendered prompt messages, active tool/correction transactions, objective, agentRef/digest,
  resolved phase input outside that candidate envelope, trusted budgets/permissions, and tool schemas
  are mandatory. Selected candidate material is added as a separate system context message; omitted
  optional groups do not enter that message. Missing pinned-fact refs fail closed.
- Allocation is a deterministic estimate of the final request projection, not an exact vendor
  tokenizer or provider-window guarantee. Tool schemas and ordinary parameters cannot change through
  selection; the reserved contextCandidates envelope is removed from provider parameters to prevent
  optional material leaking through a side channel. Only the invocation objective/userMessage is
  carried from original input, never undeclared history. Context persistence remains Slice 8A.2.
- Every model request carries engine-owned `agentRunId`, `phaseId`, and `modelCallId` metadata; that
  call ID is also used by the external-call boundary. Hosts may bind durable selected-context receipts
  to this neutral scope before dispatch. Concrete context stores and receipt verification stay Foundry-owned.

`StructuredFailure`

- Fields: `code`, `category`, `retryable`, optional `retryAfterMillis`, sanitized message, partial output, details, and provenance.
- Categories distinguish validation, authorization, not-found, business-rule, rate-limit, transient, provider, and internal failures. A successful empty result remains success with an empty output/count; it is never represented as a retryable failure.

`AgentDelegationRequest` and `AgentDelegationResult`

- The request contains pinned `agentRef`, objective, explicit context projection, source refs, expected output schema, budget envelope, permission scope, additive `toolScope`, and metadata. The compatibility constructor and an absent/null serialized field inherit the child's declared tools for one migration window; an explicit empty list grants no tools.
- The result contains the child's terminal envelope or structured failure, effective child budget/permissions/tools, cost accounting, provenance, and metadata. Successful empty output remains a successful terminal envelope; partial failure remains in `StructuredFailure.partialOutput`.
- Effective tools are the stable intersection of the child's declared tools and the requested `toolScope`. Phase-level tool references are narrowed by the same set. A requested undeclared tool fails validation before child execution; a delegate never adds a tool or permission.

Statuses:

- `AgentRunStatus`: `PENDING`, `RUNNING`, `WAITING`, `COMPLETED`, `FAILED`, `CANCELLED`.
- `AgentPhaseStatus`: `PENDING`, `RUNNING`, `WAITING`, `COMPLETED`, `FAILED`, `SKIPPED`, `CANCELLED`.

`AgentRunStatus` and `AgentPhaseStatus` additionally support `WAITING` for an actual suspended tool
transaction (8A.2b.4b). A waiting run has exactly one waiting phase; that phase has a `ToolSuspension`
with matching tenant/run/phase scope, approval ID, engine attempt, provider correlation ID, tool,
normalized arguments/metadata, modelRef, completed/max tool iterations, remaining ordered calls,
response content and suspendedAt. The first remaining call must match the pending provider/tool
identity; normalized arguments can differ from the raw model arguments. Batch size is capped at 256.
Execution payload JSON is deeply copied, admits nulls and finite numbers only, and is bounded to
64 nesting levels and 100000 values per frozen object. Existing ten-argument phase constructors
remain available for nonsuspended snapshots. Cancellation retains suspension evidence but is terminal.
The engine returns before executing the pending call, later batch calls, sibling phases or another
model. No failed `ToolCall` is fabricated for a pending attempt. Resume returns the saved snapshot
without selecting context, resolving definitions or dispatching. Harness and delegation/DCP adapters
project WAITING_FOR_APPROVAL; harness resume of a suspended child explicitly refuses a replacement
turn until governed tool continuation is implemented. Persistence and authorized execution stay Foundry-owned.

4c.3a leaves these neutral contracts unchanged. The product external-call journal gains exact
record CAS and forced atomic file commits before continuation dispatch can be wired. Only a
DISPATCHING record may become COMPLETED, FAILED or OUTCOME_UNKNOWN; immutable call identity,
request/binding, idempotency key and dispatch time must survive. Recovery resolves outside locks
and CAS-commits classifications, returning a competing terminal winner on contention. Hosts must
establish dispatcher quiescence first. Digests remain content-free and cannot hydrate tool results.

4c.3b also leaves neutral state and ports unchanged. Foundry keeps original WAITING/memento
while a content-digested envelope receipt records exclusive claim identity and a later consumption
receipt. Both commits use full-envelope CAS; only the first winner consumes the exact bound grant.
Authenticated read-only inspection distinguishes unconsumed, uncertain-consumption, proven-consumed,
blocked and cancelled claims. A pending REQUIRE_APPROVAL policy remains nondispatchable even when
claim evidence explains a now-CONSUMED grant. No receipt/observation is a dispatch capability.

4c.3c.1 adds no neutral runtime API. Foundry snapshots raw `ToolCallResult` (including structured
failure and metadata) in bounded canonical JSON before content-free journal completion. Its result
port is write-once and protects exact engine-attempt/request/binding/dispatch identity. Response
persistence failure after physical invocation remains DISPATCHING, not a fabricated failed call.
Explicit recovery CAS-proves matching completion before hydrating fresh typed results, without
tool invocation or policy re-evaluation. Missing results and uncertain outcomes remain nondispatchable.

4c.3c.2 adds `AgentToolContinuation.continueTool(definition, waiting, executor, context)` and a
mandatory `SuspendedToolExecutor.execute(suspension, normalizedRequest, context)` Strategy. There
is no default executor: the host must claim/revalidate exact authority, bind frozen definition/ports
and provide single-owner at-most-once dispatch or exact raw response hydration. Validate definition,
tenant, phase set, saved model/iteration bounds, scheduler state, original accounting/time and exact
stored waiting observation before any port invocation. This is observation equality, not an atomic
claim. The host must prove there is no prior correction progress on the waiting phase using its
protected provenance; neutral run state does not carry that proof. This memento is the pre-validation
tool loop, not a mechanism for restarting an interrupted correction. The first pending call retains
saved normalized arguments and all engine scope; skip only its before-call policy/registry dispatch
and delegate response ownership to the explicit executor. Shared allowlist/permission checks and a
pre-continuation lower-of guardrail remain mandatory. After-call normalization, tool observations,
messages, mapped output, follow-up model calls, correction and subsequent scheduling use the same
methods as fresh execution. Restore `completedToolIterations`, preserve original timestamps/cost,
and do not append a duplicate saved assistant message. Later calls mint fresh scope and may create
a new wait. Ordinary resume remains reload-only. Host uncertainty propagates without fake outcomes
or further model/sibling execution; durable post-result/correction recovery is still product-owned.
4c.3c.3a is a product-only dispatch-ownership CAS: require exact acknowledged consumption and
current host authorization, preserve the active neutral wait, and record content-free owner/dispatch
identity plus the effective lower-of authority digest. Inspection is read-only and DISPATCH_CLAIMED
does not prove invocation. No neutral port, model/tool dispatch or ordinary resume behavior changes.
Historical suspension/authority preservation and actual product execution remain subsequent increments.

4c.3c.3b supplies the explicit product executor and frozen prompts/policy/context/validation bindings
to the existing neutral continuation; a host-owned initial-load Adapter may expose the retained
WAITING snapshot after its authoritative execution claim. Real subsequent saves are owner-checked
CAS operations, not state-only observation writes. Product history retains original suspended state
and authority and is bounded/integrity checked before dispatch. Exceptions never authorize replay.
`AgentHarnessChildContinuation.continueChild(runId, childState, context)` is a projection SPI for
4c.3c.3c. Require a host-claimed RUNNING harness with a last WAITING observation whose child/run/tenant
exactly matches the supplied WAITING or terminal child snapshot. Replace, never append, that same
turn's observation, retain original turn start/deadline/input, and reuse normal terminalOutput/decide
logic. A genuine completed `continue` may enter the existing remaining-turn loop. The host authorizes
and claims execution before invoking this SPI; the neutral projection itself supplies no grant,
lease, dispatch or recovery ownership. Ordinary resume continues to forbid replacement inner turns.

The public JSON/YAML codec binds Jackson's Java Time module explicitly, emits ISO timestamps and
retains untyped decimal values as BigDecimal so suspended snapshots round-trip without precision loss.
Foundry's file-backed agent envelope reader applies the same decimal preservation.
After the waiting checkpoint commits, emit TOOL_APPROVAL_REQUIRED then AGENT_WAITING with only
phase/tool/attempt/approval identifiers; never emit TOOL_FAILED or PHASE_COMPLETED for this wait.

### Ports

Ports live in `com.unfurl.foundry.substrate.ports` and all public methods accept `ExecutionContext` (reused from `substrate-ports`).

```java
public interface ModelProvider {
    ModelResponse complete(ModelRequest request, ExecutionContext context);
}

public interface EmbeddingProvider {
    EmbeddingResult embed(EmbeddingRequest request, ExecutionContext context);
}

public interface VectorStore {
    void upsert(String collection, List<Chunk> chunks, ExecutionContext context);
    RagResult query(RagQuery query, ExecutionContext context);
}

public interface ToolExecutor {
    ToolCallResult execute(ToolCallRequest request, ExecutionContext context);
}

public interface ToolRegistry {
    boolean hasTool(String toolName, ExecutionContext context);
    Optional<ToolExecutor> resolveTool(String toolName, ExecutionContext context);
    default Optional<ToolDescription> describeTool(String toolName, ExecutionContext context) { // slice 11
        return Optional.empty();
    }
}

public interface RagRetriever {
    RagResult retrieve(RagQuery query, ExecutionContext context);
}

public interface AgentRuntime {
    AgentRunState start(AgentDefinition agent, Map<String, Object> input, ExecutionContext context);
    AgentRunState resume(String runId, Map<String, Object> signal, ExecutionContext context);
    AgentRunState cancel(String runId, ExecutionContext context);
}

public interface AgentHarnessRuntime {
    AgentHarnessRunState start(AgentHarnessDefinition harness, Map<String, Object> input, ExecutionContext context);
    AgentHarnessRunState resume(String runId, Map<String, Object> signal, ExecutionContext context);
    AgentHarnessRunState cancel(String runId, ExecutionContext context);
}

public interface ProviderRegistry {
    boolean hasProvider(String name, ProviderKind kind, ExecutionContext context);
    Optional<ModelProvider> resolveModel(String name, ExecutionContext context);
    Optional<EmbeddingProvider> resolveEmbedder(String name, ExecutionContext context);
}

public interface CostGuardrail {
    GuardrailDecision check(CostAccounting accounting, ExecutionContext context);
}

public interface PermissionBridge {
    PermissionDecision check(String toolName, Map<String, Object> arguments, ExecutionContext context);
}

public interface ToolCallInterceptor {
    ToolCallDecision before(ToolCallRequest request, ExecutionContext context);
    ToolCallResult after(ToolCallRequest request, ToolCallResult result, ExecutionContext context);
}

public interface SemanticValidator {
    ValidationResult validate(Object value, Map<String, Object> source, ExecutionContext context);
}

public interface OutputSchemaValidator {
    ValidationResult validate(String schemaRef, Object value, ExecutionContext context);
}

public interface SemanticValidatorRegistry {
    Optional<SemanticValidator> resolve(String validatorRef, ExecutionContext context);
}

public interface AgentDelegate {
    AgentDelegationResult invoke(AgentDelegationRequest request, ExecutionContext context);
}

public interface ContextResourceProvider {
    ContextResource read(String resourceRef, ExecutionContext context);
}
```

Result types are immutable records or sealed interfaces. Do not throw for expected model, tool, retrieval, guardrail, or permission failures; return structured results and let the runner convert them into failed run state. `ProviderRegistry`, `ToolRegistry`, and the credential/loader behind them are *ports*: the per-tenant store, encryption, and concrete adapters are implemented in `unfurl-foundry`.

`ToolCallInterceptor` uses Chain of Responsibility semantics. Interceptors run in stable configured order before a tool is resolved/executed and in reverse order after a result is returned. A before decision may allow, deny, require approval, or replace arguments with a normalized map; it may never add permissions. An after decision may normalize, redact, or annotate a result but may not convert a policy denial into success. Foundry supplies concrete policy, approval, audit, and normalization interceptors; the substrate supplies the contract and an empty no-op chain.

`ToolCallDecision` carries `ALLOW`, `DENY`, or `REQUIRE_APPROVAL`, the current normalized
argument map, optional structured failure, and policy metadata. `ToolCallInterceptorChain` is the
Composite/Chain implementation used by the embedded runtime. It threads normalized arguments through
before interceptors, stops at the first non-allow decision, and applies after interceptors in reverse.
After interceptors may change existing output values or remove fields, and may append result metadata,
but cannot introduce a previously absent output field or turn a failed result into success. The embedded
runtime maps denial to a structured pre-execution failure, but approval-required decisions to the
typed waiting transaction above. A one-time approval token alone does not resume or regenerate an attempt.

The embedded engine now mints `ToolCallScope` (tenantId, agentRunId, phaseId, toolCallId) before every
tool-policy evaluation. `toolCallId` is a UUID distinct from provider `ToolCallRequest.callId`.
Scope metadata is threaded unchanged through the interceptor chain and validated before dispatch;
the final request retains it and the external boundary uses that same toolCallId. Caller context
metadata cannot supply these fields. A policy interceptor attempting to replace scope fails closed.
Foundry owns receipts and durable approval continuation; state-only embedded resume remains unchanged.

`SemanticValidator` is separate from JSON-schema validation. Schema validation establishes shape before or after projection; semantic validation checks claims such as totals, ranges, source grounding, and domain invariants. A phase may attach a bounded correction policy that feeds specific validation failures into another model turn. Exhaustion returns `VALIDATION_FAILED` or an escalation envelope, never an unbounded retry loop.

`OutputSchemaValidator` is the structural-validation port because schema resolution belongs to the host. The embedded runtime validates the raw structured output first, applies `outputMapping`, and only then resolves and invokes `semanticValidatorRef`. Missing declared schema or semantic bindings fail closed. Correction feedback is a provider-neutral JSON issue list appended as a user message; every retry re-enters the same structural, mapping, and semantic sequence. Both `maxAttempts` and `maxDurationMillis` are hard upper bounds.
Each rejected output emits `OUTPUT_VALIDATION_FAILED`; each permitted repair turn emits `OUTPUT_CORRECTION_REQUESTED` before the model call. Event metadata contains issue codes and attempt counters, never the rejected business payload.

`CorrectionProgressObserver.save(progress, context)` is a host callback with a no-I/O embedded default.
`CorrectionProgress` carries tenant (optional only embedded), run, phase, attempt, maximum attempts,
duration, exhaustion action, original start, status, and issue codes. Its metadata uses explicit ISO
start/deadline strings. The engine emits STARTED before validation, REPAIR_REQUESTED before projection,
and COMPLETED/EXHAUSTED/FAILED before returning the phase outcome. Active repair metadata is attached
to model requests. Progress writes propagate failures instead of fabricating completion; resume stays
state-only. Foundry owns durable receipts, call linkage, and recovery checks.

`AgentDelegate` is the Strategy port for coordinator/subagent invocation. The embedded strategy is sequential. Foundry may provide a concurrent and durable implementation, but must enforce explicit context projection, pinned references, lower-of budgets, permission and tool intersection, and structured child failure propagation.

`SequentialAgentDelegate` resolves only pinned child references, constructs child input solely from objective, explicit context projection, declared sources, and expected schema, intersects requested permissions with the caller context, narrows the resolved child definition to the effective tool scope, and composes every budget dimension using the lower non-null ceiling. It invokes children sequentially through `AgentRuntime`; it never copies a parent transcript or sibling result.

`ContextResourceProvider` is the read-only resource boundary for files, documents, schemas, and MCP resources selected into context. A resource has stable identity, media type, content or content reference, provenance, and metadata. Resource discovery, transport, credentials, caching, and persistence remain adapter/product responsibilities.

`CostGuardrail` evaluates the current `CostAccounting` against the resolved `AgentDefinition.budgetPolicy` and any outer execution envelope supplied by the caller. For flow-hosted `agentRef` invocations, flow passes the remaining workflow-run budget in `ExecutionContext.metadata()["outerBudgetRemainingUsd"]`; foundry/foundry-substrate guardrails apply the stricter of the agent cap and that outer value. The substrate shape remains a decision port only: it does not persist quota state or aggregate spend.

`BudgetPolicyCostGuardrail` is the concrete no-I/O default shipped in `foundry-substrate-ports`. It reads two metadata keys through `CostGuardrailContext`: `agentBudgetPolicy` (attached by `EmbeddedAgentRuntime` from `AgentDefinition.budgetPolicy`) and `outerBudgetRemainingUsd` (optionally supplied by a host such as flow). It enforces only the current in-memory accounting snapshot; persistent quota state and rate tables stay above the substrate.

`CostGuardrailContext.withAgentBudgetPolicy` uses BudgetPolicy.lowerOf for an inherited typed
agentBudgetPolicy and the agent-declared policy; a present non-BudgetPolicy value is rejected.
All spend/token ceilings survive this projection, including explicit zero. No I/O or durable
approval authority is introduced into the substrate by this helper.

### Offers And Composition

Offer fragments and AI invocables live in `com.unfurl.foundry.substrate.offers` and constitute the only place `unfurl-dcp` is imported.

- **Offer fragments** are DCP claim shapes (from `unfurl-dcp`) describing each AI capability a component exposes: operation name (`agent.run`, `tool.call`, `rag.search`, `provider.call`), input/output shape references, and cost-implication metadata. A component publishes these as part of its claim; fabric negotiates them; the broker registers the accepted ones.
- **Agent selection** is part of the `agent.run` request shape. The offer's `agent_selection` detail publishes it:
  the caller names the agent in the input field `agentRef` (`field`), as an exact `<id>@<version>` (`format`); without
  it the provider runs its configured default (`when_absent: default_agent`). `agent.run` is a capability: the offer and
  any contract made from it grant the capability and never name, list or limit agents. Which agents exist, and who may
  run them, is the provider's configuration and governance (Foundry LLD-management-api-and-operations, *`agent.run`:
  served contracts and agent selection*). `AiOffers.AGENT_REF` is the field name every consumer and provider shares.
- **Fault fragments** are the matching DCP `FaultPolicy` declarations for those offers. `foundry-substrate-offers` supplies canonical fault policies for `agent.run`, `skill.invoke`, `tool.call`, `rag.search`, and `provider.call`; passive catalog entries must still publish `faults.emitted: []`.
- **Module claims declare what their code uses from other substrate modules.** A need is required when the module
  cannot run without it, and optional when it runs without it. The engine's claim
  (`foundry-substrate-engine/.../unfurl-catalog.yaml`) needs:

  | Capability | Required? | Port or type the engine uses |
  |---|---|---|
  | `model-provider` | required | `ModelProvider` |
  | `tool.invoke` | required | `ToolRegistry`, a constructor argument; `DefaultToolRegistry` in tools implements it |
  | `prompt.compose` | required | `PromptAssembler`, which the engine builds itself |
  | `foundry.reference-resolution` | required | `DataReferenceResolver`, which the engine builds itself |
  | `rag.search` | **optional** | `RagRetriever` |

  `rag.search` is optional because the engine uses the retriever only when a phase names a RAG query *and* a retriever
  is supplied (REVIEW-embedded-engine-modularity-2026-10-31 B). All are `transport=in-process`, with the port or type as
  `shape`.

  Fabric matches each need to the module offering it, and nests a used module under its user (Fabric
  LLD-fabric-studio-api, *Containment derived from bindings*). So a composition shows the engine with tools, prompt,
  resolver and RAG under it.
- **Provider adapter claims** expose the neutral ports they implement. For example, a Spring AI adapter offers `model-provider`, `embedding-provider`, and `vector-store`; `spring-ai.*` bean names remain host-owned runtime leaf dependencies or metadata, never the capabilities consumed by Foundry, RAG, or Flowfoundry closure.
- **AI invocables** implement the substrate `ContractInvocable`:

```java
public final class AgentInvocation implements ContractInvocable {
    public String contractId() { ... }
    public String contractVersion() { ... }
    public ContractInvocationResult invoke(ContractInvocation invocation, ExecutionContext context) {
        // maps the frozen-contract invocation onto AgentRuntime.start(...) and back
    }
}
```

`ToolInvocation` and `RagInvocation` follow the same shape. These are what the `unfurl-dcp` broker registers into a host `CapabilityRegistry` on accept; they translate a frozen-contract invocation into a call on the corresponding port (`AgentRuntime`, `ToolExecutor`, `RagRetriever`) and map the structured result back. The substrate provides the invocables and the shapes; it never decides whether the contract should exist.

**Tool registrar shape [implemented].** The reverse direction — an in-process DCP component whose operations an agent host
exposes as tools — uses DCP's in-process component host (DCP HLD-C §6.1). The host asks the component's activation for a
registrar of this shape, so the component never depends on a host product and the host never imports component types.
It lives in `com.unfurl.foundry.substrate.offers`, the one package here that imports `unfurl-dcp`:

```java
/** A DCP CapabilityRegistrar whose accepted registrations an agent host can expose as tools. */
public interface ToolCapabilityRegistrar extends CapabilityRegistrar {
    /** Definitions of the accepted operations for the context's tenant only; nothing before acceptance. */
    List<ToolDefinition> definitions(ExecutionContext context);
    /** The accepted handle for a tool name in the context's tenant; revoked handles fail closed. */
    Optional<ToolExecutor> executor(String toolName, ExecutionContext context);
}
```

Each `ToolDefinition` carries the frozen contract id and version and the component's own required permission in its
metadata. A registrar must fence a handle on `unregister` and finish an active call before returning, so revocation
through the broker disables the tool. The Kotak Neo adapter's `KotakToolRegistrar` already has this shape.

For hosts that register AI capability directly into the substrate `CapabilityRegistry`, `foundry-substrate-ports` also ships four `NodeExecutor` adapters:

- `AgentRuntimeNodeExecutor` for `agent.run`
- `ToolExecutorNodeExecutor` for `tool.call`
- `RagRetrieverNodeExecutor` for `rag.search`
- `ModelProviderNodeExecutor` for `provider.call`

These are the flow-facing bridge: flow can resolve a normal substrate node executor while the implementation delegates to `AgentRuntime`, `ToolExecutor`, `RagRetriever`, or `ModelProvider` behind the port boundary.

### Recursive Projection Bridge

`foundry-substrate-offers` also provides the no-I/O recursive projection bridge for Studio inspection:

- `FoundryClaimProjector` maps `AgentDefinition` to structural DCP claims. Agent claims contain explicit `PHASE` claims; phase claims contain prompt, model, RAG, tool, and skill refs. Skill claims expand into their own prompt/model/RAG/tool refs.
- `FlowClaimProjector` maps `WorkflowDefinition` to structural DCP claims. Workflow claims contain node claims; nodes contain their `uses` target or a sub-workflow. `uses: agent:<id>` bridges to `urn:unfurl:foundry:agent:<id>`.
- `RecursiveProjectionRequestCli` is a bridge utility that reads workflow and agent YAML, merges the Flow and Foundry claim maps under an aggregate root claim, and writes the JSON body accepted by Fabric's `dynamic-dcp/project` route.

These projection claims are not runtime claims and do not replace catalog admission, DCP negotiation, or compile validation. They exist so design-time tools can inspect the actual workflow/agent topology without making Fabric depend on Flow or Foundry domain classes.

### Events

AI events live in `com.unfurl.foundry.substrate.events`, reusing the substrate `Event` envelope (and its `correlationId`/`integrityHash` metadata fields) with AI event types:

- `AGENT_STARTED`, `AGENT_COMPLETED`, `AGENT_FAILED`, `AGENT_CANCELLED`
- `PHASE_STARTED`, `PHASE_COMPLETED`, `PHASE_FAILED`, `PHASE_SKIPPED`
- `MODEL_INVOKED`, `TOKENS_CONSUMED`
- `TOOL_CALLED`, `TOOL_COMPLETED`, `TOOL_FAILED`
- `RAG_RETRIEVED`
- `GUARDRAIL_TRIPPED`

Event payloads are metadata-first: token counts, tool names, model refs, phase ids — never full prompts, model outputs, or retrieved chunk text by default.

---

## Execution Flow

`EmbeddedAgentRuntime` is sequential and in-process only — the AI peer of `EmbeddedExecutionEngine`.

Bootstrapping dependencies:

- `AgentRunStore`, usually in-memory.
- `EventSink`, usually `NoopEventSink` (reused from substrate).
- `ProviderRegistry` / `ModelProvider`, usually a no-op or echo provider in tests.
- `ToolRegistry`, `RagRetriever`, usually fakes in tests.
- `agentRef`/`toolRef` resolver.
- `CostGuardrail`, `PermissionBridge`; the embedded runner defaults to `BudgetPolicyCostGuardrail` for agent-owned budget ceilings and an allow-all permission bridge.
- `PolicyEvaluator`, usually `DefaultAllowAllPolicyEvaluator` (reused from substrate).

Start flow:

1. Validate policy action `agent.start`.
2. Validate the agent definition: unique phase ids, edge endpoints, no cycles outside conditional routing, references, conditions, tool refs, and model ref availability through `ProviderRegistry`.
3. Create `AgentRunState` with all phases `PENDING`, entry phases `READY`, run `RUNNING`.
4. Persist and emit `AGENT_STARTED`.
5. Loop while ready phases exist:
   - Pick the next ready phase by deterministic topological order.
   - **Resolve the phase input from agent input and completed upstream phase outputs (the resolver is wired here — see Gap A in the substrate review).**
   - Mark phase `RUNNING`, persist, emit `PHASE_STARTED`.
   - Assemble the prompt via `foundry-substrate-prompt` (rendering resolves references into `List<Message>`).
- If the phase declares a RAG query, call `RagRetriever`, emit `RAG_RETRIEVED`, and fold results into the prompt.
- Check `CostGuardrail`; the runner attaches the resolved `AgentDefinition.budgetPolicy` to `ExecutionContext` before the check. On a tripped budget, emit `GUARDRAIL_TRIPPED` and fail the phase.
- Call `ModelProvider.complete`, emit `MODEL_INVOKED` and `TOKENS_CONSUMED`, update `CostAccounting` with prompt/completion tokens, provider/model attribution, and `ModelResponse.estimatedCostUsd` (with legacy metadata fallback). The request includes the phase's allowed tool names as neutral `toolSchemas` so provider adapters with native tool/function calling can expose the same Foundry `ToolRegistry` surface.
- While the response contains tool calls and `maxToolIterations` is not exceeded: run the configured `ToolCallInterceptor` chain, check `PermissionBridge`, resolve the tool via `ToolRegistry`, execute, run after-call interceptors, emit `TOOL_CALLED`/`TOOL_COMPLETED`, append the tool result message, and call the model again. Tool result messages must serialize `ToolCallResult.output` as JSON, not Java object text, so every provider adapter receives the same machine-readable result shape. If the phase declares an `outputMapping` and that mapping fully resolves after the tool call set, the runtime may complete the phase from the mapped tool outputs without a second model turn; this is the deterministic path for execution phases whose terminal response is entirely grounded in tool results. Expected failures are returned as `StructuredFailure`; `retryable` is policy input, not permission to retry without a configured bound.
  Providers without native tool/function-calling support may return a structured JSON object containing a top-level `toolCalls` array. The runtime treats that as a provider-neutral tool-call envelope only after applying the same allow-list, permission, registry, iteration, and error checks used for native `ModelResponse.toolCalls`. A final `execution` response must be grounded in tool result messages or phase `outputMapping`; model text alone is not a substitute for tool execution.
   - On success, build structured phase output, mark `COMPLETED`, persist, emit `PHASE_COMPLETED`.
     The raw assistant content is always available as `output.content`. When the content is a JSON object, the
     runner exposes it as `output.json` and makes top-level fields available to `AgentPhase.outputMapping`. A phase
     with `outputMapping` resolves mappings against `$.output.content`, `$.output.json`, `$.output.<field>`, and
     `$.tools.<callId>.output`; unresolved mappings fail the phase with `OUTPUT_MAPPING_UNRESOLVED`.
     If an output schema is declared, validate the mapped output structurally and then invoke the configured `SemanticValidator`. A failed semantic validation may consume one bounded correction attempt with the validator's specific feedback; policy exhaustion produces a structured failure or escalation.
   - Evaluate conditional edges; mark non-matching branch phases `SKIPPED`; continue scanning pending phases in deterministic order. Conditions may use truthiness on a resolved reference or the small scalar equality subset `<reference> == '<literal>'` / `<reference> != '<literal>'`, which is sufficient for governed phase routing such as `kind == 'continue'`.
   - On failure, mark phase and run `FAILED`, persist, emit failure events, and stop.
6. If all reachable phases are `COMPLETED` or `SKIPPED`, mark the run `COMPLETED`, persist, emit `AGENT_COMPLETED`.

Resume flow:

- The in-memory runner captures approval suspend points; `resume(runId, signal, context)` reloads
  the current run state and returns it without executing a suspended transaction (8A.2b.4b).
- Authorized durable/distributed tool dispatch and streaming resume belong to `unfurl-foundry`.
  Capturing a real wait does not implement executing it; the embedded resume operation remains state-only.

Cancellation:

- Validate `agent.cancel`. Mark unfinished phases `CANCELLED`, run `CANCELLED`, persist, emit `AGENT_CANCELLED`.

In-memory `AgentRunStore`:

- Uses `ConcurrentHashMap<String, AgentRunState>`, returns defensive snapshots, does not persist to disk, and does not coordinate across processes.

Constraints:

- Phase topology is static and validated before execution.
- Execution is sequential only; no parallel phases, durability, or retries.
- The tool-call loop within a phase is bounded by `maxToolIterations`.
- Provider branching uses `ModelTurnOutcome`, never string matching against assistant text or a provider-native stop reason.
- No concrete model/embedding/vector calls happen in the substrate; they go through ports whose concrete bindings are supplied by foundry/adapters.

`EmbeddedAgentHarnessRuntime` is a sequential in-process control loop around `AgentRuntime`.

Harness state access is delegated to the neutral `AgentHarnessStateStore` Strategy. The default
constructor supplies an in-memory adapter and retains embedded behavior; durable hosts may inject an
adapter that restores the immutable harness definition together with its latest run snapshot. The
substrate defines no filesystem format, checkpoint schema, tenant repository, or migration policy.

Start flow:

1. Validate the `AgentHarnessDefinition`: id/version present, wrapped agent present, wrapped agent valid, positive turn budget.
2. Create an `AgentHarnessRunState` with status `RUNNING`, original input, latest input, and empty observations.
3. For each turn until `loopPolicy.maxTurns` or `loopPolicy.maxDurationMillis` is exceeded:
   - Call `AgentRuntime.start(harness.agent(), latestInput, context)`.
   - Extract the agent's structured terminal output from completed phase outputs. The last completed phase in declaration order is the terminal output unless the agent metadata names a terminal phase.
   - Record an `AgentHarnessObservation` with the agent run id/status, output, and interpreted decision.
   - If the agent run failed or cancelled, mark the harness `FAILED` or `CANCELLED`.
   - If the output is `kind: continue` and `nextInput` is an object, set that as the latest input and start the next turn.
   - If the output is `kind: clarify` or has non-empty `questions`, mark `WAITING_FOR_USER`.
   - If the output is `kind: gap` or has non-empty `unmet`, mark `GAP`.
   - Otherwise mark `COMPLETED`.
4. If the loop exhausts its policy without a terminal decision, mark `FAILED` with `HARNESS_MAX_TURNS_EXCEEDED` or `HARNESS_DEADLINE_EXCEEDED`.

Resume flow:

- The embedded harness resumes `WAITING_FOR_USER`, `WAITING_FOR_APPROVAL`, and `ESCALATED` executions
  restored by its state-store Strategy. It requires a non-empty signal and atomically claims RUNNING
  through that port before the next bounded turn. The store may sanitize and validate host control
  fields before returning the claimed execution. Durable identity and approval policy stay in Foundry.
- Durable suspend/resume, persisted recovery, and external scheduler ownership remain in `unfurl-foundry`.

Cancellation:

- Claim a `CANCELLED` snapshot through the same compare-and-set transition port. The embedded harness
  does not recall already dispatched inner runs; host stores preserve cancellation against stale writes.

---

## Composition Flow

The domain `BudgetPolicy.lowerOf(outer, inner)` is the shared pure budget composition Strategy.
It retains the lower non-null USD and token ceilings, clamps a default USD ceiling to a stricter
maximum, and preserves policy annotations. The sequential child delegate and product workflow
governance reuse this algebra; persistence, quota reservation, and billing remain product concerns.

Composition is the runtime side of dynamic capability addition, viewed from this layer's responsibility.

`unfurl-foundry-substrate` exposes, in `foundry-substrate-offers`:

- AI capability **offer fragments** that a component publishes in its DCP claim.
- AI **`ContractInvocable` implementations** (`AgentInvocation`, `ToolInvocation`, `RagInvocation`) that translate a frozen-contract invocation onto the corresponding port.

The `unfurl-dcp` broker (a depended-upon collaborator, not part of this layer) performs the deterministic accept/reject against the fabric-frozen contract and, on accept, registers these invocables into the host `CapabilityRegistry`:

```text
present claim (offers)                      [component]
        v
deterministic frozen-contract lookup        [unfurl-dcp broker]
   accept -> register offers                       |
        v                                          |
host CapabilityRegistry: uses -> ContractInvocable  <-- AgentInvocation/ToolInvocation/RagInvocation (this layer)
        v
host engine: resolveExecutor("agent.run") -> invoke over frozen contract (in-process via substrate
                                              InProcessContractDispatcher, or transport when separate)
```

Broker internals — claim matching, disposition, registration — are `unfurl-dcp`'s. This layer's contract with the broker is: *given an accepted frozen contract, here is the invocable that fulfils it.* Network DCP transport is not implemented here; the in-process path reuses the substrate dispatcher.

---

## Validation And Error Model

Use layered validation:

1. Jackson deserialization for shape.
2. Jakarta Validation for required fields and field-level constraints.
3. Explicit validation services for agent topology, reference validity, condition validity, tool-ref availability, model-ref availability, and offer-fragment well-formedness.

Error model:

- Expected failures return structured error records.
- Top-level error categories/codes: `VALIDATION`, `POLICY_DENIED`, `RESOLUTION`, `CONDITION`, `MODEL_FAILED`, `TOOL_FAILED`, `RETRIEVAL_FAILED`, `PROVIDER_MISSING`, `TOOL_MISSING`, `TOOL_NOT_ALLOWED`, `MAX_TOOL_ITERATIONS_EXCEEDED`, `SCHEDULE_STALLED`, `AGENT_NOT_COMPLETED`, `GUARDRAIL_TRIPPED`, `PERMISSION_DENIED`, `COMPOSITION`, `RUN_NOT_FOUND`, `CANCELLED`.
- Errors include location fields where applicable: agent id, phase id, edge id, tool name, model ref, reference expression, condition expression, run id, wait id, iteration index.
- Runtime exceptions are reserved for programmer errors and are wrapped at runner boundaries into structured run failures.
- Tool and delegation failures use `StructuredFailure`; `retryable=false` is terminal for automated retry, while `retryable=true` is eligible only under a configured retry policy and deadline.
- Empty success is represented as success with empty output or a zero count, not `NOT_FOUND` or `TOOL_FAILED`.

Serialization:

- Public models (agent, tool, prompt, offer fragment) must round-trip JSON and YAML stably.
- Wire-facing field names use lower camel case unless an upstream DCP/shared artifact requires otherwise.

---

## Enterprise Trust, Audit, And Compliance Considerations

The same boundary-not-integration approach as the deterministic substrate.

Contract trust:

- DCP owns frozen contract schema, the runtime broker, and signature verification; fabric owns signing; products own boot-time verification policy.
- The substrate provides offer fragments, `ContractInvocable` impls, `correlationId`, and optional `integrityHash` metadata so verified AI contracts can be invoked safely in-process.

Provider credentials and licensing:

- Per-tenant credential loading, encryption, and enforcement live in `unfurl-foundry`.
- The substrate must not start network calls, background checks, or vendor callbacks. Provider/Tool registries are injectable so products enforce local constraints before a model/tool call.

Audit:

- AI events reuse the substrate `Event` envelope and are metadata-first: token counts, tool names, model refs, phase ids — never full prompts/outputs/chunks by default.

Cost and metering:

- The substrate captures cost (`CostAccounting`, `TOKENS_CONSUMED`/`MODEL_INVOKED`/`TOOL_CALLED` events, `MetricsProvider` cost metrics) with full attribution metadata; it does not aggregate, persist, or bill.
- Reporting, rollup, quota/budget state, and usage/billing export live in `unfurl-foundry`, run in the customer's perimeter, and phone home to nothing; any vendor-side billing is a separate, consented export.
- `AgentDefinition.budgetPolicy` carries the agent-owned default/max budget and token ceilings that travel with `agentRef` resolution. `CostGuardrail` returns a per-call decision and may emit `GUARDRAIL_TRIPPED`; budgets and rate limits are enforced above, never persisted in the substrate.
- When a host supplies an outer run envelope, the effective agent cap is the lower of the resolved agent budget and the remaining outer budget. This lets flow remain deterministic and AI-free while foundry/foundry-substrate own the agent cost semantics.

Telemetry and auth:

- Trace/metrics go through substrate ports only; W3C trace context is neutral metadata in `ExecutionContext`. The substrate validates no tokens and fetches no JWKS; products translate identity into `ExecutionContext`.

No-phone-home:

- No class in `unfurl-foundry-substrate` may open sockets, use HTTP/model SDK clients, call Unfurl services, fetch remote keys, or emit telemetry directly. ArchUnit enforces the dependency side.

---

## Testing And Architecture Enforcement

Unit tests:

- Domain serialization and validation (agent, tool, prompt, offer fragment).
- `agentRef`/`toolRef` resolver parsing and missing-reference errors.
- Prompt assembly and reference resolution into ordered messages.
- Tool-call loop bounding by `maxToolIterations`.
- Cost accounting accumulation and guardrail decision plumbing.
- Runtime success, model/tool/retrieval failure, missing provider/tool, conditional branch skip, wait and resume, cancellation, context propagation, event sequence.
- Provider-native finish-reason mapping into every `ModelTurnOutcome` and provider-neutral termination behavior.
- Interceptor ordering, prerequisite denial, approval suspension, result normalization/redaction, and monotone permission behavior.
- Schema validation, semantic correction feedback, retry exhaustion, successful empty tool results, and retryable/non-retryable structured failures.
- Explicit child-agent context projection, lower-of budget, permission intersection, partial failure propagation, and deterministic aggregation.
- Offer-fragment well-formedness and `ContractInvocable` mapping (invocation in, port call, structured result out).

Property tests with jqwik:

- Reference resolution determinism for generated nested maps.
- Conditional-edge routing determinism for generated phase DAGs.
- Topological phase-scheduler determinism.
- Cost accounting associativity over generated usage sequences.

Architecture tests with ArchUnit:

- No model, embedding, vector, or HTTP SDK usage anywhere.
- No `unfurl-flow`, `unfurl-foundry`, or `unfurl-fabric` imports.
- `unfurl-dcp` imported only by `foundry-substrate-offers`.
- No web framework, DB, queue/cache, cloud, auth, or observability SDK usage.
- No production package depends on `foundry-substrate-testing`.
- Module dependency graph matches the allowed edges in this LLD.
- `foundry-substrate-domain`, `-ports`, `-prompt`, `-tools`, `-rag`, `-resolver`, `-offers` do not depend on `foundry-substrate-engine`.
- `foundry-substrate-testing` depends on every module needed for fixtures except `foundry-substrate-engine`, which depends on testing at test scope; this avoids a reactor cycle.

Enterprise tests:

- No-op providers/sinks perform no I/O.
- Events omit prompts, model outputs, and chunk text unless explicitly supplied by caller metadata.
- `correlationId` propagates from `ExecutionContext` to AI events and contract invocations.
- The composition path calls only `ContractInvocable`, never provider internals.

---

## Configurator and Console additions (implemented 2026-12-09, build-spec slice 8)

The substrate's half of unfurl-foundry's
[HLD](../../unfurl-foundry/docs/HLD-agent-configurator-and-console.md) and
[LLD](../../unfurl-foundry/docs/LLD-agent-configurator-and-console.md) for the Configurator and Console. Everything
here stays neutral: no persistence, transport or product code enters this repository.

**Domain (`foundry-substrate-domain`).**
- `AgentDefinition` gains `inputPolicyRefs` (ordered `List<String>`, empty by default) and `delegationPolicy`
  (`DelegationPolicy(int maxDepth)`, `maxDepth >= 1`, null by default). Existing constructors keep their meaning. Both
  components carry `@JsonInclude` (`NON_EMPTY`, `NON_NULL`), so every mapper, not only the canonical digest, omits them
  when unset and an existing definition serializes to the same bytes.
- `AgentToolRef` (Value Object) parses `agent:<id>@<version>`; anything else under the `agent:` prefix is invalid.
  `AgentToolRef.isAgentTool(ref)` tests the prefix, `AgentToolRef.of(definition)` collects every agent tool reference in
  `toolRefs` and in each phase's `allowedToolRefs`, in declaration order without duplicates.
- `AgentDefinitionValidator` refuses an `agent:` reference that is not exactly pinned (`AGENT_TOOL_REF_INVALID`), an
  agent with agent tools and no `delegationPolicy` (`DELEGATION_POLICY_REQUIRED`), a reference to its own identity
  (`AGENT_TOOL_SELF_REFERENCE`), and a blank or repeated input policy reference (`INPUT_POLICY_REF_INVALID`). Each
  message starts with its code. Whether a referenced agent exists is a product check (Foundry LLD 3.3).
- `ActivationFence(String activationRef, long token)` (delegation package, `token >= 1`).
- `ActivationFencedException` (delegation package, code `ACTIVATION_FENCED`): a write or a start by a holder whose fence
  is no longer the run's current fence. Foundry's durable stores raise the same type.
- `AgentDelegationRequest` gains `activationRef`, `childRunId` and `fence` (all present or all absent), and `input`
  (optional). When `input` is present it is the child's complete input, in place of the `{objective, context, sources}`
  projection: an agent tool's arguments are the worker's own input, validated against the worker's `inputSchema`, so a
  worker reads the same input whether it runs directly, as a composition task or as an agent tool. `objective` stays
  required and names the call.

**Ports (`foundry-substrate-ports`).**
- `AgentStartRequest(AgentDefinition agent, Map<String, Object> input, ExecutionContext context, String runId,
  ActivationFence fence)`: `runId` and `fence` are both present or both absent. It lives beside `AgentRuntime` because
  it carries the `ExecutionContext` of `substrate-ports`, which the domain does not depend on.
- `AgentRuntime` gains `start(AgentStartRequest)`. Its default implementation delegates the no-run-id form to the
  existing `start` and refuses a caller-given run id with `RUN_ID_NOT_SUPPORTED`, so a runtime that cannot honour it
  says so instead of starting a second run.
- `ActivationFencing` (Port): the host's per-run activation fence. `Optional<ActivationFence> fence(tenantId, runId)`
  and `boolean takeOver(tenantId, runId, Optional<ActivationFence> expected, ActivationFence next)`, which installs
  `next` iff the current fence equals `expected` (empty = none yet) and `next.token` is `expected.token + 1`, or 1.
  `<T> T whileCurrent(tenantId, runId, writer, Supplier<T> action)` (Guarded action) runs `action` under the run's fence
  lock iff `writer` is the current fence, and otherwise raises `ActivationFencedException`; `requireCurrent(tenantId,
  runId, writer)` is its check alone (a default method). Every fenced write runs inside `whileCurrent`, so the check and
  the write are one critical section with every `takeOver`; a store's own lock nests inside the fence lock, never the
  reverse, and `action` never spans an external send. Foundry's `ActivationFenceStore` extends the port; the engine ships
  `InMemoryActivationFencing`. A tenantless (embedded) run uses the tenant key `""`.
- `InputPolicy` (Chain of Responsibility): `InputPolicyDecision evaluate(InputPolicyRequest request, ExecutionContext
  context)`. The request carries the agent reference (`id@version`) and its input. The decision is `ALLOW`, `TRANSFORM`
  (replaced input, plus redactions as `InputRedaction(path, rule)` and never values) or `DENY` (`code`, safe
  `message`).
- `InputPolicyRegistry`: `Optional<InputPolicy> resolve(String policyRef, ExecutionContext context)`, as
  `SemanticValidatorRegistry` does for validators.

**Engine (`foundry-substrate-engine`).**
- `EmbeddedAgentRuntime` applies the agent's input policies in order before the first phase, each seeing the previous
  one's output. A `DENY` fails the run with `INPUT_POLICY_DENIED` before any model call; an unresolved reference (or no
  registry) fails it at start with `INPUT_POLICY_UNBOUND`. A run failed by its input policies stores an empty input, so
  a refused value is never retained; a transformed run stores only the transformed input. Without input policies
  nothing changes.
- `EmbeddedAgentRuntime.start(AgentStartRequest)` implements create-if-absent over its run store, with the same fence
  semantics as Foundry's durable runtime, so the embedded and durable paths pass the same delegation tests. It is
  constructed with an `ActivationFencing` (a new `InMemoryActivationFencing` by default; a durable host passes its own
  store) and runs every fenced write through its `whileCurrent`, so a fence check and the write it guards are one
  critical section with every takeover; hosts pass the same instance to their `DelegatingAgentTool`s. Under the child
  run's lock:
  1. the run's current fence differs from `request.fence` → `ActivationFencedException`;
  2. no run with that id → create it under that id and run it, the run carrying its writer fence;
  3. a run with the same definition and input → return its current state without executing again (the embedded runtime
     has no journal, so a non-terminal state is returned as it is and the caller treats it as unresolved). The start
     identity (definition and the caller's input) of each fenced run is kept in memory beside the in-memory run store
     for this comparison, by structural equality; it is never written to run state;
  4. otherwise → `IllegalStateException` with code `CHILD_RUN_CONFLICT`.

  Every later write of a fenced run (each state save) and every external call it makes (checked immediately before the
  call boundary, the embedded form of pre-send confirmation) compares the run's writer fence with the current one under
  the same lock and raises `ActivationFencedException` when it is stale. A stale writer therefore never commits state
  and never begins a send; a send already past that check completes once and is never repeated by the new holder, who
  receives the existing run (step 3). The host hooks a fenced run calls during its execution, the tool-call
  interceptors (`before` and `after`) and the correction-progress observer, run inside `whileCurrent` with the run's
  writer fence, so the evidence a host records from them is refused, with nothing written, once the run has been taken
  over; a hook makes no external send (it decides over host state). An unfenced run calls them as before. A tool continuation (`continueTool`) of a fenced run continues as the run's
  current holder, read from the `ActivationFencing` port (so a continuation assembled by a new engine instance, as a
  durable host does, stays fenced): the host serializes continuations of one run.

  Event order around a terminal save is a contract a host may count on (Foundry LLD-agent-configurator-and-console 8):
  every save that moves a run to a terminal status is followed, before any other event of that run, by exactly one
  terminal run event (`AGENT_COMPLETED`, `AGENT_FAILED` or `AGENT_CANCELLED`) of that run.

  Each `ExternalCallBoundary.Call` of a fenced run carries its writer: `Call.writer` is a
  `Writer(String runId, ActivationFence fence)` naming the fenced run and the fence it is written under, null for an
  unfenced run (the compatibility constructor leaves it null). The engine sets it to the run and its writer fence. A
  durable boundary uses it to fence its intent record and to confirm the writer immediately before the send (Foundry
  LLD-agent-configurator-and-console 5.5); `ExternalCallBoundary.direct()` ignores it. A host whose call belongs to one
  run but is fenced by another (a composition's child-agent call, fenced by the child run's fence) names the fenced run
  in `Writer.runId`.

  A durable host's start identity is its own: the embedded engine's in-memory comparison (step 3) covers only runs that
  engine instance started, so a host that assembles a new engine per start (Foundry) compares the stored identity
  itself, under the same fence lock, before delegating the create to the engine.

  The scenarios of Foundry's LLD 11.1 hold against the embedded runtime with these rows
  (`EmbeddedActivationFencingTest`, and through the tool in `DelegatingAgentToolTest`):

  | Pause point of A | Expected |
  |---|---|
  | P1 before its start | A's start → `ACTIVATION_FENCED`; B's child executes once |
  | P2/P3 after its start, before the pre-send confirmation | A's confirmation fails, A sends nothing and commits nothing; B receives the run unresolved |
  | P4 after confirmation, before the send | A sends once; A's next state write → `ACTIVATION_FENCED`; B receives the run unresolved and sends nothing; one send |
  | P5 after the send, before its result is recorded | as P4 |
  | P6 after the result, before A's state commit | A's commit → `ACTIVATION_FENCED`; one send |

  Through a delegate, "unresolved" is the structured failure `CHILD_OUTCOME_UNRESOLVED`; a durable host resolves it
  from its journal instead (Foundry LLD 5.5, 5.6).
- `DelegatingAgentTool` (Adapter: `AgentDelegate` as a `ToolExecutor`). Constructed per supervisor with the supervisor's
  agent id, the worker's `AgentToolRef`, the supervisor's `DelegationPolicy`, the `AgentDelegate`, the host's
  `ActivationFencing` and an `AgentEventSink`:
  - The activation id is `<agentRunId>/<phaseId>/<toolCallId>`, all three read with
    `ToolCallScope.from(request.metadata())`. `toolCallId` is the engine's own attempt identity, minted per call and
    kept across continuations. It is never `ToolCallRequest.callId`, the provider's correlation id, which a model may
    repeat within a phase and which would reuse a previous child or raise `CHILD_RUN_CONFLICT`. A request without a
    tool-call scope is refused with `TOOL_CALL_SCOPE_MISSING`.
  - The child run id is `child-` plus the unpadded base64url SHA-256 of `tenantKey + "\n" + activationId`.
  - It increments `ExecutionContext.metadata["unfurl.delegationDepth"]` (absent = 0), refusing beyond `maxDepth` with the
    structured failure `DELEGATION_DEPTH_EXCEEDED` before any takeover or start.
  - It takes over the child run (read the fence, `takeOver` to the next token under the activation id); a lost
    takeover is the structured failure `ACTIVATION_FENCED` and nothing starts.
  - It invokes the delegate with `activationRef`, `childRunId`, `fence` and `input` = the tool arguments. A successful
    terminal returns its `output`; a structured failure returns as the tool's structured failure.
  - It publishes `DELEGATION_STARTED` before the delegate call and `DELEGATION_COMPLETED` after it, on the
    supervisor's run and phase.
- `SequentialAgentDelegate` uses `start(AgentStartRequest)` when the request carries a child run id, and the request's
  `input` when present. It carries `unfurl.delegationDepth` from the caller's context into the child's. An
  `ActivationFencedException` returns the structured failure `ACTIVATION_FENCED`; `CHILD_RUN_CONFLICT` returns as that
  failure code. A returned child that is still `RUNNING` (an adopted run the embedded runtime cannot recover) returns
  the structured failure `CHILD_OUTCOME_UNRESOLVED`, never a fabricated result. Its permission intersection, tool
  narrowing and lower-of budget are unchanged, and narrowing keeps the child's `inputPolicyRefs` and
  `delegationPolicy`.

**Serialization.** `CanonicalAgentDefinitionDigest` omits an empty `inputPolicyRefs` and a null `delegationPolicy`, so
existing digests are unchanged. `CanonicalAgentDefinitionDigestGoldenTest` pins the canonical bytes and digests of
fixtures recorded before the change.

**Events.** `AgentEventType` adds `INPUT_POLICY_APPLIED`, `INPUT_POLICY_DENIED`, `DELEGATION_STARTED` and
`DELEGATION_COMPLETED`. Payloads stay metadata-only: policy reference, decision kind, redacted paths with their rules,
worker reference, child run id and activation id.

### Validation issues (build-spec slice 10, implemented 2026-12-09; Foundry Phase 10 slice 3)

Foundry's dry-run validate route (Foundry LLD-agent-configurator-and-console 10.1) answers every problem of a draft
with the element it concerns, so the Configurator can show it on that element. The validator therefore reports its
findings as data, not only as one exception message.

- **`AgentDefinitionIssue(String code, String path, String message)`** (Value Object, domain). `code` is a stable
  upper-case code, `path` an RFC 6901 JSON Pointer into the definition's JSON form (`""` is the whole definition), and
  `message` a sentence without the code. All three are required.
- **`AgentDefinitionValidator.issues(AgentDefinition)`** (Notification: collects, never throws) returns every issue in
  a fixed order: phase ids, dependencies, edges, references, agent tools, input policies, cycles. That is the order
  `validate` has always reported in. `validate(AgentDefinition)` throws `IllegalArgumentException("Invalid agent
  definition: " + "; "-joined "<code>: <message>")` when `issues` is not empty, so every existing caller and its
  refusal are unchanged. The coded messages of slice 8 keep their exact text, and the earlier uncoded ones now start
  with their code.

  | Code | Path | Issue |
  |---|---|---|
  | `PHASE_ID_INVALID` | `/phases/{i}/id` | the id is missing or does not match `^[a-zA-Z_][a-zA-Z0-9_-]*$` |
  | `PHASE_ID_DUPLICATE` | `/phases/{i}/id` | a later phase repeats an id |
  | `PHASES_REQUIRED` | `/phases` | no phase |
  | `PHASE_DEPENDENCY_UNKNOWN` | `/phases/{i}/dependencies/{j}` | a dependency names no phase |
  | `EDGE_PHASE_UNKNOWN` | `/edges/{i}/from`, `/edges/{i}/to` | an edge end names no phase |
  | `MODEL_REF_UNDECLARED` | `/defaultModelRef`, `/phases/{i}/modelRef` | `metadata.modelRefs` is declared and does not list the model |
  | `PROMPT_TEMPLATE_REF_UNDECLARED` | `/phases/{i}/promptTemplateRef` | `metadata.promptTemplateRefs` is declared and does not list the template |
  | `TOOL_REF_UNDECLARED` | `/phases/{i}/allowedToolRefs/{j}` | `toolRefs` is declared and does not list the tool |
  | `AGENT_TOOL_REF_INVALID` | where the reference is first declared: `/toolRefs/{j}` or `/phases/{i}/allowedToolRefs/{j}` | an `agent:` reference that is not exactly pinned |
  | `AGENT_TOOL_SELF_REFERENCE` | as above | the agent names itself |
  | `DELEGATION_POLICY_REQUIRED` | `/delegationPolicy` | agent tools without a delegation bound |
  | `INPUT_POLICY_REF_INVALID` | `/inputPolicyRefs/{i}` | a blank or repeated policy reference |
  | `PHASE_CYCLE` | `/phases` | dependencies and edges form a cycle |

  An agent-tool reference declared in several places is reported once, at its first declaration (`toolRefs` first,
  then each phase in order), as before. Paths use indices, never ids: an id can be any text, and the index is what a
  caller holding the JSON can always find again. Pointer segments are escaped as RFC 6901 requires (`~0`, `~1`).
- **Not covered here.** Value rules enforced by the records' own constructors (for example `maxToolIterations >= 0`, a
  correction policy's duration, a budget's ceilings, `DelegationPolicy.maxDepth >= 1`) fail while a definition is
  built from JSON, before there is a definition to validate. The host reports that failure at the path its JSON reader
  gives (Foundry LLD-agent-configurator-and-console 10.1). Whether references resolve (tools, prompts, models, agents,
  input policies) is the host's check.

### Tool descriptions (build-spec slice 11; Foundry Phase 10 slice 5)

A supervisor's model has to know what each worker expects: an agent tool's arguments are the worker's whole input,
validated against the worker's `inputSchema` when the worker starts. Until now the engine offered every tool to the
model with the same open schema (`{type: object, additionalProperties: true}`) and the description `Foundry registered
tool: <name>`, because the `ToolRegistry` port could say only whether a tool exists. A registry can now describe a
tool.

- **`ToolDescription(String description, Map<String, Object> inputSchema)`** (Value Object, ports). `description` is
  required and not blank. `inputSchema` is required, a JSON Schema object, and frozen (an immutable deep copy).
- **`ToolRegistry.describeTool(String toolName, ExecutionContext context)`** returns `Optional<ToolDescription>`. It is
  a default method that answers `Optional.empty()`, so every existing registry, `DefaultToolRegistry` included, is
  unchanged. A registry answers only for a tool it would also resolve for the same context. A registry that decorates
  another forwards the names it does not own, as it does for `hasTool` and `resolveTool`.
- **The engine's tool schemas.** For each tool it offers in a phase (the phase's `allowedToolRefs`, else the agent's
  `toolRefs`, each one the registry has), the engine sends `{name, description, inputSchema}` from the registry's
  description when there is one, and the open entry otherwise. So a model request for undescribed tools is byte for
  byte what it was. The textual tool instructions for adapters without native tool calls are built from the same list,
  so they carry the description too. A description is guidance for the model only: the executor still validates its
  own arguments (an agent tool's worker refuses input that does not match its `inputSchema` at start), and nothing in
  the engine's tool loop, its journal or its checkpoints changes.

Tests: `EmbeddedToolDescriptionTest` (a described tool is offered with its description and schema, natively and in the
textual instructions; an undescribed tool and a registry that does not override `describeTool` are offered exactly as
before; a description never changes how a call is resolved or executed) and the ports' record test (`ToolDescription`
refuses a blank description and a missing schema, and freezes the schema).

### Worker waits (build-spec slice 11; Foundry Phase 10 slice 5)

A worker can stop before it finishes: its own tool may need an approval, or it may itself be a supervisor whose worker
waits. Before this slice `DelegatingAgentTool` returned such a worker's waiting envelope to its supervisor as a
successful tool result, so the supervisor's model read "waiting" as the worker's answer. Now the supervisor waits too
(product owner, 2026-12-10): its phase suspends on the worker, and once the worker has finished, a continuation reattaches
to the same worker run and hands its outcome to the supervisor as the tool's result.

- **`ToolCallWait(String kind, String reference, Map<String, Object> details)`** (Value Object, ports). `kind` is a
  non-blank upper-case token; this slice defines `WORKER`, whose `reference` is the worker's child run id and whose
  `details` are `{workerRef, childRunId, activationId, workerStatus}` (identifiers and the worker's waiting status, never
  input or output). `details` is frozen.
- **`ToolCallResult.pendingWait`** (new last component, `ToolCallWait`, null for every other result; omitted from JSON
  when null, so stored results encode as before; the existing constructors leave it null; `wait` would clash with
  `Object.wait()`). `ToolCallResult.waiting(wait)` builds a result with `success = false` and the structured failure
  `TOOL_WAITING` (`BUSINESS_RULE`, not retryable), so a consumer that does not know waits sees a failure, never an
  invented success. `withMetadata` and `withOutput` keep the wait. A result with a wait has no output.
- **`DelegatingAgentTool`.** A worker whose delegation result is a terminal with status `WAITING_FOR_USER`,
  `WAITING_FOR_APPROVAL` or `WAITING_FOR_WORKER` returns `ToolCallResult.waiting(new ToolCallWait("WORKER", childRunId,
  {workerRef, childRunId, activationId, workerStatus}))` with the usual identity metadata. `DELEGATION_COMPLETED`
  then carries `outcome: WAITING` and `workerStatus`; the payload stays metadata only.
- **`ToolSuspension`** gains `waitKind` and `waitReference` (both null for an approval; omitted from JSON when null, so a
  stored approval suspension reads and encodes as before). Exactly one of `approvalId` and `waitKind` is set. A worker
  suspension's request metadata is the sent request's: the tool-call scope, and the approval id when the call was
  approved before it was sent (an agent tool under an approval rule); `isApproval()` tells the two apart.
- **The engine suspends on a waiting result.** When a tool call's result has a `WORKER` wait, fresh or retained, the
  phase becomes `WAITING` with a `ToolSuspension` for that call: the same `toolCallId`, `waitKind` and `waitReference`
  from the wait, and the remaining batch starting at this call (as an approval suspension keeps it). The call is not added to the
  phase's tool calls, the cost and iteration count are those before it, and the phase output is `{kind:
  waiting_for_worker, agentRunId, phaseId, toolCallId, childRunId}`. The run is `WAITING`; the engine publishes
  `AGENT_WAITING`, and `TOOL_APPROVAL_REQUIRED` only for an approval suspension. A fenced run's suspension is written
  under its fence as every other save. The after-interceptors do not run on a waiting result (it has no output to
  normalize); they run on the call's final result when it resumes. A wait of any other kind stays the failure
  `TOOL_WAITING` it is.
- **Continuation.** `continueTool` accepts a worker suspension exactly as an approval one: the retained call is executed
  by the host's `SuspendedToolExecutor` (which, for an agent tool, reattaches to the worker). A retained call whose result
  is waiting again suspends again under the same `toolCallId`; a final result continues the loop as any tool result.
- **Statuses.** `AgentTerminalStatus.WAITING_FOR_WORKER`; `TerminalEnvelopeNormalizer` maps `kind:
  waiting_for_worker` to it. `AgentHarnessStatus.WAITING_FOR_WORKER`: the harness's decision for a `WAITING` child
  whose waiting phase is suspended on a worker (an approval suspension stays `WAITING_FOR_APPROVAL`), with decision kind
  `waiting_for_worker`. `continueChild` treats it as it treats a child approval: the same child, continued by the host,
  replaces the last observation without spending a turn. A delegation result for a child waiting on a worker is the
  terminal with status `WAITING_FOR_WORKER`, so a supervisor of a supervisor waits in turn.

Tests: `EmbeddedWorkerWaitTest` (a worker waiting for approval suspends its supervisor's phase with a worker suspension
and no tool result; continuing after the worker completes reattaches to the same child and feeds its output to the
model; a worker still waiting re-suspends under the same tool-call id; a supervisor of a supervisor waits with
`WAITING_FOR_WORKER`; a stored approval suspension encodes byte for byte as before), the records' tests
(`ToolCallResult.waiting`, `ToolSuspension`'s one-of rule), `TerminalEnvelopeNormalizerTest` and the harness test (a
supervisor child waiting on a worker is `WAITING_FOR_WORKER`, its continuation replaces the observation).

## Implementation Sequence

1. Create the Maven multi-module skeleton, centralized dependency/plugin management, JDK 21 compiler settings, coordinated publishing version, Maven Enforcer rules, ArchUnit baseline, and the dependency on `unfurl-substrate` (+ `unfurl-dcp` for the `offers` module only).
2. Implement domain models (agent, phase, tool, message, prompt, model, rag, embedding, run state), Jackson configuration, and `AgentDefinitionValidator`.
3. Implement AI ports, structured result/error types, and no-op/fake defaults.
4. Implement prompt/message assembly with reference resolution.
5. Implement tool invocation shapes and `DefaultToolRegistry`.
6. Implement RAG query/result/provenance shapes and the retriever port surface.
7. Implement `agentRef`/`toolRef` resolution with unit/property tests.
8. Implement offer fragments and `ContractInvocable` impls (`AgentInvocation`, `ToolInvocation`, `RagInvocation`) against `unfurl-dcp` claim/contract types.
9. Implement the in-memory `AgentRunStore` and `EmbeddedAgentRuntime`, with the resolver wired into
   phase-input/condition paths and approval-wait capture. `resume()` is a state-only query; authorized
   execution from a persisted transaction is a Foundry-owned continuation boundary.
10. Implement AI event schema and metadata-safe event builders.
11. Implement downstream testing fixtures (echo provider, static embedder, in-memory vector store, recording tool executor).
12. Complete coverage, architecture, and enterprise guardrail tests before flow and foundry consume the library.
13. Add provider-neutral `ModelTurnOutcome`, `StructuredFailure`, `AgentTerminalEnvelope`, and compatibility migration for legacy finish/kind fields.
14. Add `ToolCallInterceptor`, `SemanticValidator`, and `AgentDelegate` ports with no-I/O defaults and embedded-runtime integration.
15. Add `ContextPolicy`, explicit child context projection, schema/semantic validation, and bounded correction/delegation behavior.
