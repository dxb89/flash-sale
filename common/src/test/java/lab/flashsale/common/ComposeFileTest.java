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
 * Docker Compose spec), on 127.0.0.1 unless GATEWAY_BIND says otherwise, and Grafana on 127.0.0.1 only (M8); every
 * service has a memory limit, and every long-running one a healthcheck, unless its image has nothing to run one with.
 */
class ComposeFileTest {

  /**
   * Each service that publishes a port, and the one entry it may have: the gateway on this machine only unless
   * GATEWAY_BIND opens it (F5 of the end-of-M6 audit), Grafana on this machine only (M8).
   */
  private static final Map<String, String> PUBLISHED = Map.of(
      "gateway", "${GATEWAY_BIND:-127.0.0.1}:${GATEWAY_PORT:-8080}:8080",
      "grafana", "127.0.0.1:${GRAFANA_PORT:-3000}:3000");
  /**
   * Services without a healthcheck: the one-shot jobs exit, so there is nothing to watch; gateway-metrics's image holds
   * only its binary, no shell or client to probe with, and Prometheus's up metric watches it instead.
   */
  private static final List<String> NO_HEALTHCHECK = List.of("kafka-init", "k6", "gateway-metrics");

  @Test
  void onlyTheGatewayAndGrafanaPublishAPortAndEveryServiceHasAMemoryLimitAndAHealthcheck() throws Exception {
    Map<String, Map<?, ?>> services = services();

    assertThat(services).containsKeys("gateway", "waiting-room", "sale-api", "order-service", "redis", "postgres",
        "kafka");
    services.forEach((name, service) -> {
      assertThat(service.containsKey("ports")).as("%s publishes a host port", name)
          .isEqualTo(PUBLISHED.containsKey(name));
      if (PUBLISHED.containsKey(name)) {
        assertThat(at(service, "ports")).get().asInstanceOf(LIST).as("%s's port", name)
            .containsExactly(PUBLISHED.get(name));
      }
      assertThat(at(service, "deploy", "resources", "limits", "memory")).as("%s has a memory limit", name)
          .isPresent();
      if (!NO_HEALTHCHECK.contains(name)) {
        assertThat(service.containsKey("healthcheck")).as("%s has a healthcheck", name).isTrue();
      }
    });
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
