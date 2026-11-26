package lab.flashsale.saleapi.domain;

import java.time.Instant;
import java.util.UUID;

/** A user's hold on one unit, until {@code expiresAt} unless paid. */
public record Hold(UUID reservationId, Instant expiresAt) {}
