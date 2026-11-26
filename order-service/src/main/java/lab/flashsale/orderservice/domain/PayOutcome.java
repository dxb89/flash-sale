package lab.flashsale.orderservice.domain;

import java.util.UUID;

/** The answer to a pay call that did not fail: paid, or waiting for the provider's webhook. */
public sealed interface PayOutcome {

  record Paid(UUID orderId) implements PayOutcome {}

  record Pending() implements PayOutcome {}
}
