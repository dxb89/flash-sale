package lab.flashsale.common.event;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.UUID;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The wire format of {@link SaleEvent}: JSON with {@code eventId, type, userId, reservationId, occurredAt, payload}.
 * Producers encode with it, consumers decode with it, so both sides agree by construction.
 */
public final class EventCodec {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private EventCodec() {}

  public static String encode(SaleEvent event) {
    ObjectNode root = JSON.createObjectNode();
    root.put("eventId", event.eventId().toString());
    root.put("type", event.type().wireName());
    root.put("userId", event.userId());
    root.put("reservationId", event.reservationId().toString());
    root.put("occurredAt", event.occurredAt().toString());
    ObjectNode payload = root.putObject("payload");
    switch (event.payload()) {
      case EventPayload.ReservationCreated created -> payload.put("expiresAt", created.expiresAt().toString());
      case EventPayload.OrderPaid paid -> {
        payload.put("orderId", paid.orderId().toString());
        payload.put("paymentRef", paid.paymentRef());
        payload.put("paidAt", paid.paidAt().toString());
      }
      case EventPayload.ReservationReleased released -> payload.put("reason", released.reason().wireName());
    }
    return JSON.writeValueAsString(root);
  }

  /** The event, or {@link InvalidEventException} naming the first thing wrong with it. */
  public static SaleEvent decode(String json) {
    JsonNode root;
    try {
      root = JSON.readTree(json);
    } catch (JacksonException e) {
      throw new InvalidEventException("not JSON");
    }
    if (root == null || !root.isObject()) {
      throw new InvalidEventException("not a JSON object");
    }
    String typeName = text(root, "type");
    EventType type = EventType.fromWireName(typeName)
        .orElseThrow(() -> new InvalidEventException("unknown type: " + typeName));
    JsonNode payload = root.get("payload");
    if (payload == null || !payload.isObject()) {
      throw new InvalidEventException("missing payload");
    }
    EventPayload decoded = switch (type) {
      case RESERVATION_CREATED -> new EventPayload.ReservationCreated(instant(payload, "expiresAt"));
      case ORDER_PAID -> new EventPayload.OrderPaid(uuid(payload, "orderId"), text(payload, "paymentRef"),
          instant(payload, "paidAt"));
      case RESERVATION_RELEASED -> {
        String reason = text(payload, "reason");
        yield new EventPayload.ReservationReleased(ReleaseReason.fromWireName(reason)
            .orElseThrow(() -> new InvalidEventException("unknown release reason: " + reason)));
      }
    };
    return new SaleEvent(uuid(root, "eventId"), text(root, "userId"), uuid(root, "reservationId"),
        instant(root, "occurredAt"), decoded);
  }

  private static String text(JsonNode node, String field) {
    JsonNode value = node.get(field);
    if (value == null || !value.isString() || value.stringValue().isEmpty()) {
      throw new InvalidEventException("missing " + field);
    }
    return value.stringValue();
  }

  private static UUID uuid(JsonNode node, String field) {
    try {
      return UUID.fromString(text(node, field));
    } catch (IllegalArgumentException e) {
      throw new InvalidEventException("bad " + field);
    }
  }

  private static Instant instant(JsonNode node, String field) {
    try {
      return Instant.parse(text(node, field));
    } catch (DateTimeParseException e) {
      throw new InvalidEventException("bad " + field);
    }
  }
}
