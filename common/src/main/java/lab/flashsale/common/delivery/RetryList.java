package lab.flashsale.common.delivery;

import java.util.Optional;
import lab.flashsale.common.event.SaleEvent;

/** The retry list (sale:retry): events whose publish failed, kept until they are sent. Shared by every instance. */
public interface RetryList {

  void push(SaleEvent event);

  /** The oldest waiting event, removed from the list; empty when none waits. */
  Optional<SaleEvent> pop();
}
