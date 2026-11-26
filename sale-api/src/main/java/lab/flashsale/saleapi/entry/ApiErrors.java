package lab.flashsale.saleapi.entry;

import lab.flashsale.saleapi.entry.SaleController.ErrorResponse;
import lab.flashsale.saleapi.service.AlreadyReservedException;
import lab.flashsale.saleapi.service.HoldExpiredException;
import lab.flashsale.saleapi.service.InvalidIdempotencyKeyException;
import lab.flashsale.saleapi.service.InvalidTokenException;
import lab.flashsale.saleapi.service.NotStartedException;
import lab.flashsale.saleapi.service.PaymentFailedException;
import lab.flashsale.saleapi.service.PaymentUnavailableException;
import lab.flashsale.saleapi.service.SoldOutException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** The one table from business errors to HTTP statuses (SPEC.md, Service APIs). */
@RestControllerAdvice
public class ApiErrors {

  @ExceptionHandler(InvalidTokenException.class)
  @ResponseStatus(HttpStatus.UNAUTHORIZED)
  public ErrorResponse invalidToken() {
    return ErrorResponse.of(InvalidTokenException.CODE);
  }

  @ExceptionHandler(InvalidIdempotencyKeyException.class)
  @ResponseStatus(HttpStatus.BAD_REQUEST)
  public ErrorResponse invalidIdempotencyKey() {
    return ErrorResponse.of(InvalidIdempotencyKeyException.CODE);
  }

  @ExceptionHandler(NotStartedException.class)
  @ResponseStatus(HttpStatus.CONFLICT)
  public ErrorResponse notStarted() {
    return ErrorResponse.of(NotStartedException.CODE);
  }

  @ExceptionHandler(SoldOutException.class)
  @ResponseStatus(HttpStatus.CONFLICT)
  public ErrorResponse soldOut() {
    return ErrorResponse.of(SoldOutException.CODE);
  }

  @ExceptionHandler(HoldExpiredException.class)
  @ResponseStatus(HttpStatus.GONE)
  public ErrorResponse expired() {
    return ErrorResponse.of(HoldExpiredException.CODE);
  }

  @ExceptionHandler(PaymentFailedException.class)
  @ResponseStatus(HttpStatus.PAYMENT_REQUIRED)
  public ErrorResponse paymentFailed() {
    return ErrorResponse.of(PaymentFailedException.CODE);
  }

  @ExceptionHandler(PaymentUnavailableException.class)
  @ResponseStatus(HttpStatus.SERVICE_UNAVAILABLE)
  public ErrorResponse paymentUnavailable() {
    return ErrorResponse.of(PaymentUnavailableException.CODE);
  }

  @ExceptionHandler(AlreadyReservedException.class)
  @ResponseStatus(HttpStatus.CONFLICT)
  public ErrorResponse alreadyReserved(AlreadyReservedException e) {
    return e.hold()
        .map(hold -> new ErrorResponse(AlreadyReservedException.CODE, hold.reservationId(), hold.expiresAt()))
        .orElse(ErrorResponse.of(AlreadyReservedException.CODE));
  }
}
