package lab.flashsale.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.InstanceOfAssertFactories.LIST;

import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;

/**
 * CLAUDE.md, Tests: the Compose file is checked statically. Only the gateway publishes a host port (SPEC.md,
 * Docker Compose spec), on 127.0.0.1 unless GATEWAY_BIND says otherwise; every service has a memory limit, and every
 * long-running one a healthcheck.
 */
class ComposeFileTest {

  /** One-shot jobs: they exit, so a healthcheck has nothing to watch. */
  private static final List<String> ONE_SHOT = List.of("kafka-init", "k6");

  @Test
  void onlyTheGatewayPublishesAPortAndEveryServiceHasAMemoryLimitAndAHealthcheck() throws Exception {
    Map<String, Map<?, ?>> services = services();

    assertThat(services).containsKeys("gateway", "waiting-room", "sale-api", "order-service", "redis", "postgres",
        "kafka");
    services.forEach((name, service) -> {
      assertThat(service.containsKey("ports")).as("%s publishes a host port", name).isEqualTo(name.equals("gateway"));
      assertThat(at(service, "deploy", "resources", "limits", "memory")).as("%s has a memory limit", name)
          .isPresent();
      if (!ONE_SHOT.contains(name)) {
        assertThat(service.containsKey("healthcheck")).as("%s has a healthcheck", name).isTrue();
      }
    });
  }

  /** F5 (end-of-M6 audit): the gateway listens on this machine only unless GATEWAY_BIND opens it. */
  @Test
  void theGatewayPublishesOnLocalhostByDefault() throws Exception {
    assertThat(at(services().get("gateway"), "ports")).get().asInstanceOf(LIST)
        .containsExactly("${GATEWAY_BIND:-127.0.0.1}:${GATEWAY_PORT:-8080}:8080");
  }

  private static Map<String, Map<?, ?>> services() throws Exception {
    try (Reader reader = Files.newBufferedReader(Path.of("../docker-compose.yml"))) {
      Object compose = new Yaml(new LoaderOptions()).load(reader);
      Map<String, Map<?, ?>> services = new HashMap<>();
      if (compose instanceof Map<?, ?> root && root.get("services") instanceof Map<?, ?> all) {
        all.forEach((name, service) -> {
          if (service instanceof Map<?, ?> map) {
            services.put(String.valueOf(name), map);
          }
        });
      }
      return services;
    }
  }

  /** The value at a path of nested maps, if every step is there. */
  private static Optional<Object> at(Map<?, ?> map, String... path) {
    Object current = map;
    for (String key : path) {
      if (!(current instanceof Map<?, ?> step)) {
        return Optional.empty();
      }
      current = step.get(key);
    }
    return Optional.ofNullable(current);
  }
}
