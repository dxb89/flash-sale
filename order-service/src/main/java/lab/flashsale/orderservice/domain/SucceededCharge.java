package lab.flashsale.orderservice.domain;

import java.util.UUID;

/** A charge the provider took and has not refunded. */
public record SucceededCharge(String userId, UUID reservationId, String paymentRef) {}
