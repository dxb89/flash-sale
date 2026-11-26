package lab.flashsale.orderservice.domain;

import java.util.UUID;

/** A user who paid, with the reservation they paid for (sale:paid:{userId}). */
public record PaidReservation(String userId, UUID reservationId) {}
