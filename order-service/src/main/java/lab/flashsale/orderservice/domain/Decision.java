package lab.flashsale.orderservice.domain;

import java.util.List;
import java.util.Optional;

/** What an event changes in the record; {@code stale} says why some or all of it was ignored. */
public record Decision(List<RecordChange> changes, Optional<String> stale) {

  static Decision of(RecordChange... changes) {
    return new Decision(List.of(changes), Optional.empty());
  }

  static Decision stale(String why, RecordChange... changes) {
    return new Decision(List.of(changes), Optional.of(why));
  }
}
