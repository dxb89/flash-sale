package lab.flashsale.common.event;

import java.util.Optional;

/** What happened, as written on the wire. */
public enum EventType {
  RESERVATION_CREATED("reservation.created"),
  ORDER_PAID("order.paid"),
  RESERVATION_RELEASED("reservation.released");

  private final String wireName;

  EventType(String wireName) {
    this.wireName = wireName;
  }

  public String wireName() {
    return wireName;
  }

  static Optional<EventType> fromWireName(String name) {
    for (EventType type : values()) {
      if (type.wireName.equals(name)) {
        return Optional.of(type);
      }
    }
    return Optional.empty();
  }
}
