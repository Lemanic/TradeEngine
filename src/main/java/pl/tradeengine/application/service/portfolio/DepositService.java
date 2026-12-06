package pl.tradeengine.application.service.portfolio;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pl.tradeengine.domain.model.portfolio.Deposit;
import pl.tradeengine.domain.model.portfolio.FiatCurrency;
import pl.tradeengine.domain.port.portfolio.DepositRepository;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Net deposits, one running total per currency. Written by hand through the API, the same way as
 * the manual holdings: the owner adds a deposit to the total, or subtracts a withdrawal.
 */
public class DepositService {

    private static final Logger log = LoggerFactory.getLogger(DepositService.class);

    private final DepositRepository repository;
    private final Clock clock;

    public DepositService(DepositRepository repository, Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    /** Every currency, in enum order — one never set comes back as zero with no {@code updatedAt}. */
    public List<Deposit> list() {
        Map<FiatCurrency, Deposit> stored = repository.findAll();
        return Arrays.stream(FiatCurrency.values())
                .map(currency -> stored.getOrDefault(currency, Deposit.none(currency)))
                .toList();
    }

    public Deposit update(FiatCurrency currency, BigDecimal amount) {
        Deposit saved = repository.save(currency, amount,
                clock.instant().truncatedTo(ChronoUnit.SECONDS));
        log.info("Deposits in {} set to {}", currency, amount.toPlainString());
        return saved;
    }
}
