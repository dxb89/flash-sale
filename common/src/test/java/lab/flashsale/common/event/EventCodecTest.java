package lab.flashsale.common.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class EventCodecTest {

  private static final SaleEvent CREATED = new SaleEvent(
      UUID.fromString("00000000-0000-0000-0000-000000000001"), "user-1",
      UUID.fromString("00000000-0000-0000-0000-000000000002"), Instant.parse("2026-11-26T10:00:00Z"),
      new EventPayload.ReservationCreated(Instant.parse("2026-11-26T10:10:00Z")));

  @Test
  void anEncodedEventDecodesToTheSameEvent() {
    assertThat(EventCodec.decode(EventCodec.encode(CREATED))).isEqualTo(CREATED);
  }

  @Test
  void everyEventTypeRoundTrips() {
    var paid = new SaleEvent(CREATED.eventId(), "user-1", CREATED.reservationId(), CREATED.occurredAt(),
        new EventPayload.OrderPaid(UUID.fromString("00000000-0000-0000-0000-000000000003"), "mock-42",
            Instant.parse("2026-11-26T10:05:00Z")));
    var released = new SaleEvent(CREATED.eventId(), "user-1", CREATED.reservationId(), CREATED.occurredAt(),
        new EventPayload.ReservationReleased(ReleaseReason.PAYMENT_FAILED));

    assertThat(EventCodec.decode(EventCodec.encode(paid))).isEqualTo(paid);
    assertThat(EventCodec.decode(EventCodec.encode(released))).isEqualTo(released);
    assertThat(EventCodec.encode(paid)).contains("\"type\":\"order.paid\"",
        "\"payload\":{\"orderId\":\"00000000-0000-0000-0000-000000000003\",\"paymentRef\":\"mock-42\","
            + "\"paidAt\":\"2026-11-26T10:05:00Z\"}");
    assertThat(EventCodec.encode(released)).contains("\"type\":\"reservation.released\"",
        "\"payload\":{\"reason\":\"payment_failed\"}");
  }

  @Test
  void theWireFormatNamesTheTypeAndCarriesThePayload() {
    assertThat(EventCodec.encode(CREATED)).isEqualTo("{\"eventId\":\"00000000-0000-0000-0000-000000000001\","
        + "\"type\":\"reservation.created\",\"userId\":\"user-1\","
        + "\"reservationId\":\"00000000-0000-0000-0000-000000000002\",\"occurredAt\":\"2026-11-26T10:00:00Z\","
        + "\"payload\":{\"expiresAt\":\"2026-11-26T10:10:00Z\"}}");
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "not json",
      "[]",
      "{\"type\":\"order.shipped\",\"payload\":{}}",
      "{\"type\":\"reservation.created\"}",
      "{\"eventId\":\"x\",\"type\":\"reservation.created\",\"userId\":\"u\","
          + "\"reservationId\":\"00000000-0000-0000-0000-000000000002\",\"occurredAt\":\"2026-11-26T10:00:00Z\","
          + "\"payload\":{\"expiresAt\":\"2026-11-26T10:10:00Z\"}}",
      "{\"eventId\":\"00000000-0000-0000-0000-000000000001\",\"type\":\"reservation.created\",\"userId\":\"\","
          + "\"reservationId\":\"00000000-0000-0000-0000-000000000002\",\"occurredAt\":\"2026-11-26T10:00:00Z\","
          + "\"payload\":{\"expiresAt\":\"2026-11-26T10:10:00Z\"}}",
      "{\"eventId\":\"00000000-0000-0000-0000-000000000001\",\"type\":\"reservation.created\",\"userId\":\"u\","
          + "\"reservationId\":\"00000000-0000-0000-0000-000000000002\",\"occurredAt\":\"2026-11-26T10:00:00Z\","
          + "\"payload\":{\"expiresAt\":12}}",
      "{\"eventId\":\"00000000-0000-0000-0000-000000000001\",\"type\":\"reservation.released\",\"userId\":\"u\","
          + "\"reservationId\":\"00000000-0000-0000-0000-000000000002\",\"occurredAt\":\"2026-11-26T10:00:00Z\","
          + "\"payload\":{\"reason\":\"lost\"}}"})
  void aMalformedMessageIsRejectedAsInvalid(String json) {
    assertThatThrownBy(() -> EventCodec.decode(json)).isInstanceOf(InvalidEventException.class);
  }
}
