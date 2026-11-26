package lab.flashsale.orderservice.domain;

/** A reservation row's status in Postgres. Valid transitions: reserved → paid, reserved → released. */
public enum ReservationStatus {
  RESERVED("reserved"),
  PAID("paid"),
  RELEASED("released");

  private final String column;

  ReservationStatus(String column) {
    this.column = column;
  }

  public String column() {
    return column;
  }

  public static ReservationStatus fromColumn(String value) {
    for (ReservationStatus status : values()) {
      if (status.column.equals(value)) {
        return status;
      }
    }
    throw new IllegalArgumentException("unknown reservation status " + value);
  }
}
