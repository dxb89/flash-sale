package lab.flashsale.saleapi.service;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import lab.flashsale.common.delivery.EventDelivery;
import lab.flashsale.common.event.EventPayload;
import lab.flashsale.common.event.SaleEvent;
import lab.flashsale.common.token.Token;
import lab.flashsale.common.token.TokenSigner;
import lab.flashsale.common.token.TokenType;
import lab.flashsale.saleapi.domain.Hold;
import lab.flashsale.saleapi.port.ReserveOutcome;
import lab.flashsale.saleapi.port.StockGate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** The sale: its public view, and reserving one unit per admitted user through the stock gate. */
public final class SaleService {

  /**
   * After the stock gate says sold out, this instance answers sold_out without running the stock gate for this long,
   * then asks it again, so units that come back (expired holds) are sold again. A user with a claim still gets the
   * script's answer (a replay's original hold, already_reserved): read-only lookups, never the script.
   */
  static final Duration SOLD_OUT_FLAG = Duration.ofSeconds(1);

  /** Views answered with the last known stock because Redis failed. */
  public static final String STALE_VIEWS = "sale_api.view.stale";

  private static final Logger LOG = LoggerFactory.getLogger(SaleService.class);

  private final StockGate gate;
  private final EventDelivery events;
  private final TokenSigner signer;
  private final Clock clock;
  private final SaleTerms terms;
  private final Counter staleViews;

  private volatile Instant soldOutUntil = Instant.MIN;
  private volatile long lastKnownStock;

  public SaleService(StockGate gate, EventDelivery events, TokenSigner signer, Clock clock, SaleTerms terms,
      MeterRegistry meters) {
    this.gate = gate;
    this.events = events;
    this.signer = signer;
    this.clock = clock;
    this.terms = terms;
    this.staleViews = meters.counter(STALE_VIEWS);
    this.lastKnownStock = terms.stock();
  }

  /** Startup, before traffic: preloads the stock and warms up event delivery. */
  public void prepare() {
    if (preloadStock()) {
      LOG.info("stock preloaded");
    }
    events.warmUp();
  }

  /** Sets the stock to the sale stock at startup, unless a running sale already set it. Returns whether it did. */
  boolean preloadStock() {
    boolean set = gate.initStock(terms.stock());
    long stock = gate.stock();
    if (!set && stock != terms.stock()) {
      LOG.warn("kept stock {} from a running sale; SALE_STOCK={} applies only to a fresh Redis", stock, terms.stock());
    }
    return set;
  }

  /** The public view. With Redis down it shows the last stock it read (the gate fails closed; this view degrades). */
  public SaleView view() {
    long stock;
    try {
      stock = Math.max(0, gate.stock());
      lastKnownStock = stock;
    } catch (RuntimeException e) {
      staleViews.increment();
      LOG.warn("stock unavailable, showing the last known value: {}", e.toString());
      stock = lastKnownStock;
    }
    SaleStatus status = SaleStatus.of(clock.instant(), terms.startAt(), stock);
    return new SaleView(terms.item(), terms.price(), SaleView.CURRENCY, status, stock);
  }

  /**
   * Reserves one unit for the user the access token names. Checks the token before anything else, so a request
   * without one never reaches Redis; a retry with the same key gets the original hold and publishes nothing.
   */
  public Hold reserve(String accessToken, String idempotencyKey) {
    Instant now = clock.instant();
    String userId = signer.verify(accessToken, TokenType.ACCESS, now).map(Token::subject)
        .orElseThrow(InvalidTokenException::new);
    IdempotencyKey key = new IdempotencyKey(idempotencyKey);
    if (now.isBefore(terms.startAt())) {
      throw new NotStartedException();
    }
    ReserveOutcome outcome;
    if (now.isBefore(soldOutUntil)) {
      // Only the gate's own answer arms the flag; a local sold_out must not extend it.
      outcome = gate.priorClaim(userId, key.value()).orElseThrow(SoldOutException::new);
    } else {
      outcome = gate.reserve(userId, key.value(), UUID.randomUUID(), terms.holdTtl(), now);
    }
    return switch (outcome) {
      case ReserveOutcome.Reserved(Hold hold) -> {
        events.publish(SaleEvent.of(userId, hold.reservationId(), now,
            new EventPayload.ReservationCreated(hold.expiresAt())));
        yield hold;
      }
      case ReserveOutcome.Replayed(Hold hold) -> hold;
      case ReserveOutcome.SoldOut() -> {
        soldOutUntil = now.plus(SOLD_OUT_FLAG);
        throw new SoldOutException();
      }
      case ReserveOutcome.AlreadyHolds(var hold) -> throw new AlreadyReservedException(hold);
      case ReserveOutcome.AlreadyPaid() -> throw new AlreadyReservedException(Optional.empty());
    };
  }
}
