package lab.flashsale.orderservice.domain;

/** What the pay-confirm script did. */
public enum ConfirmResult {
  /** The hold is paid now: the unit is sold. */
  PAID,
  /** This order was already recorded: a retry or a second webhook. */
  ALREADY_PAID,
  /** The hold is gone (expired or released): the payment must be refunded. */
  HOLD_GONE
}
