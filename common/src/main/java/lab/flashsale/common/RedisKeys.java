package lab.flashsale.common;

/** Every Redis key name the services share. Services use these constants, never their own spelling. */
public final class RedisKeys {

  /** Integer: the last queue position handed out. */
  public static final String QUEUE_SEQ = "wr:seq";
  /** Hash: userId to queue position, so a rejoin keeps its place. */
  public static final String QUEUE_USERS = "wr:users";
  /** Integer: the admitted cursor, the highest position allowed to reserve. */
  public static final String ADMITTED = "wr:admitted";
  /** String with TTL: whichever instance sets it runs this admission step. */
  public static final String ADMIT_TICK = "wr:tick";

  /** Integer: the stock, units neither held nor paid for (it starts at the sale stock, SALE_STOCK). */
  public static final String STOCK = "sale:stock";
  /** Sorted set: active holds, {@link HoldMember}s scored by expiry epoch ms. */
  public static final String HOLDS = "sale:holds";
  /**
   * Integer: paid users, counted by the pay-confirm script, so stock, holds and paid can be read in one atomic step.
   * Named outside the sale:paid:* pattern, which the per-user keys use.
   */
  public static final String PAID_COUNT = "sale:paid-count";
  /** List: encoded events whose publish failed, waiting to be republished. */
  public static final String RETRY = "sale:retry";

  /** String with TTL: the reservationId of the user's hold. */
  public static String hold(String userId) {
    return "sale:hold:" + userId;
  }

  /** A member of {@link #HOLDS}: {@code reservationId:userId}. The Lua scripts spell the same format. */
  public record HoldMember(String reservationId, String userId) {

    @Override
    public String toString() {
      return reservationId + ":" + userId;
    }

    /** Splits at the first colon: a reservation id (a UUID) has none. */
    public static HoldMember parse(String member) {
      int colon = member.indexOf(':');
      if (colon <= 0) {
        throw new IllegalArgumentException("not a hold member: " + member);
      }
      return new HoldMember(member.substring(0, colon), member.substring(colon + 1));
    }
  }

  /** String with TTL: the reservation id of the user's last declined payment, so a repeat pay learns it failed. */
  public static String paymentFailed(String userId) {
    return "sale:payfail:" + userId;
  }

  /** String: set once the user has paid, so they cannot reserve again. */
  public static String paid(String userId) {
    return "sale:paid:" + userId;
  }

  /** String: the mock payment provider's charge for one idempotency key (lab only, order-service). */
  public static String mockCharge(String idempotencyKey) {
    return "mockpay:charge:" + idempotencyKey;
  }

  /** String: set once the mock payment provider refunded this idempotency key (lab only, order-service). */
  public static String mockRefund(String idempotencyKey) {
    return "mockpay:refund:" + idempotencyKey;
  }

  /** String with TTL: {@code reservationId:expiresAtMs} of the reserve this key created. */
  public static String idempotency(String userId, String idempotencyKey) {
    return "sale:idem:" + userId + ":" + idempotencyKey;
  }

  private RedisKeys() {}
}
