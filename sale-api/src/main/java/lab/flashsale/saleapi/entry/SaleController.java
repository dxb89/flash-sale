package lab.flashsale.saleapi.entry;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import lab.flashsale.common.PayApi;
import lab.flashsale.saleapi.domain.Hold;
import lab.flashsale.saleapi.service.CheckoutService;
import lab.flashsale.saleapi.service.InvalidTokenException;
import lab.flashsale.saleapi.service.PayResult;
import lab.flashsale.saleapi.service.SaleService;
import lab.flashsale.saleapi.service.SaleView;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class SaleController {

  private static final String BEARER = "Bearer ";
  /** SPEC.md: GET /sale is cacheable for 1 s (the gateway caches it from M6). */
  private static final CacheControl SALE_CACHE = CacheControl.maxAge(Duration.ofSeconds(1)).cachePublic();

  private final SaleService sale;
  private final CheckoutService checkout;

  public SaleController(SaleService sale, CheckoutService checkout) {
    this.sale = sale;
    this.checkout = checkout;
  }

  @GetMapping("/sale")
  public ResponseEntity<SaleResponse> view() {
    SaleView view = sale.view();
    return ResponseEntity.ok().cacheControl(SALE_CACHE).body(new SaleResponse(view.item(),
        view.price().toPlainString(), view.currency(), view.status().wireName(), view.stock()));
  }

  /** The user comes from the access token's sub; any X-User-Id header is ignored. */
  @PostMapping("/sale/reserve")
  public ResponseEntity<HoldResponse> reserve(
      @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String auth,
      @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey) {
    Hold hold = sale.reserve(bearer(auth), idempotencyKey);
    return ResponseEntity.status(HttpStatus.CREATED).body(HoldResponse.of(hold));
  }

  /** Pays the user's hold; repeat it while it answers 202 pending. */
  @PostMapping("/sale/pay")
  public ResponseEntity<Map<String, Object>> pay(
      @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String auth) {
    return switch (checkout.pay(bearer(auth))) {
      case PayResult.Paid(UUID orderId) -> ResponseEntity.ok(Map.of(PayApi.ORDER_ID, orderId));
      case PayResult.Pending() -> ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of(PayApi.STATUS, PayApi.PENDING));
    };
  }

  private static String bearer(String header) {
    if (header == null || !header.startsWith(BEARER)) {
      throw new InvalidTokenException();
    }
    return header.substring(BEARER.length());
  }

  public record SaleResponse(String item, String price, String currency, String status, long stock) {}

  public record HoldResponse(UUID reservationId, Instant expiresAt) {
    static HoldResponse of(Hold hold) {
      return new HoldResponse(hold.reservationId(), hold.expiresAt());
    }
  }

  /** An error; already_reserved carries the existing hold when it is known. */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record ErrorResponse(String error, UUID reservationId, Instant expiresAt) {
    static ErrorResponse of(String error) {
      return new ErrorResponse(error, null, null);
    }
  }
}
