package lab.flashsale.orderservice.domain;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** A reservation as Postgres records it; the expiry is unknown when a paid or released event came first. */
public record ReservationRow(UUID id, String userId, ReservationStatus status, Optional<Instant> expiresAt,
    int version) {}
