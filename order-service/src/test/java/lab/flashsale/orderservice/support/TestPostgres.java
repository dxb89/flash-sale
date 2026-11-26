package lab.flashsale.orderservice.support;

import java.time.Clock;
import javax.sql.DataSource;
import lab.flashsale.orderservice.adapter.JdbcRecordStore;
import org.flywaydb.core.Flyway;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** One real Postgres for the whole test run (the image the stack runs), migrated by the service's Flyway scripts. */
public final class TestPostgres {

  public static final PostgreSQLContainer CONTAINER = new PostgreSQLContainer("postgres:16.16").withStartupAttempts(3);
  public static final DataSource DATA_SOURCE;

  static {
    CONTAINER.start();
    var source = new PGSimpleDataSource();
    source.setUrl(CONTAINER.getJdbcUrl());
    source.setUser(CONTAINER.getUsername());
    source.setPassword(CONTAINER.getPassword());
    DATA_SOURCE = source;
    Flyway.configure().dataSource(DATA_SOURCE).load().migrate();
  }

  private TestPostgres() {}

  public static JdbcClient jdbc() {
    return JdbcClient.create(DATA_SOURCE);
  }

  public static JdbcRecordStore recordStore(Clock clock) {
    return new JdbcRecordStore(jdbc(), new TransactionTemplate(new DataSourceTransactionManager(DATA_SOURCE)), clock);
  }

  /** Empties every table the service writes and sets the sale stock. */
  public static void reset(long saleStock) {
    jdbc().sql("TRUNCATE orders, reservation, processed_events, sale_settings").update();
    recordStore(Clock.systemUTC()).setSaleStock(saleStock);
  }
}
