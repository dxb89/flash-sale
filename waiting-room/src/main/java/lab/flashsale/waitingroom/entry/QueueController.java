package lab.flashsale.waitingroom.entry;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import lab.flashsale.waitingroom.service.InvalidTokenException;
import lab.flashsale.waitingroom.service.JoinResult;
import lab.flashsale.waitingroom.service.QueueService;
import lab.flashsale.waitingroom.service.QueueStatus;
import lab.flashsale.waitingroom.service.UserId;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class QueueController {

  private static final String BEARER = "Bearer ";

  private final QueueService queue;

  public QueueController(QueueService queue) {
    this.queue = queue;
  }

  /** Lab identity: the user id header. Read here only; every later call takes the user from the token. */
  @PostMapping("/queue/join")
  public JoinResult join(@RequestHeader(name = "X-User-Id", required = false) String userId) {
    return queue.join(new UserId(userId));
  }

  @GetMapping("/queue/status")
  public StatusResponse status(@RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String auth) {
    return switch (queue.status(bearer(auth))) {
      case QueueStatus.Waiting w -> new StatusResponse("waiting", w.ahead(), w.etaSeconds(), null, null);
      case QueueStatus.Admitted a -> new StatusResponse("admitted", null, null, a.accessToken(), a.expiresAt());
    };
  }

  /** For Nginx auth_request: 200 for a valid access token, else 401. */
  @GetMapping("/internal/verify")
  public ResponseEntity<Void> verify(@RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String auth) {
    queue.verifyAccess(bearer(auth));
    return ResponseEntity.ok().build();
  }

  private static String bearer(String header) {
    if (header == null || !header.startsWith(BEARER)) {
      throw new InvalidTokenException();
    }
    return header.substring(BEARER.length());
  }

  /** Waiting carries ahead and etaSeconds; admitted carries accessToken and expiresAt. */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record StatusResponse(String state, Long ahead, Long etaSeconds, String accessToken, Instant expiresAt) {}
}
