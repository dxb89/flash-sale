package lab.flashsale.orderservice.domain;

import java.util.Optional;
import java.util.UUID;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The provider's final result for a charge it first answered as pending: {@code idempotencyKey, userId,
 * reservationId, status (succeeded|failed), paymentRef}. Parsed from the webhook body into this record, never cast.
 */
public record PaymentWebhook(String userId, UUID reservationId, boolean succeeded, String paymentRef) {

  /** The route the provider posts to; the mock builds its webhook URL from it. */
  public static final String PATH = "/webhooks/payment";

  private static final JsonMapper JSON = JsonMapper.builder().build();

  public String idempotencyKey() {
    return Charge.keyFor(reservationId);
  }

  public String toJson() {
    ObjectNode root = JSON.createObjectNode();
    root.put("idempotencyKey", idempotencyKey());
    root.put("userId", userId);
    root.put("reservationId", reservationId.toString());
    root.put("status", succeeded ? "succeeded" : "failed");
    root.put("paymentRef", paymentRef);
    return JSON.writeValueAsString(root);
  }

  /** The webhook, or empty when the body is not a well-formed one. */
  public static Optional<PaymentWebhook> parse(String body) {
    try {
      JsonNode root = JSON.readTree(body);
      if (root == null || !root.isObject()) {
        return Optional.empty();
      }
      UUID reservationId = UUID.fromString(text(root, "reservationId"));
      if (!text(root, "idempotencyKey").equals(Charge.keyFor(reservationId))) {
        return Optional.empty();
      }
      String status = text(root, "status");
      if (!status.equals("succeeded") && !status.equals("failed")) {
        return Optional.empty();
      }
      return Optional.of(new PaymentWebhook(text(root, "userId"), reservationId, status.equals("succeeded"),
          text(root, "paymentRef")));
    } catch (JacksonException | IllegalArgumentException e) {
      return Optional.empty();
    }
  }

  private static String text(JsonNode node, String field) {
    JsonNode value = node.get(field);
    if (value == null || !value.isString() || value.stringValue().isEmpty()) {
      throw new IllegalArgumentException("missing " + field);
    }
    return value.stringValue();
  }
}
