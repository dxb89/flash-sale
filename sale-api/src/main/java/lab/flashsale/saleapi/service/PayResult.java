package lab.flashsale.saleapi.service;

import java.util.UUID;

/** A pay call that did not fail: paid, or still pending at the provider. */
public sealed interface PayResult {

  record Paid(UUID orderId) implements PayResult {}

  record Pending() implements PayResult {}
}
