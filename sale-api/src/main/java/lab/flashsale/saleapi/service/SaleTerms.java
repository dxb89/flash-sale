package lab.flashsale.saleapi.service;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;

/** What is on sale and on which terms: the sale stock, how long a hold lasts, when the sale starts. */
public record SaleTerms(String item, BigDecimal price, int stock, Duration holdTtl, Instant startAt) {}
