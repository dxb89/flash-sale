package lab.flashsale.orderservice.domain;

import java.time.Instant;
import java.util.UUID;

/** A member of sale:holds: a unit held, until the sweeper releases it or it is paid. */
public record ActiveHold(String userId, UUID reservationId, Instant expiresAt) {}
