package lab.flashsale.orderservice.entry;

import lab.flashsale.orderservice.service.PaymentService;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.stereotype.Component;

/** Runs before the web server takes requests: warms up the Kafka producer for the sale's first payments. */
@Component
public class StartupTasks implements SmartInitializingSingleton {

  private final PaymentService payments;

  public StartupTasks(PaymentService payments) {
    this.payments = payments;
  }

  @Override
  public void afterSingletonsInstantiated() {
    payments.prepare();
  }
}
