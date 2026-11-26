package lab.flashsale.orderservice.domain;

/** What the provider answered for a charge. Pending: the result comes later through the webhook. */
public sealed interface PaymentResult {

  record Succeeded(String paymentRef) implements PaymentResult {}

  record Failed() implements PaymentResult {}

  record Pending() implements PaymentResult {}
}
