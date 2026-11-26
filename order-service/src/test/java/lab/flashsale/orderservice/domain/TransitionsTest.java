package lab.flashsale.orderservice.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import lab.flashsale.common.event.EventPayload;
import lab.flashsale.common.event.ReleaseReason;
import org.junit.jupiter.api.Test;

class TransitionsTest {

  private static final UUID ID = UUID.randomUUID();
  private static final Instant EXPIRES = Instant.parse("2026-11-26T10:10:00Z");
  private static final EventPayload CREATED = new EventPayload.ReservationCreated(EXPIRES);
  private static final EventPayload.OrderPaid PAID = new EventPayload.OrderPaid(UUID.randomUUID(), "ref",
      Instant.parse("2026-11-26T10:05:00Z"));
  private static final EventPayload RELEASED = new EventPayload.ReservationReleased(ReleaseReason.EXPIRED);

  private static Optional<ReservationRow> row(ReservationStatus status, Optional<Instant> expiresAt) {
    return Optional.of(new ReservationRow(ID, "u", status, expiresAt, 3));
  }

  @Test
  void createdInsertsAReservedRow() {
    assertThat(Transitions.decide(Optional.empty(), "u", ID, CREATED)).isEqualTo(Decision.of(
        new RecordChange.InsertReservation(ID, "u", ReservationStatus.RESERVED, Optional.of(EXPIRES))));
  }

  @Test
  void paidMovesAReservedRowToPaidAndAddsTheOrder() {
    assertThat(Transitions.decide(row(ReservationStatus.RESERVED, Optional.of(EXPIRES)), "u", ID, PAID))
        .isEqualTo(Decision.of(new RecordChange.UpdateStatus(ID, ReservationStatus.PAID, 3),
            new RecordChange.InsertOrder(PAID.orderId(), ID, "ref", PAID.paidAt())));
  }

  @Test
  void releasedMovesAReservedRowToReleased() {
    assertThat(Transitions.decide(row(ReservationStatus.RESERVED, Optional.of(EXPIRES)), "u", ID, RELEASED))
        .isEqualTo(Decision.of(new RecordChange.UpdateStatus(ID, ReservationStatus.RELEASED, 3)));
  }

  @Test
  void aPaidOrReleasedEventThatComesFirstCreatesTheRowItself() {
    assertThat(Transitions.decide(Optional.empty(), "u", ID, PAID).changes()).containsExactly(
        new RecordChange.InsertReservation(ID, "u", ReservationStatus.PAID, Optional.empty()),
        new RecordChange.InsertOrder(PAID.orderId(), ID, "ref", PAID.paidAt()));
    assertThat(Transitions.decide(Optional.empty(), "u", ID, RELEASED).changes()).containsExactly(
        new RecordChange.InsertReservation(ID, "u", ReservationStatus.RELEASED, Optional.empty()));
  }

  @Test
  void aLateCreatedOnlyFillsTheExpiry() {
    Decision decision = Transitions.decide(row(ReservationStatus.PAID, Optional.empty()), "u", ID, CREATED);

    assertThat(decision.changes()).containsExactly(new RecordChange.FillExpiry(ID, EXPIRES));
    assertThat(decision.stale()).isPresent();
  }

  @Test
  void everyMoveOutOfAFinalStatusIsStaleAndChangesNothing() {
    for (ReservationStatus done : new ReservationStatus[] {ReservationStatus.PAID, ReservationStatus.RELEASED}) {
      for (EventPayload event : new EventPayload[] {PAID, RELEASED}) {
        Decision decision = Transitions.decide(row(done, Optional.of(EXPIRES)), "u", ID, event);
        assertThat(decision.changes()).as("%s on %s", event.type(), done).isEmpty();
        assertThat(decision.stale()).isPresent();
      }
    }
    assertThat(Transitions.decide(row(ReservationStatus.RESERVED, Optional.of(EXPIRES)), "u", ID, CREATED)
        .changes()).isEmpty();
  }
}
