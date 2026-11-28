package pl.tradeengine.application.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import pl.tradeengine.application.dto.DivergenceAlertDto;
import pl.tradeengine.application.dto.FvgAlertDto;
import pl.tradeengine.application.dto.MomentumAlertDto;
import pl.tradeengine.application.dto.PriceUpdateDto;
import pl.tradeengine.domain.event.DivergenceDetectedEvent;
import pl.tradeengine.domain.event.DomainEvent;
import pl.tradeengine.domain.event.FvgCreatedEvent;
import pl.tradeengine.domain.event.FvgFilledEvent;
import pl.tradeengine.domain.event.FvgTouchedEvent;
import pl.tradeengine.domain.event.PriceCandleEvent;
import pl.tradeengine.domain.event.SwingPointDetectedEvent;
import pl.tradeengine.domain.model.AlertMode;
import pl.tradeengine.domain.model.AlertToSend;
import pl.tradeengine.domain.model.BiasStatus;
import pl.tradeengine.domain.model.Direction;
import pl.tradeengine.domain.model.DivergenceSignal;
import pl.tradeengine.domain.model.FvgKind;
import pl.tradeengine.domain.model.FvgStatus;
import pl.tradeengine.domain.model.FvgZone;
import pl.tradeengine.domain.model.PriceCandle;
import pl.tradeengine.domain.model.SignalSource;
import pl.tradeengine.domain.model.Symbol;
import pl.tradeengine.domain.model.Timeframe;
import pl.tradeengine.domain.port.BiasRepository;
import pl.tradeengine.domain.port.DivergenceRepository;
import pl.tradeengine.domain.port.FvgRepository;
import pl.tradeengine.domain.port.SwingPointRepository;
import pl.tradeengine.domain.scenario.ScenarioEngine;

import java.math.BigDecimal;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Set;

@Slf4j
@Service
public class WebhookProcessingService {
    private final ScenarioEngine scenarioEngine;
    private final AlertDispatchService alertDispatchService;
    private final FvgRepository fvgRepository;
    private final DivergenceRepository divergenceRepository;
    private final BiasRepository biasRepository;
    private final SwingPointRepository swingPointRepository;

    private static final Set<Timeframe> BIAS_TIMEFRAMES = Set.of(Timeframe.D1, Timeframe.W1);

    private static final int X_OUTSIDE_CANDLES_TO_PAUSE = 4;
    private static final int Y_AFTER_FILLED_TO_EXPIRE   = 5;


    public WebhookProcessingService(ScenarioEngine scenarioEngine, AlertDispatchService alertDispatchService, FvgRepository fvgRepository, DivergenceRepository divergenceRepository, BiasRepository biasRepository, SwingPointRepository swingPointRepository) {
        this.scenarioEngine = scenarioEngine;
        this.alertDispatchService = alertDispatchService;
        this.fvgRepository = fvgRepository;
        this.divergenceRepository = divergenceRepository;
        this.biasRepository = biasRepository;
        this.swingPointRepository = swingPointRepository;
    }

    public void handleFvg(FvgAlertDto dto) {
        recordFvg(mapDtoToFvgZone(dto), SignalSource.TV);
    }

    /** Nowa strefa FVG — z webhooka albo policzona ze świec ({@code source}). */
    public void recordFvg(FvgZone fvgZone, SignalSource source) {
        FvgZone savedFvg = fvgRepository.save(fvgZone);

        DomainEvent event = new FvgCreatedEvent(savedFvg);

        log.info("[{}] Saved {} id={}, symbol={}, tf={}", source, savedFvg.getKind(), savedFvg.getId(),
                savedFvg.getSymbol().code(), savedFvg.getTimeframe());
        process(event, source);
    }

    public void handleDivergence(DivergenceAlertDto dto) {
        recordDivergence(mapDtoToDivergenceSignal(dto), SignalSource.TV);
    }

    /** Dywergencja — z webhooka albo policzona ze świec ({@code source}). */
    public void recordDivergence(DivergenceSignal signal, SignalSource source) {
        DivergenceSignal savedSignal = divergenceRepository.save(signal);

        DomainEvent event = new DivergenceDetectedEvent(savedSignal);

        log.info("[{}] Saved Divergence id={}, symbol={}, tf={}", source, savedSignal.getId(),
                savedSignal.getSymbol().code(), savedSignal.getTimeframe());
        process(event, source);
    }

    /**
     * Webhook {@code MOMENTUM_WAVE}. JSON z Cipher B nie niesie ceny ani czasu świecy, więc szczyt
     * albo dołek zapisuje się z ceną 0 i czasem przyjścia — tak jak zawsze z TradingView.
     */
    public void handleMomentumAlert(MomentumAlertDto dto) {
        recordMomentum(new Symbol(dto.symbol()), Timeframe.fromCode(dto.timeframe()), dto.direction(),
                BigDecimal.ZERO, ZonedDateTime.now(), SignalSource.TV);
    }

    /**
     * Przecięcie WaveTrend: na D1/W1 ustawia bias, na pozostałych interwałach zapisuje szczyt
     * ({@code BEARISH}) albo dołek ({@code BULLISH}). Ze świec przychodzi z ceną zamknięcia świecy
     * i jej czasem zamknięcia — Grinder bierze tę cenę jako {@code entryPrice} alertu.
     */
    public void recordMomentum(Symbol symbol, Timeframe timeframe, String direction, BigDecimal price,
                               ZonedDateTime at, SignalSource source) {
        String rawDirection = direction.toUpperCase();

        if (BIAS_TIMEFRAMES.contains(timeframe)) {
            updateBias(symbol, timeframe, rawDirection);
        } else {
            registerSwingPoint(symbol, timeframe, rawDirection, price, at, source);
        }
    }

    private void updateBias(Symbol symbol, Timeframe timeframe, String rawDirection) {
        BiasStatus status;
        try {
            status = BiasStatus.valueOf(rawDirection);
        } catch (IllegalArgumentException e) {
            log.warn("Unknown Bias Status: {}", rawDirection);
            return;
        }

        String reason = "MOMENTUM_WAVE_" + timeframe.name();
        log.info("📢 BIAS UPDATE: {} on {} changed to {}", symbol.code(), timeframe, status);

        biasRepository.updateBias(symbol, timeframe, status, reason);
    }


    private void registerSwingPoint(Symbol symbol, Timeframe timeframe, String rawDirection, BigDecimal price,
                                    ZonedDateTime at, SignalSource source) {
        String swingType = "BULLISH".equals(rawDirection) ? "SWING_LOW" : "SWING_HIGH";

        log.info("[{}] 🌊 SWING POINT: {} on {} -> {} @ {}", source, symbol.code(), timeframe, swingType, price);

        swingPointRepository.save(symbol, timeframe, swingType, price, at);

        SwingPointDetectedEvent event = new SwingPointDetectedEvent(
                symbol, timeframe, swingType, price, at
        );
        process(event, source);
    }


    public void handlePriceUpdate(PriceUpdateDto dto) {
        recordPriceUpdate(mapDtoToPriceCandle(dto), ZonedDateTime.now(), SignalSource.TV);
    }

    /**
     * Zamknięta świeca ceny przesuwa strefy FVG po cyklu życia. {@code now} to chwila, od której
     * liczą się czasy dotknięcia, wyjścia ze strefy, wypełnienia i wygaśnięcia: z webhooka czas
     * przyjścia, ze świec — czas zamknięcia świecy (uzupełniona po przerwie świeca nie przesuwa
     * stref „teraz”, tylko wtedy, kiedy się zamknęła).
     */
    public void recordPriceUpdate(PriceCandle tempCandle, ZonedDateTime now, SignalSource source) {

        List<FvgZone> intersectedFvgs = fvgRepository.findIntersectingOpenFvgs(
                tempCandle.symbol(), tempCandle.low(), tempCandle.high()
        );

        int consumed = fvgRepository.consumeExpiredFilled(now);

        List<FvgZone> touchedHtf = fvgRepository.findTouchedForSymbolOnTimeframes(
                tempCandle.symbol(),
                List.of(Timeframe.H1, Timeframe.H4, Timeframe.D1)
        );

        for (FvgZone fvg : touchedHtf) {
            boolean inZone = candleIntersectsFvg(tempCandle, fvg);

            if (inZone) {
                if (fvg.getLeftZoneAt() != null || fvg.getAlertMode() == AlertMode.PAUSED) {
                    fvgRepository.resumeArmed(fvg.getId());
                }
                continue;
            }

            if (fvg.getLeftZoneAt() == null) {
                fvgRepository.setLeftZoneAt(fvg.getId(), now);
                continue;
            }

            ZonedDateTime pauseAt = fvg.getLeftZoneAt()
                    .plus(fvg.getTimeframe().getDuration().multipliedBy(X_OUTSIDE_CANDLES_TO_PAUSE));

            if (now.isAfter(pauseAt) && fvg.getAlertMode() != AlertMode.PAUSED) {
                fvgRepository.setAlertMode(fvg.getId(), AlertMode.PAUSED);
            }
        }


        if (consumed > 0) {
            log.info("Consumed {} expired filled FVGs", consumed);
        }

        for (FvgZone fvg : intersectedFvgs) {
            if (fvg.getStatus() == FvgStatus.FILLED || fvg.getStatus() == FvgStatus.CONSUMED) {
                continue;
            }

            boolean isFilled = false;

            if (fvg.getDirection() == Direction.LONG && tempCandle.low().compareTo(fvg.getLowerPrice()) <= 0) {
                isFilled = true;
            } else if (fvg.getDirection() == Direction.SHORT && tempCandle.high().compareTo(fvg.getUpperPrice()) >= 0) {
                isFilled = true;
            }

            if (isFilled) {
                ZonedDateTime expiresAt = now.plus(fvg.getTimeframe().getDuration().multipliedBy(Y_AFTER_FILLED_TO_EXPIRE));
                fvgRepository.markFilled(fvg.getId(), now, expiresAt);

                log.info("FVG status updated to FILLED for id: {}", fvg.getId());

                FvgZone filledFvg = new FvgZone(
                        fvg.getId(),
                        fvg.getSymbol(),
                        fvg.getTimeframe(),
                        fvg.getDirection(),
                        fvg.getLowerPrice(),
                        fvg.getUpperPrice(),
                        fvg.getStrength(),
                        fvg.getKind(),
                        FvgStatus.FILLED
                );

                DomainEvent fvgFilledEvent = new FvgFilledEvent(filledFvg, now);
                log.info("Emitting FvgFilledEvent for FVG id={}", filledFvg.getId());
                process(fvgFilledEvent, source);

            } else {
                if (fvg.getStatus() == FvgStatus.CREATED) {
                    fvgRepository.markTouched(fvg.getId(), now);

                    log.info("FVG status updated to TOUCHED for id: {}", fvg.getId());

                    FvgZone touchedFvg = new FvgZone(
                            fvg.getId(),
                            fvg.getSymbol(),
                            fvg.getTimeframe(),
                            fvg.getDirection(),
                            fvg.getLowerPrice(),
                            fvg.getUpperPrice(),
                            fvg.getStrength(),
                            fvg.getKind(),
                            FvgStatus.TOUCHED
                    );

                    DomainEvent fvgTouchedEvent = new FvgTouchedEvent(touchedFvg, now);
                    log.info("Emitting FvgTouchedEvent for FVG id={}", touchedFvg.getId());
                    process(fvgTouchedEvent, source);
                }
            }
        }

        DomainEvent event = new PriceCandleEvent(tempCandle);
        process(event, source);
    }

    private PriceCandle mapDtoToPriceCandle(PriceUpdateDto dto) {
        Symbol symbol = new Symbol(dto.symbol());
        Timeframe timeframe = Timeframe.fromCode(dto.timeframe());

        return new PriceCandle(
                symbol,
                timeframe,
                null,
                null,
                new BigDecimal(69),
                dto.currentHigh(),
                dto.currentLow(),
                dto.close()
        );
    }

    /** Przedrostek alertów z webhooków TradingView — {@link SignalSource#TV}. */
    public static final String SOURCE_PREFIX = SignalSource.TV.prefix();

    /** Alert dziedziczy źródło zdarzenia, które go wywołało: {@code TV · } albo {@code HL · }. */
    private void process(DomainEvent event, SignalSource source) {
        List<AlertToSend> alerts = scenarioEngine.onEvent(event);
        if (alerts == null || alerts.isEmpty()) {
            return;
        }
        alertDispatchService.dispatch(alerts.stream().map(source::label).toList());
    }

    private FvgZone mapDtoToFvgZone(FvgAlertDto dto) {
        Symbol symbol = new Symbol(dto.symbol());
        Timeframe timeframe = Timeframe.fromCode(dto.timeframe());
        Direction direction = Direction.fromSignal(dto.direction());
        FvgStatus status = FvgStatus.valueOf(dto.fvgStatus());
        FvgKind kind = FvgKind.fromSignalType(dto.signalType());

        return new FvgZone(
                null,
                symbol,
                timeframe,
                direction,
                dto.fvgLow(),
                dto.fvgHigh(),
                null,
                kind,
                status
        );
    }

    private DivergenceSignal mapDtoToDivergenceSignal(DivergenceAlertDto dto) {
        Symbol symbol = new Symbol(dto.symbol());
        Timeframe timeframe = Timeframe.fromCode(dto.timeframe());
        Direction direction = Direction.fromSignal(dto.direction());
        double strength = calculateStrengthBasedOnContext(dto);

        return new DivergenceSignal(
                null,
                symbol,
                timeframe,
                direction,
                strength,
                ZonedDateTime.now()
        );
    }

    private double calculateStrengthBasedOnContext(DivergenceAlertDto dto) {
        return 21.37;
    }

    private boolean candleIntersectsFvg(PriceCandle candle, FvgZone fvg) {
        return candle.high().compareTo(fvg.getLowerPrice()) >= 0
                && candle.low().compareTo(fvg.getUpperPrice()) <= 0;
    }

}
