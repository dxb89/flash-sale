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
  /** Sorted set: active holds, {@code reservationId:userId} scored by expiry epoch ms. */
  public static final String HOLDS = "sale:holds";
  /** List: encoded events whose publish failed, waiting to be republished. */
  public static final String RETRY = "sale:retry";

  /** String with TTL: the reservationId of the user's hold. */
  public static String hold(String userId) {
    return "sale:hold:" + userId;
  }

  /** String: set once the user has paid, so they cannot reserve again. */
  public static String paid(String userId) {
    return "sale:paid:" + userId;
  }

  /** String with TTL: {@code reservationId:expiresAtMs} of the reserve this key created. */
  public static String idempotency(String userId, String idempotencyKey) {
    return "sale:idem:" + userId + ":" + idempotencyKey;
  }

  private RedisKeys() {}
}
