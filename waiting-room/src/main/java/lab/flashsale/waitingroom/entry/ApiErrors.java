package lab.flashsale.waitingroom.entry;

import java.util.Map;
import lab.flashsale.waitingroom.service.InvalidTokenException;
import lab.flashsale.waitingroom.service.InvalidUserIdException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** The one table from business errors to HTTP statuses. */
@RestControllerAdvice
public class ApiErrors {

  @ExceptionHandler(InvalidTokenException.class)
  @ResponseStatus(HttpStatus.UNAUTHORIZED)
  public Map<String, String> invalidToken() {
    return Map.of("error", InvalidTokenException.CODE);
  }

  @ExceptionHandler(InvalidUserIdException.class)
  @ResponseStatus(HttpStatus.BAD_REQUEST)
  public Map<String, String> invalidUserId() {
    return Map.of("error", InvalidUserIdException.CODE);
  }
}
