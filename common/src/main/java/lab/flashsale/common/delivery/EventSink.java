package lab.flashsale.common.delivery;

import java.util.concurrent.CompletableFuture;
import lab.flashsale.common.event.SaleEvent;

/** Where events go: the orders topic. */
public interface EventSink {

  /** Completes when the broker has the event; fails if it could not be delivered. Never throws. */
  CompletableFuture<Void> send(SaleEvent event);

  /** Connects and loads what the first send needs, so the first burst of a sale doesn't pay for it. */
  void warmUp();
}
