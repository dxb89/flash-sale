package lab.flashsale.orderservice.entry;

import java.util.Map;
import lab.flashsale.orderservice.service.HoldExpiredException;
import lab.flashsale.orderservice.service.InvalidTokenException;
import lab.flashsale.orderservice.service.InvalidWebhookException;
import lab.flashsale.orderservice.service.PaymentFailedException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** The one table from business errors to HTTP statuses (SPEC.md, Service APIs). */
@RestControllerAdvice
public class ApiErrors {

  @ExceptionHandler(InvalidTokenException.class)
  @ResponseStatus(HttpStatus.UNAUTHORIZED)
  public Map<String, String> invalidToken() {
    return Map.of("error", InvalidTokenException.CODE);
  }

  @ExceptionHandler(HoldExpiredException.class)
  @ResponseStatus(HttpStatus.GONE)
  public Map<String, String> expired() {
    return Map.of("error", HoldExpiredException.CODE);
  }

  @ExceptionHandler(PaymentFailedException.class)
  @ResponseStatus(HttpStatus.PAYMENT_REQUIRED)
  public Map<String, String> paymentFailed() {
    return Map.of("error", PaymentFailedException.CODE);
  }

  @ExceptionHandler(InvalidWebhookException.class)
  @ResponseStatus(HttpStatus.UNAUTHORIZED)
  public Map<String, String> invalidWebhook() {
    return Map.of("error", InvalidWebhookException.CODE);
  }
}
