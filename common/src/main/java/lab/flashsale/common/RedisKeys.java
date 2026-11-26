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

  private RedisKeys() {}
}
