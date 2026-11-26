package lab.flashsale.orderservice.service;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.util.UUID;
import lab.flashsale.common.delivery.EventDelivery;
import lab.flashsale.common.event.EventPayload;
import lab.flashsale.common.event.ReleaseReason;
import lab.flashsale.common.event.SaleEvent;
import lab.flashsale.orderservice.domain.Charge;
import lab.flashsale.orderservice.port.PaymentProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** The one rule for a payment that must not buy a unit: refund it once, count it, publish it. */
public final class Refunds {

  /** Payments refunded because they came after their hold ended, or never became an order. */
  public static final String REFUNDED = "order_service.payments.refunded";

  private static final Logger LOG = LoggerFactory.getLogger(Refunds.class);

  private final PaymentProvider provider;
  private final EventDelivery events;
  private final Clock clock;
  private final Counter refunded;

  public Refunds(PaymentProvider provider, EventDelivery events, Clock clock, MeterRegistry meters) {
    this.provider = provider;
    this.events = events;
    this.clock = clock;
    this.refunded = meters.counter(REFUNDED);
  }

  /** Refunds the reservation's charge; true when this call refunded it, false when it already was. */
  public boolean refund(String userId, UUID reservationId, String why) {
    if (!provider.refund(Charge.keyFor(reservationId))) {
      return false;
    }
    refunded.increment();
    LOG.warn("refunded the charge for {}: {}", reservationId, why);
    events.publish(SaleEvent.of(userId, reservationId, clock.instant(),
        new EventPayload.ReservationReleased(ReleaseReason.REFUNDED)));
    return true;
  }
}
