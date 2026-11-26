package lab.flashsale.saleapi.port;

import java.util.UUID;

/** What order-service answered to a pay call. */
public sealed interface PayReply {

  record Paid(UUID orderId) implements PayReply {}

  /** The provider's result comes later; repeat the call to learn it. */
  record Pending() implements PayReply {}

  /** No active hold: it expired, was released, or never existed. */
  record Expired() implements PayReply {}

  /** The provider declined; the hold was released. */
  record Failed() implements PayReply {}

  /** order-service refused the access token. */
  record Unauthorized() implements PayReply {}

  /** order-service did not answer in time, or answered something else. */
  record Unavailable() implements PayReply {}
}
