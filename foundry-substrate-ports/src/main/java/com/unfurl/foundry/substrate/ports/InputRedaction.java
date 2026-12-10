package com.unfurl.foundry.substrate.ports;

/**
 * Value Object: one redaction an input policy applied, as the path it changed and the rule that changed it.
 *
 * <p>It never carries the original or the replacement value, so redactions can be published in events and stored in
 * history without leaking what was masked.
 */
public record InputRedaction(String path, String rule) {
    /** Validating constructor: both the path and the rule are named. */
    public InputRedaction {
        if (path == null || path.isBlank()) throw new IllegalArgumentException("redaction path is required");
        if (rule == null || rule.isBlank()) throw new IllegalArgumentException("redaction rule is required");
    }
}
