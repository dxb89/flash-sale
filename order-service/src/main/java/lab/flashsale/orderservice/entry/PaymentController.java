package lab.flashsale.orderservice.entry;

import java.util.Map;
import java.util.UUID;
import lab.flashsale.common.PayApi;
import lab.flashsale.orderservice.domain.PayOutcome;
import lab.flashsale.orderservice.domain.PaymentWebhook;
import lab.flashsale.orderservice.domain.WebhookSignature;
import lab.flashsale.orderservice.service.InvalidTokenException;
import lab.flashsale.orderservice.service.PaymentService;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class PaymentController {

  private static final String BEARER = "Bearer ";

  private final PaymentService payments;

  public PaymentController(PaymentService payments) {
    this.payments = payments;
  }

  /** Called by sale-api with the user's access token: the user comes from its sub. */
  @PostMapping(PayApi.PATH)
  public ResponseEntity<Map<String, Object>> pay(
      @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String auth) {
    return switch (payments.pay(bearer(auth))) {
      case PayOutcome.Paid(UUID orderId) -> ResponseEntity.ok(Map.of(PayApi.ORDER_ID, orderId));
      case PayOutcome.Pending() -> ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of(PayApi.STATUS, PayApi.PENDING));
    };
  }

  /** The provider's result for a pending charge, signed over the raw body. */
  @PostMapping(PaymentWebhook.PATH)
  public ResponseEntity<Void> webhook(@RequestBody(required = false) String body,
      @RequestHeader(name = WebhookSignature.HEADER, required = false) String signature) {
    payments.applyWebhook(body == null ? "" : body, signature);
    return ResponseEntity.noContent().build();
  }

  private static String bearer(String header) {
    if (header == null || !header.startsWith(BEARER)) {
      throw new InvalidTokenException();
    }
    return header.substring(BEARER.length());
  }
}
