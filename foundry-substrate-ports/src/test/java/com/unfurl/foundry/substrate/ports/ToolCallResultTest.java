package com.unfurl.foundry.substrate.ports;

import com.unfurl.foundry.substrate.failure.FailureCategory;
import com.unfurl.foundry.substrate.failure.StructuredFailure;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class ToolCallResultTest {
    /**
     * Category fixture: exposes every stable failure category to the parameterized contract test.
     */
    private static Stream<FailureCategory> failureCategories() {
        return Stream.of(FailureCategory.values());
    }

    /**
     * Verifies an empty result remains an explicit success without a synthesized not-found failure.
     */
    @Test
    void preservesSuccessfulEmptyOutput() {
        ToolCallResult result = ToolCallResult.emptySuccess();

        assertThat(result.success()).isTrue();
        assertThat(result.output()).isEmpty();
        assertThat(result.failure()).isNull();
    }

    /**
     * Verifies the former constructor remains source-compatible and promotes its aliases.
     */
    @Test
    void promotesLegacyFailureConstructor() {
        ToolCallResult result = new ToolCallResult(false, Map.of(), "LEGACY", "legacy failure");

        assertThat(result.failure().code()).isEqualTo("LEGACY");
        assertThat(result.failure().category()).isEqualTo(FailureCategory.INTERNAL);
        assertThat(result.errorCode()).isEqualTo("LEGACY");
    }

    /**
     * Verifies canonical structured failures retain partial output and retry metadata.
     */
    @Test
    void retainsStructuredFailureDetails() {
        StructuredFailure failure = new StructuredFailure(
                "RATE_LIMITED",
                FailureCategory.RATE_LIMIT,
                true,
                250L,
                "retry later",
                Map.of("accepted", 2),
                Map.of("limit", 10),
                Map.of("provider", "catalog"));

        ToolCallResult result = ToolCallResult.failure(failure);

        assertThat(result.output()).containsEntry("accepted", 2);
        assertThat(result.failure()).isEqualTo(failure);
        assertThat(result.failure().retryable()).isTrue();
    }

    /**
     * Verifies every public category survives promotion through the ToolCallResult boundary.
     */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.MethodSource("failureCategories")
    void supportsEveryFailureCategory(FailureCategory category) {
        ToolCallResult result = ToolCallResult.failure(
                StructuredFailure.terminal("CATEGORY_TEST", category, "failed"));

        assertThat(result.failure().category()).isEqualTo(category);
    }

    /** Worker waits: a waiting result is the failure TOOL_WAITING without output, and copies keep its wait. */
    @Test
    void waitingResultIsAFailureThatKeepsItsWait() {
        ToolCallWait wait = new ToolCallWait(ToolCallWait.WORKER, "child-1", Map.of("workerStatus", "WAITING_FOR_APPROVAL"));
        ToolCallResult result = ToolCallResult.waiting(wait);

        assertThat(result.success()).isFalse();
        assertThat(result.waits()).isTrue();
        assertThat(result.errorCode()).isEqualTo(ToolCallResult.TOOL_WAITING);
        assertThat(result.failure().category()).isEqualTo(FailureCategory.BUSINESS_RULE);
        assertThat(result.failure().retryable()).isFalse();
        assertThat(result.output()).isEmpty();
        assertThat(result.withMetadata(Map.of("k", "v")).pendingWait()).isEqualTo(wait);
        assertThat(result.withOutput(Map.of()).pendingWait()).isEqualTo(wait);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> result.withOutput(Map.of("x", 1)))
                .isInstanceOf(IllegalArgumentException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new ToolCallResult(true, Map.of(), null, null, null,
                Map.of(), wait)).isInstanceOf(IllegalArgumentException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new ToolCallWait("worker", "child-1", Map.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /** Worker waits: the wait is omitted from JSON when absent, so every other result encodes as before. */
    @Test
    void jsonOmitsAnAbsentWaitAndHidesQueries() throws Exception {
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        String plain = json.writeValueAsString(ToolCallResult.success(Map.of("a", 1)));
        String waiting = json.writeValueAsString(ToolCallResult.waiting(new ToolCallWait(ToolCallWait.WORKER, "child-1", Map.of())));

        assertThat(plain).doesNotContain("pendingWait").doesNotContain("waits");
        assertThat(waiting).contains("\"pendingWait\":{\"kind\":\"WORKER\",\"reference\":\"child-1\",\"details\":{}}")
                .doesNotContain("\"worker\"");
        assertThat(json.readValue(waiting, ToolCallResult.class).pendingWait())
                .isEqualTo(new ToolCallWait(ToolCallWait.WORKER, "child-1", Map.of()));
    }
}
