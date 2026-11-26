package lab.flashsale.saleapi.service;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import lab.flashsale.common.token.TokenSigner;
import lab.flashsale.common.token.TokenType;
import lab.flashsale.saleapi.port.OrderGateway;
import lab.flashsale.saleapi.port.PayReply;

/**
 * Paying for a hold: checks the access token here first, then forwards it to order-service, which checks it again
 * and takes the user from its sub. Safe to repeat: order-service pays a hold at most once.
 */
public final class CheckoutService {

  /** Pay calls answered 503 because order-service did not answer in time or answered something unexpected. */
  public static final String UNAVAILABLE = "sale_api.pay.unavailable";

  private final OrderGateway orders;
  private final TokenSigner signer;
  private final Clock clock;
  private final Counter unavailable;

  public CheckoutService(OrderGateway orders, TokenSigner signer, Clock clock, MeterRegistry meters) {
    this.orders = orders;
    this.signer = signer;
    this.clock = clock;
    this.unavailable = meters.counter(UNAVAILABLE);
  }

  public PayResult pay(String accessToken) {
    if (signer.verify(accessToken, TokenType.ACCESS, clock.instant()).isEmpty()) {
      throw new InvalidTokenException();
    }
    return switch (orders.pay(accessToken)) {
      case PayReply.Paid(var orderId) -> new PayResult.Paid(orderId);
      case PayReply.Pending() -> new PayResult.Pending();
      case PayReply.Expired() -> throw new HoldExpiredException();
      case PayReply.Failed() -> throw new PaymentFailedException();
      case PayReply.Unauthorized() -> throw new InvalidTokenException();
      case PayReply.Unavailable() -> {
        unavailable.increment(); // the gateway logged why, at warning level
        throw new PaymentUnavailableException();
      }
    };
  }
}
