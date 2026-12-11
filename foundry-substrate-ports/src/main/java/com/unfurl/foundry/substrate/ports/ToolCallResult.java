package com.unfurl.foundry.substrate.ports;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.unfurl.foundry.substrate.failure.FailureCategory;
import com.unfurl.foundry.substrate.failure.StructuredFailure;

import java.util.Map;

/**
 * Value Object: the outcome of one tool call, as a tool executor returns it and interceptors normalize it.
 *
 * <p>A result is a success with output, a failure with a {@link StructuredFailure}, or (substrate LLD, <em>Worker
 * waits</em>) a call that has not finished because something it started is waiting: then {@link #pendingWait()} is
 * set, the
 * result is a failure {@code TOOL_WAITING} (so a consumer unaware of waits never reads it as a success), and it has no
 * output. The engine suspends the calling phase on such a result. {@code pendingWait} is omitted from JSON when null, so every
 * other result encodes as before.
 */
public record ToolCallResult(
        boolean success,
        Map<String, Object> output,
        String errorCode,
        String errorMessage,
        StructuredFailure failure,
        Map<String, Object> metadata,
        @JsonInclude(JsonInclude.Include.NON_NULL) ToolCallWait pendingWait
) {
    /** The failure code of a result whose call waits ({@link #waiting(ToolCallWait)}). */
    public static final String TOOL_WAITING = "TOOL_WAITING";

    /** Compatibility constructor: the six-field contract before waits; the result does not wait. */
    public ToolCallResult(boolean success, Map<String, Object> output, String errorCode, String errorMessage,
                          StructuredFailure failure, Map<String, Object> metadata) {
        this(success, output, errorCode, errorMessage, failure, metadata, null);
    }

    /**
     * Compatibility constructor: preserves the former four-field Java contract and promotes legacy
     * failures into the canonical structured failure representation.
     */
    public ToolCallResult(boolean success, Map<String, Object> output, String errorCode, String errorMessage) {
        this(success, output, errorCode, errorMessage, null, Map.of());
    }

    /** Compatibility constructor: preserves the Slice 2 five-field canonical Java contract. */
    public ToolCallResult(
            boolean success,
            Map<String, Object> output,
            String errorCode,
            String errorMessage,
            StructuredFailure failure) {
        this(success, output, errorCode, errorMessage, failure, Map.of());
    }

    /**
     * Canonical constructor: enforces agreement between success, legacy aliases, and structured failure; a waiting
     * result is a failure without output.
     */
    public ToolCallResult {
        output = output == null ? Map.of() : Map.copyOf(output);
        metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
        if (pendingWait != null && (success || !output.isEmpty())) {
            throw new IllegalArgumentException("a waiting tool result is a failure without output");
        }
        if (success) {
            if (failure != null) {
                throw new IllegalArgumentException("successful tool result cannot contain failure");
            }
            errorCode = null;
            errorMessage = null;
        } else {
            failure = failure == null
                    ? StructuredFailure.terminal(
                    errorCode == null || errorCode.isBlank() ? "TOOL_FAILED" : errorCode,
                    FailureCategory.INTERNAL,
                    errorMessage)
                    : failure;
            errorCode = failure.code();
            errorMessage = failure.message();
            if (output.isEmpty() && !failure.partialOutput().isEmpty()) {
                output = failure.partialOutput();
            }
        }
    }

/**
 * Factory method: creates the success result while keeping caller-facing defaults and validation in one place.
 */
    public static ToolCallResult success(Map<String, Object> output) {
        return new ToolCallResult(true, output, null, null, null, Map.of());
    }

    /**
     * Factory: represents a successful call with an intentionally empty result.
     */
    public static ToolCallResult emptySuccess() {
        return success(Map.of());
    }

/**
 * Factory method: creates the failure result while keeping caller-facing defaults and validation in one place.
 */
    public static ToolCallResult failure(String code, String message) {
        return failure(StructuredFailure.terminal(
                code == null || code.isBlank() ? "TOOL_FAILED" : code,
                FailureCategory.INTERNAL,
                message));
    }

    /**
     * Factory: creates a failed result whose structured failure is the canonical error payload.
     */
    public static ToolCallResult failure(StructuredFailure failure) {
        StructuredFailure required = java.util.Objects.requireNonNull(failure, "failure");
        return new ToolCallResult(false, required.partialOutput(), required.code(), required.message(), required, Map.of());
    }

    /**
     * Factory: a call that has not finished because {@code wait} is waiting. The result is the failure
     * {@code TOOL_WAITING} ({@code BUSINESS_RULE}, not retryable) carrying the wait's kind and reference as details.
     */
    public static ToolCallResult waiting(ToolCallWait wait) {
        ToolCallWait required = java.util.Objects.requireNonNull(wait, "wait");
        StructuredFailure failure = new StructuredFailure(TOOL_WAITING, FailureCategory.BUSINESS_RULE, false, null,
                "The tool call is waiting: " + required.kind() + " " + required.reference(), Map.of(),
                Map.of("waitKind", required.kind(), "waitReference", required.reference()), Map.of());
        return new ToolCallResult(false, Map.of(), failure.code(), failure.message(), failure, Map.of(), required);
    }

    /** Query: whether the call waits ({@link #pendingWait()} is set). */
    public boolean waits() {
        return pendingWait != null;
    }

    /** Copy factory: preserves outcome, output and wait while replacing policy/audit metadata. */
    public ToolCallResult withMetadata(Map<String, Object> newMetadata) {
        return new ToolCallResult(success, output, errorCode, errorMessage, failure, newMetadata, pendingWait);
    }

    /** Copy factory: preserves outcome metadata and wait while replacing normalized/redacted output. */
    public ToolCallResult withOutput(Map<String, Object> newOutput) {
        return new ToolCallResult(success, newOutput, errorCode, errorMessage, failure, metadata, pendingWait);
    }
}
