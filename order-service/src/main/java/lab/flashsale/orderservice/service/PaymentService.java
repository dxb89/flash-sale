package lab.flashsale.orderservice.service;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import lab.flashsale.common.delivery.EventDelivery;
import lab.flashsale.common.event.EventPayload;
import lab.flashsale.common.event.ReleaseReason;
import lab.flashsale.common.event.SaleEvent;
import lab.flashsale.common.token.Token;
import lab.flashsale.common.token.TokenSigner;
import lab.flashsale.common.token.TokenType;
import lab.flashsale.orderservice.domain.Charge;
import lab.flashsale.orderservice.domain.Hold;
import lab.flashsale.orderservice.domain.PayOutcome;
import lab.flashsale.orderservice.domain.PaymentResult;
import lab.flashsale.orderservice.domain.PaymentWebhook;
import lab.flashsale.orderservice.domain.WebhookSignature;
import lab.flashsale.orderservice.port.HoldStore;
import lab.flashsale.orderservice.port.PaymentProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Paying for a hold. The charge's idempotency key is the reservation id, so a retried pay, or a pay and a webhook
 * racing, settle one charge into one order. Stock is never touched here: the pay-confirm script marks the hold paid,
 * the release script returns a failed payment's unit, and a success that comes after the hold ended is refunded.
 */
public final class PaymentService {

  /** Successful payments that came after their hold ended, refunded. */
  public static final String REFUNDED = "order_service.payments.refunded";
  /** Results that found nothing left to do: a failure for a hold already released, a refund already made. */
  public static final String STALE = "order_service.payments.stale";

  private static final Logger LOG = LoggerFactory.getLogger(PaymentService.class);

  private final HoldStore holds;
  private final PaymentProvider provider;
  private final EventDelivery events;
  private final TokenSigner signer;
  private final WebhookSignature webhookSignature;
  private final Clock clock;
  private final BigDecimal price;
  private final Duration holdTtl;
  private final Counter refunded;
  private final Counter stale;

  public PaymentService(HoldStore holds, PaymentProvider provider, EventDelivery events, TokenSigner signer,
      WebhookSignature webhookSignature, Clock clock, BigDecimal price, Duration holdTtl, MeterRegistry meters) {
    this.holds = holds;
    this.provider = provider;
    this.events = events;
    this.signer = signer;
    this.webhookSignature = webhookSignature;
    this.clock = clock;
    this.price = price;
    this.holdTtl = holdTtl;
    this.refunded = meters.counter(REFUNDED);
    this.stale = meters.counter(STALE);
  }

  /** Startup, before traffic: warms up event delivery. */
  public void prepare() {
    events.warmUp();
  }

  /**
   * Pays the hold of the user the access token names. Paid already: the same order again. A pending charge answers
   * pending; repeat the call to learn the outcome (paid, or payment_failed for a while after a decline).
   */
  public PayOutcome pay(String accessToken) {
    Instant now = clock.instant();
    String userId = signer.verify(accessToken, TokenType.ACCESS, now).map(Token::subject)
        .orElseThrow(InvalidTokenException::new);
    // The hold first, then paid: pay-confirm sets paid and deletes the hold in one step, so a confirm landing
    // between the two reads (a webhook racing this call) is seen as paid, never as no hold at all.
    Optional<Hold> current = holds.hold(userId);
    if (current.isEmpty()) {
      Optional<UUID> paid = holds.paidOrder(userId);
      if (paid.isPresent()) {
        return new PayOutcome.Paid(paid.get());
      }
      throw holds.paymentFailed(userId) ? new PaymentFailedException() : new HoldExpiredException();
    }
    Hold hold = current.filter(h -> now.isBefore(h.expiresAt())).orElseThrow(HoldExpiredException::new);
    return switch (provider.charge(new Charge(userId, hold.reservationId(), price))) {
      case PaymentResult.Succeeded(String paymentRef) -> {
        if (!succeeded(userId, hold.reservationId(), paymentRef)) {
          throw new HoldExpiredException(); // paid too late: refunded, no unit
        }
        yield new PayOutcome.Paid(hold.orderId());
      }
      case PaymentResult.Failed() -> {
        failed(userId, hold.reservationId());
        throw new PaymentFailedException();
      }
      case PaymentResult.Pending() -> new PayOutcome.Pending();
    };
  }

  /** The provider's final result for a pending charge. Safe to repeat: a second delivery changes nothing. */
  public void applyWebhook(String body, String signature) {
    if (!webhookSignature.verify(body, signature)) {
      throw new InvalidWebhookException();
    }
    PaymentWebhook webhook = PaymentWebhook.parse(body).orElseThrow(InvalidWebhookException::new);
    if (webhook.succeeded()) {
      succeeded(webhook.userId(), webhook.reservationId(), webhook.paymentRef());
    } else {
      failed(webhook.userId(), webhook.reservationId());
    }
  }

  /**
   * The charge succeeded: marks the hold paid and returns true, or, when the hold has already ended, refunds the
   * charge and returns false (the user gets no unit).
   */
  private boolean succeeded(String userId, UUID reservationId, String paymentRef) {
    UUID orderId = Hold.orderIdFor(reservationId);
    return switch (holds.confirmPaid(userId, reservationId, orderId)) {
      case PAID -> {
        events.publish(SaleEvent.of(userId, reservationId, clock.instant(),
            new EventPayload.OrderPaid(orderId, paymentRef, clock.instant())));
        yield true;
      }
      case ALREADY_PAID -> true;
      case HOLD_GONE -> {
        if (provider.refund(Charge.keyFor(reservationId))) {
          refunded.increment();
          LOG.warn("payment for {} came after its hold ended; refunded", reservationId);
          events.publish(SaleEvent.of(userId, reservationId, clock.instant(),
              new EventPayload.ReservationReleased(ReleaseReason.REFUNDED)));
        } else {
          stale(reservationId, "a late payment already refunded");
        }
        yield false;
      }
    };
  }

  /**
   * The charge was declined: returns the unit and remembers the decline, so a repeat pay learns it. Only a decline
   * that ended the hold is remembered: a late one for a hold already gone must not mark a newer hold as declined. A
   * repeat landing between the release and the record (a few ms) answers 410 instead of 402.
   */
  private void failed(String userId, UUID reservationId) {
    if (holds.release(userId, reservationId)) {
      holds.recordFailure(userId, reservationId, holdTtl);
      events.publish(SaleEvent.of(userId, reservationId, clock.instant(),
          new EventPayload.ReservationReleased(ReleaseReason.PAYMENT_FAILED)));
    } else {
      stale(reservationId, "a declined payment for a hold already released");
    }
  }

  private void stale(UUID reservationId, String what) {
    stale.increment();
    LOG.warn("nothing to do for {}: {}", reservationId, what);
  }
}
