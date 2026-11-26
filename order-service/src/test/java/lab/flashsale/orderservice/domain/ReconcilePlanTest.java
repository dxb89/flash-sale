package lab.flashsale.orderservice.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ReconcilePlanTest {

  private static final Instant EXPIRES = Instant.parse("2026-11-26T10:10:00Z");
  private final UUID heldRecorded = UUID.randomUUID();
  private final UUID heldUnrecorded = UUID.randomUUID();
  private final UUID paidRecorded = UUID.randomUUID();
  private final UUID paidUnrecorded = UUID.randomUUID();
  private final UUID ended = UUID.randomUUID();
  private final UUID orphanCharge = UUID.randomUUID();

  @Test
  void eachGapBecomesItsRepairAndOnlyOrphanChargesAreRefunded() {
    List<ActiveHold> active = List.of(new ActiveHold("a", heldRecorded, EXPIRES),
        new ActiveHold("b", heldUnrecorded, EXPIRES));
    List<PaidReservation> paid = List.of(new PaidReservation("c", paidRecorded),
        new PaidReservation("d", paidUnrecorded));
    List<ReservationRow> reserved = List.of(row(heldRecorded), row(ended),
        row(paidUnrecorded)); // recorded reserved, paid in Redis: a payment to record, not a release
    Map<UUID, ReservationStatus> recorded = Map.of(heldRecorded, ReservationStatus.RESERVED,
        paidRecorded, ReservationStatus.PAID, paidUnrecorded, ReservationStatus.RESERVED);
    List<SucceededCharge> charges = List.of(new SucceededCharge("a", heldRecorded, "r1"),
        new SucceededCharge("c", paidRecorded, "r2"), new SucceededCharge("e", orphanCharge, "r3"));

    ReconcilePlan plan = ReconcilePlan.of(reserved, recorded, active, paid, charges);

    assertThat(plan.unrecordedHolds()).extracting(ActiveHold::reservationId).containsExactly(heldUnrecorded);
    assertThat(plan.unrecordedPayments()).extracting(PaidReservation::reservationId)
        .containsExactly(paidUnrecorded);
    assertThat(plan.endedReserved()).extracting(ReservationRow::id).containsExactly(ended);
    assertThat(plan.refundable()).extracting(SucceededCharge::reservationId).containsExactly(orphanCharge);
  }

  @Test
  void whenRedisAndTheRecordAgreeThereIsNothingToDo() {
    ReconcilePlan plan = ReconcilePlan.of(List.of(row(heldRecorded)),
        Map.of(heldRecorded, ReservationStatus.RESERVED, paidRecorded, ReservationStatus.PAID),
        List.of(new ActiveHold("a", heldRecorded, EXPIRES)), List.of(new PaidReservation("c", paidRecorded)),
        List.of(new SucceededCharge("c", paidRecorded, "r")));

    assertThat(plan).isEqualTo(new ReconcilePlan(List.of(), List.of(), List.of(), List.of()));
  }

  @Test
  void onlyRepairsAlsoPlannedLastPassAreMadeAndRefundsAreKept() {
    var plan = new ReconcilePlan(List.of(new ActiveHold("a", heldUnrecorded, EXPIRES)),
        List.of(new PaidReservation("d", paidUnrecorded)), List.of(row(ended)),
        List.of(new SucceededCharge("e", orphanCharge, "r")));

    assertThat(plan.suspects()).containsExactlyInAnyOrder(
        new ReconcilePlan.Suspect(ReconcilePlan.Gap.UNRECORDED_HOLD, heldUnrecorded),
        new ReconcilePlan.Suspect(ReconcilePlan.Gap.UNRECORDED_PAYMENT, paidUnrecorded),
        new ReconcilePlan.Suspect(ReconcilePlan.Gap.ENDED_RESERVED, ended));
    var confirmed = plan.seenBefore(
        Set.of(new ReconcilePlan.Suspect(ReconcilePlan.Gap.UNRECORDED_PAYMENT, paidUnrecorded)));
    assertThat(confirmed.unrecordedHolds()).isEmpty();
    assertThat(confirmed.unrecordedPayments()).extracting(PaidReservation::reservationId)
        .containsExactly(paidUnrecorded);
    assertThat(confirmed.endedReserved()).isEmpty();
    assertThat(confirmed.refundable()).hasSize(1);
  }

  /** A hold whose created event was in flight last pass, now paid with order.paid in flight: no repair yet. */
  @Test
  void aGapOfAnotherKindLastPassIsNotConfirmation() {
    var lastPass = new ReconcilePlan(List.of(new ActiveHold("d", paidUnrecorded, EXPIRES)), List.of(), List.of(),
        List.of());
    var now = new ReconcilePlan(List.of(), List.of(new PaidReservation("d", paidUnrecorded)), List.of(), List.of());

    assertThat(now.seenBefore(lastPass.suspects()).unrecordedPayments()).isEmpty();
    assertThat(now.seenBefore(now.suspects()).unrecordedPayments()).hasSize(1);
  }

  @Test
  void thePaidGapNamesWhatEachSideHasAlone() {
    var gap = ReconcilePlan.PaidGap.of(Set.of(paidRecorded, ended), Set.of(paidRecorded, paidUnrecorded));

    assertThat(gap.onlyInPostgres()).containsExactly(ended);
    assertThat(gap.onlyInRedis()).containsExactly(paidUnrecorded);
    assertThat(ReconcilePlan.PaidGap.of(Set.of(paidRecorded), Set.of(paidRecorded)).isEmpty()).isTrue();
  }

  private static ReservationRow row(UUID id) {
    return new ReservationRow(id, "u", ReservationStatus.RESERVED, Optional.of(EXPIRES), 0);
  }
}
