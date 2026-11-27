package lab.flashsale.saleapi.service;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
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
  /**
   * Reserves by outcome (tag {@code outcome}): what the stock gate answered ({@link #outcome}), sold_out_local (the
   * local sold-out flag answered), not_started, invalid_token, invalid_key, and error (the gate failed, fail closed).
   */
  public static final String RESERVES = "sale_api.reserves";
  /** Units left in the stock gate, read at each scrape; NaN with Redis down. */
  public static final String STOCK = "sale_api.stock";

  private static final Logger LOG = LoggerFactory.getLogger(SaleService.class);

  private final StockGate gate;
  private final EventDelivery events;
  private final TokenSigner signer;
  private final Clock clock;
  private final SaleTerms terms;
  private final Counter staleViews;
  private final MeterRegistry meters;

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
    this.meters = meters;
    this.lastKnownStock = terms.stock();
    Gauge.builder(STOCK, this, SaleService::stockForMetrics).register(meters);
  }

  private double stockForMetrics() {
    try {
      return gate.stock();
    } catch (RuntimeException e) {
      LOG.warn("stock unavailable for the metrics: {}", e.toString());
      return Double.NaN;
    }
  }

  private void count(String outcome) {
    meters.counter(RESERVES, "outcome", outcome).increment();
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
    Optional<String> userId = signer.verify(accessToken, TokenType.ACCESS, now).map(Token::subject);
    if (userId.isEmpty()) {
      count("invalid_token");
      throw new InvalidTokenException();
    }
    IdempotencyKey key;
    try {
      key = new IdempotencyKey(idempotencyKey);
    } catch (InvalidIdempotencyKeyException e) {
      count("invalid_key");
      throw e;
    }
    if (now.isBefore(terms.startAt())) {
      count("not_started");
      throw new NotStartedException();
    }
    ReserveOutcome outcome;
    try {
      if (now.isBefore(soldOutUntil)) {
        // Only the gate's own answer arms the flag; a local sold_out must not extend it.
        Optional<ReserveOutcome> prior = gate.priorClaim(userId.get(), key.value());
        if (prior.isEmpty()) {
          count("sold_out_local");
          throw new SoldOutException();
        }
        outcome = prior.get();
      } else {
        outcome = gate.reserve(userId.get(), key.value(), UUID.randomUUID(), terms.holdTtl(), now);
      }
    } catch (SoldOutException e) {
      throw e;
    } catch (RuntimeException e) {
      count("error");
      throw e;
    }
    count(outcome(outcome));
    return switch (outcome) {
      case ReserveOutcome.Reserved(Hold hold) -> {
        events.publish(SaleEvent.of(userId.get(), hold.reservationId(), now,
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

  /** The outcome tag for what the stock gate answered. */
  static String outcome(ReserveOutcome outcome) {
    return switch (outcome) {
      case ReserveOutcome.Reserved r -> "reserved";
      case ReserveOutcome.Replayed r -> "replayed";
      case ReserveOutcome.SoldOut s -> "sold_out";
      case ReserveOutcome.AlreadyHolds h -> "already_reserved";
      case ReserveOutcome.AlreadyPaid p -> "already_reserved";
    };
  }
}
