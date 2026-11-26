package lab.flashsale.saleapi.entry;

import lab.flashsale.saleapi.service.SaleService;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.stereotype.Component;

/**
 * Runs once every bean exists and before the web server takes requests: preloads sale:stock (SET NX, so a restart is
 * safe) and warms up the Kafka producer for the sale's first burst.
 */
@Component
public class StartupTasks implements SmartInitializingSingleton {

  private final SaleService sale;

  public StartupTasks(SaleService sale) {
    this.sale = sale;
  }

  @Override
  public void afterSingletonsInstantiated() {
    sale.prepare();
  }
}
