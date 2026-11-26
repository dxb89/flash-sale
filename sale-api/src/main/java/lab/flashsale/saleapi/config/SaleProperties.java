package lab.flashsale.saleapi.config;

import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import lab.flashsale.common.token.TokenSigner;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Sale API settings, bound from the environment through application.yml. */
@ConfigurationProperties("sale")
public record SaleProperties(String secret, int stock, Duration holdTtl, Instant startAt, String item,
    BigDecimal price, URI orderServiceUrl) {

  public SaleProperties {
    if (secret == null || secret.getBytes(StandardCharsets.UTF_8).length < TokenSigner.MIN_SECRET_BYTES) {
      throw new IllegalArgumentException(
          "WR_SECRET must be set, at least " + TokenSigner.MIN_SECRET_BYTES + " bytes");
    }
    if (stock <= 0) {
      throw new IllegalArgumentException("SALE_STOCK must be positive");
    }
    if (holdTtl == null || !holdTtl.isPositive()) {
      throw new IllegalArgumentException("HOLD_TTL_S must be positive");
    }
    if (startAt == null) {
      throw new IllegalArgumentException("SALE_START_AT must be an ISO-8601 instant");
    }
    if (item == null || item.isBlank()) {
      throw new IllegalArgumentException("SALE_ITEM must be set");
    }
    if (price == null || price.signum() < 0) {
      throw new IllegalArgumentException("SALE_PRICE must be zero or more");
    }
    if (orderServiceUrl == null || orderServiceUrl.getHost() == null) {
      throw new IllegalArgumentException("ORDER_SERVICE_URL must be an absolute URL");
    }
  }

  @Override
  public String toString() {
    return "SaleProperties[secret=***, stock=" + stock + ", holdTtl=" + holdTtl + ", startAt=" + startAt + ", item="
        + item + ", price=" + price + ", orderServiceUrl=" + orderServiceUrl + "]";
  }
}
