package lab.flashsale.waitingroom.entry;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import lab.flashsale.common.token.Token;
import lab.flashsale.common.token.TokenSigner;
import lab.flashsale.common.token.TokenType;
import lab.flashsale.waitingroom.support.RedisServiceConnection;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT,
    properties = "waiting-room.secret=test-secret-0123456789abcdef-0123")
@Import(RedisServiceConnection.class)
class QueueHttpTest {

  private final HttpClient http = HttpClient.newHttpClient();

  @LocalServerPort int port;
  @Autowired TokenSigner signer;

  @Test
  void aJoinWithoutAUserIdIs400() throws Exception {
    assertThat(send("POST", "/queue/join", null, null).statusCode()).isEqualTo(400);
  }

  @Test
  void aJoinReturnsATokenAndPositionThatStatusAccepts() throws Exception {
    HttpResponse<String> join = send("POST", "/queue/join", "X-User-Id", "http-user");
    assertThat(join.statusCode()).isEqualTo(200);
    assertThat(join.body()).contains("\"token\"", "\"position\"");
    String token = join.body().replaceAll(".*\"token\":\"([^\"]+)\".*", "$1");

    HttpResponse<String> status = send("GET", "/queue/status", "Authorization", "Bearer " + token);

    assertThat(status.statusCode()).isEqualTo(200);
    assertThat(status.body()).containsAnyOf("\"state\":\"waiting\"", "\"state\":\"admitted\"")
        .doesNotContain("null");
  }

  @Test
  void statusWithoutATokenIs401() throws Exception {
    assertThat(send("GET", "/queue/status", null, null).statusCode()).isEqualTo(401);
  }

  @Test
  void verifyAcceptsOnlyAValidAccessToken() throws Exception {
    Instant later = Instant.now().plusSeconds(60);
    String access = signer.sign(new Token(TokenType.ACCESS, "http-user", later));
    String queueToken = signer.sign(new Token(TokenType.QUEUE, "http-user", later));

    assertThat(send("GET", "/internal/verify", "Authorization", "Bearer " + access).statusCode()).isEqualTo(200);
    assertThat(send("GET", "/internal/verify", "Authorization", "Bearer " + queueToken).statusCode()).isEqualTo(401);
    assertThat(send("GET", "/internal/verify", "Authorization", access).statusCode()).isEqualTo(401);
    assertThat(send("GET", "/internal/verify", null, null).statusCode()).isEqualTo(401);
  }

  private HttpResponse<String> send(String method, String path, String header, String value) throws Exception {
    HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
        .method(method, HttpRequest.BodyPublishers.noBody());
    if (header != null) {
      request.header(header, value);
    }
    return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
  }
}
