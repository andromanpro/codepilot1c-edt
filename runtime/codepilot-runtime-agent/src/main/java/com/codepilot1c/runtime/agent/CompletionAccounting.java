/* SPDX-License-Identifier: AGPL-3.0-only */
package com.codepilot1c.runtime.agent;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.Optional;

import com.codepilot1c.runtime.provider.ProviderStreamEvent;

/** Optional provider-reported accounting, kept outside the model conversation. */
public record CompletionAccounting(String generationId, String model, String finishReason,
        Optional<ProviderStreamEvent.Usage> usage, Optional<BigDecimal> reportedCost,
        boolean invalidUsage, boolean invalidCost) {
    public CompletionAccounting {
        Objects.requireNonNull(usage, "usage");
        Objects.requireNonNull(reportedCost, "reportedCost");
        if (invalidUsage && usage.isPresent() || invalidCost && reportedCost.isPresent()) {
            throw new IllegalArgumentException("Invalid accounting cannot also contain a reported value");
        }
        usage.ifPresent(value -> {
            if (Math.addExact(value.inputTokens(), value.outputTokens()) != value.totalTokens()) {
                throw new IllegalArgumentException("Token accounting must be internally consistent");
            }
        });
        reportedCost.ifPresent(CompletionAccounting::validateCost);
    }

    static void validateCost(BigDecimal value) {
        if (value.signum() < 0 || value.scale() > 18
                || value.precision() > 30 || (long) value.precision() - value.scale() > 30) {
            throw new IllegalArgumentException("Reported cost must be finite, nonnegative and bounded");
        }
    }
}
