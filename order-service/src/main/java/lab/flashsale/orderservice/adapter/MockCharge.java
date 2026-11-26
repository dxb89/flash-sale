package lab.flashsale.orderservice.adapter;

import java.util.Optional;

/**
 * The mock provider's stored charge: {@code status|paymentRef|eventual|userId}. A pending charge carries the result it
 * will settle to; the user names whose charge it is, as a real provider's metadata does.
 * shortcut: values written before M5 have no user ({@code status|ref|eventual}); they still parse, and a listing
 * skips them. Lab volumes start empty; a real provider owns its own format.
 */
record MockCharge(String status, String paymentRef, String eventual, Optional<String> userId) {

  String encode() {
    return status + "|" + paymentRef + "|" + eventual + "|" + userId.orElse("");
  }

  MockCharge settled() {
    return new MockCharge(eventual, paymentRef, "", userId);
  }

  static MockCharge parse(String stored) {
    String[] parts = stored.split("\\|", -1);
    if (parts.length < 3) {
      throw new IllegalStateException("unknown mock charge state " + stored);
    }
    Optional<String> userId = parts.length > 3 && !parts[3].isEmpty() ? Optional.of(parts[3]) : Optional.empty();
    return new MockCharge(parts[0], parts[1], parts[2], userId);
  }
}
