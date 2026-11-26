package lab.flashsale.orderservice.config;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import lab.flashsale.common.token.TokenSigner;
import lab.flashsale.orderservice.domain.WebhookSignature;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Order service settings, bound from the environment through application.yml. */
@ConfigurationProperties("order")
public record OrderProperties(String secret, BigDecimal price, long saleStock, Duration holdTtl,
    Payment payment) {

  /** The mock payment provider: how long a charge takes, how often it fails or goes pending, when webhooks come. */
  public record Payment(Duration delay, double failureRate, double pendingRate, Duration webhookDelay,
      String webhookSecret) {

    public Payment {
      if (delay == null || delay.isNegative()) {
        throw new IllegalArgumentException("PAYMENT_DELAY_MS must be zero or more");
      }
      if (failureRate < 0 || failureRate > 1) {
        throw new IllegalArgumentException("PAYMENT_FAILURE_RATE must be between 0 and 1");
      }
      if (pendingRate < 0 || pendingRate > 1 || failureRate + pendingRate > 1) {
        throw new IllegalArgumentException("PAYMENT_PENDING_RATE must be between 0 and 1 - PAYMENT_FAILURE_RATE");
      }
      if (webhookDelay == null || !webhookDelay.isPositive()) {
        throw new IllegalArgumentException("PAYMENT_WEBHOOK_DELAY_MS must be positive");
      }
      if (webhookSecret == null
          || webhookSecret.getBytes(StandardCharsets.UTF_8).length < WebhookSignature.MIN_SECRET_BYTES) {
        throw new IllegalArgumentException(
            "PAYMENT_WEBHOOK_SECRET must be set, at least " + WebhookSignature.MIN_SECRET_BYTES + " bytes");
      }
    }

    @Override
    public String toString() {
      return "Payment[delay=" + delay + ", failureRate=" + failureRate + ", pendingRate=" + pendingRate
          + ", webhookDelay=" + webhookDelay + ", webhookSecret=***]";
    }
  }

  public OrderProperties {
    if (secret == null || secret.getBytes(StandardCharsets.UTF_8).length < TokenSigner.MIN_SECRET_BYTES) {
      throw new IllegalArgumentException(
          "WR_SECRET must be set, at least " + TokenSigner.MIN_SECRET_BYTES + " bytes");
    }
    if (price == null || price.signum() < 0) {
      throw new IllegalArgumentException("SALE_PRICE must be zero or more");
    }
    if (saleStock <= 0) {
      throw new IllegalArgumentException("SALE_STOCK must be positive");
    }
    if (holdTtl == null || !holdTtl.isPositive()) {
      throw new IllegalArgumentException("HOLD_TTL_S must be positive");
    }
    if (payment == null) {
      throw new IllegalArgumentException("order.payment settings are missing");
    }
  }

  @Override
  public String toString() {
    return "OrderProperties[secret=***, price=" + price + ", saleStock=" + saleStock + ", holdTtl=" + holdTtl
        + ", payment=" + payment + "]";
  }
}
