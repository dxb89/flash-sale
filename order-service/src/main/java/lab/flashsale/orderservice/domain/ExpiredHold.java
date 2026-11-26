package lab.flashsale.orderservice.domain;

import java.util.UUID;

/** A member of sale:holds whose expiry has passed: the sweeper's work item. */
public record ExpiredHold(String userId, UUID reservationId) {}
