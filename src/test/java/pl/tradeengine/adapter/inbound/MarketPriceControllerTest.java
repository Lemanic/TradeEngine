package pl.tradeengine.adapter.inbound;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import pl.tradeengine.application.service.candle.InMemoryCandleRepository;
import pl.tradeengine.application.service.candle.LiveCandles;
import pl.tradeengine.application.service.portfolio.MarketPriceService;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.model.candle.Candle;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(MarketPriceController.class)
@ActiveProfiles("test")
class MarketPriceControllerTest {

    private static final Symbol TAO = new Symbol("TAOBUSD");
    private static final Instant NOW = Instant.parse("2026-12-30T11:20:03Z");

    @TestConfiguration
    static class Beans {

        @Bean
        MarketPriceService marketPriceService() {
            InMemoryCandleRepository candles = new InMemoryCandleRepository();
            candles.saveAll(List.of(
                    daily("2024-05-01", "600", "400", "450"),
                    daily("2026-12-04", "150", "132", "140"),
                    daily("2026-12-29", "165", "155", "160")));
            Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
            MarketPriceService.Definition tao = new MarketPriceService.Definition("TAO", "Bittensor", TAO,
                    Optional.of(new MarketPriceService.Extreme(new BigDecimal("780"),
                            Instant.parse("2024-04-11T00:00:00Z"))));
            return new MarketPriceService(List.of(tao), candles, new LiveCandles(clock), clock);
        }

        private static Candle daily(String date, String high, String low, String close) {
            return new Candle(TAO, Timeframe.D1, Instant.parse(date + "T00:00:00Z"), new BigDecimal(close),
                    new BigDecimal(high), new BigDecimal(low), new BigDecimal(close), BigDecimal.ONE);
        }
    }

    @Autowired
    MockMvc mockMvc;

    @Test
    void returnsTheContractShape() throws Exception {
        mockMvc.perform(get("/api/portfolio/market").param("range", "ALL"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.range").value("ALL"))
                .andExpect(jsonPath("$.interval").value("1w"))
                .andExpect(jsonPath("$.currency").value("USD"))
                .andExpect(jsonPath("$.assets", hasSize(1)))
                .andExpect(jsonPath("$.assets[0].asset").value("TAO"))
                .andExpect(jsonPath("$.assets[0].name").value("Bittensor"))
                .andExpect(jsonPath("$.assets[0].price").value(160.0))
                .andExpect(jsonPath("$.assets[0].priceAt").value("2026-12-30T00:00:00Z"))
                .andExpect(jsonPath("$.assets[0].live").value(false))
                .andExpect(jsonPath("$.assets[0].ath.value").value(780.0))
                .andExpect(jsonPath("$.assets[0].ath.at").value("2024-04-11T00:00:00Z"))
                .andExpect(jsonPath("$.assets[0].low.value").value(132.0))
                .andExpect(jsonPath("$.assets[0].low.at").value("2026-12-04T00:00:00Z"))
                .andExpect(jsonPath("$.assets[0].fromAth").value(-79.4872))
                .andExpect(jsonPath("$.assets[0].fromLow").value(21.2121))
                .andExpect(jsonPath("$.assets[0].lowToAth").value(4.321))
                .andExpect(jsonPath("$.assets[0].change.abs").value(-290.0))
                .andExpect(jsonPath("$.assets[0].points[0].t").value("2024-05-02T00:00:00Z"))
                .andExpect(jsonPath("$.assets[0].points[0].value").value(450.0))
                .andExpect(jsonPath("$.assets[0].points[2].value").value(160.0));
    }

    @Test
    void rangeIsRequired() throws Exception {
        mockMvc.perform(get("/api/portfolio/market"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("missing_range"));
    }

    @Test
    void anUnknownRangeIsABadRequest() throws Exception {
        mockMvc.perform(get("/api/portfolio/market").param("range", "30d"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_range"))
                .andExpect(jsonPath("$.message", containsString("30D")));
    }
}
