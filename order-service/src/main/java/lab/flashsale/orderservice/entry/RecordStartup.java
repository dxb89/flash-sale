package lab.flashsale.orderservice.entry;

import lab.flashsale.orderservice.service.EventRecorder;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Before the web server and the consumer start: gives the paid-orders backstop its limit (SALE_STOCK). */
@Component
public class RecordStartup implements SmartInitializingSingleton {

  private final EventRecorder recorder;
  private final long saleStock;

  public RecordStartup(EventRecorder recorder, @Value("${order.sale-stock}") long saleStock) {
    this.recorder = recorder;
    this.saleStock = saleStock;
  }

  @Override
  public void afterSingletonsInstantiated() {
    recorder.prepare(saleStock);
  }
}
