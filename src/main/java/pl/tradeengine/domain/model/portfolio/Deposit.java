package pl.tradeengine.domain.model.portfolio;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Net capital paid into the portfolio in one currency — a running total a human maintains, not a
 * ledger. Deposits are made in both PLN and USD, so there is one total per currency, and the one
 * in the other currency is converted only when the summary is built.
 *
 * @param updatedAt when the total was last set; {@code null} when it never was (amount zero)
 */
public record Deposit(FiatCurrency currency, BigDecimal amount, Instant updatedAt) {

    public static Deposit none(FiatCurrency currency) {
        return new Deposit(currency, BigDecimal.ZERO, null);
    }
}
