package lab.flashsale.orderservice.domain;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * What one reconciler pass must change, decided from what it read (pure: no I/O). Redis decided; the record follows.
 *
 * @param unrecordedHolds    active holds with no row in Postgres (their created event was lost)
 * @param unrecordedPayments paid users whose reservation is not recorded as paid (their paid event was lost)
 * @param endedReserved      rows still reserved whose hold is neither active nor paid (their released event was lost)
 * @param refundable         succeeded charges with no paid reservation and no active hold (money taken, no unit)
 */
public record ReconcilePlan(List<ActiveHold> unrecordedHolds, List<PaidReservation> unrecordedPayments,
    List<ReservationRow> endedReserved, List<SucceededCharge> refundable) {

  /**
   * @param recordedReserved rows Postgres had as reserved, read before Redis (so a reserve between the reads is not
   *                         taken for a lost hold)
   * @param recorded         the recorded status of every active or paid reservation
   */
  public static ReconcilePlan of(List<ReservationRow> recordedReserved, Map<UUID, ReservationStatus> recorded,
      List<ActiveHold> active, List<PaidReservation> paid, List<SucceededCharge> charges) {
    Set<UUID> activeIds = new HashSet<>();
    active.forEach(hold -> activeIds.add(hold.reservationId()));
    Set<UUID> paidIds = new HashSet<>();
    paid.forEach(user -> paidIds.add(user.reservationId()));
    return new ReconcilePlan(
        active.stream().filter(hold -> !recorded.containsKey(hold.reservationId())).toList(),
        paid.stream().filter(user -> recorded.get(user.reservationId()) != ReservationStatus.PAID).toList(),
        recordedReserved.stream().filter(row -> !activeIds.contains(row.id()) && !paidIds.contains(row.id()))
            .toList(),
        charges.stream()
            .filter(charge -> !paidIds.contains(charge.reservationId()) && !activeIds.contains(charge.reservationId()))
            .toList());
  }

  /** The kinds of gap a plan repairs. */
  public enum Gap { UNRECORDED_HOLD, UNRECORDED_PAYMENT, ENDED_RESERVED }

  /** One planned repair: which reservation, and which kind of gap it is. */
  public record Suspect(Gap gap, UUID reservationId) {}

  /** Every repair this plan would make. */
  public Set<Suspect> suspects() {
    Set<Suspect> suspects = new HashSet<>();
    unrecordedHolds.forEach(hold -> suspects.add(new Suspect(Gap.UNRECORDED_HOLD, hold.reservationId())));
    unrecordedPayments.forEach(user -> suspects.add(new Suspect(Gap.UNRECORDED_PAYMENT, user.reservationId())));
    endedReserved.forEach(row -> suspects.add(new Suspect(Gap.ENDED_RESERVED, row.id())));
    return suspects;
  }

  /**
   * Only the repairs also planned last pass, for the same kind of gap: a gap seen once may be an event still in
   * flight (the consumer a little behind), and repairing it would write guesses (a payment's reference and time) the
   * real event could no longer correct. The same gap a pass later is a lost event; a different gap for the same
   * reservation (its hold last pass, its payment now) is a new suspect. Refunds are kept as they are: charges are
   * read first.
   */
  public ReconcilePlan seenBefore(Set<Suspect> lastPass) {
    return new ReconcilePlan(
        unrecordedHolds.stream()
            .filter(hold -> lastPass.contains(new Suspect(Gap.UNRECORDED_HOLD, hold.reservationId()))).toList(),
        unrecordedPayments.stream()
            .filter(user -> lastPass.contains(new Suspect(Gap.UNRECORDED_PAYMENT, user.reservationId()))).toList(),
        endedReserved.stream().filter(row -> lastPass.contains(new Suspect(Gap.ENDED_RESERVED, row.id()))).toList(),
        refundable);
  }

  /** Paid reservations one side has and the other doesn't, after the repairs. */
  public record PaidGap(Set<UUID> onlyInPostgres, Set<UUID> onlyInRedis) {

    public static PaidGap of(Set<UUID> recordedPaid, Set<UUID> redisPaid) {
      Set<UUID> onlyInPostgres = new HashSet<>(recordedPaid);
      onlyInPostgres.removeAll(redisPaid);
      Set<UUID> onlyInRedis = new HashSet<>(redisPaid);
      onlyInRedis.removeAll(recordedPaid);
      return new PaidGap(onlyInPostgres, onlyInRedis);
    }

    public boolean isEmpty() {
      return onlyInPostgres.isEmpty() && onlyInRedis.isEmpty();
    }
  }
}
