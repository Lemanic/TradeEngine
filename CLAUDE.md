# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Build & Run

**The Maven wrapper is NOT in git** — neither on `master` nor on feature branches, despite what
this file claimed for a long time. `mvnw` exists in local working trees only, so a fresh clone has
to build with a system `mvn` (3.9+, JDK 25). Commands below use `./mvnw` because it is there
locally; substitute `mvn` where it is not.

- Build: `./mvnw clean package`
- Run all tests: `./mvnw test`
- Run a single test: `./mvnw test -Dtest=TradeengineApplicationTests#contextLoads`
- Run the Spring Boot app (dev profile, H2 in-memory DB, port 8081): `./mvnw spring-boot:run`
- Run the standalone backtest (no Spring): `./mvnw exec:java -Dexec.mainClass=pl.tradeengine.backtest.BacktestApplication` — or launch `BacktestApplication.main` from the IDE.

Java target is **25** (set in `pom.xml`, despite the README badge saying 21). Spring Boot 3.5.7. Lombok is enabled via the annotation processor.

### CI and releases (GitHub Actions)

- `.github/workflows/ci.yml` — `mvn verify` on every push (system Maven, no `mvnw`). Tests needing the
  git-ignored `data/` skip themselves; the migration tests need no Docker.
- `.github/workflows/release.yml` — a tag `v<numbers>` (e.g. `v2026.12.22`, a second one that day
  `v2026.12.22.2`) **on a commit that is on master** builds, tests and publishes a GitHub Release with
  `tradeengine.jar`, `tradeengine.jar.sha256` and a build provenance attestation
  (`gh attestation verify tradeengine.jar --repo Lemanic/TradeEngine`). A tag on a branch fails the
  workflow on purpose: prod will deploy the newest release.
- The version comes from the tag: `pom.xml` has `<version>${revision}</version>` and the release passes
  `-Drevision=<tag without v>`; locally it stays `0.0.1-SNAPSHOT`. `META-INF/build-info.properties`
  in the jar carries it (`build.version`).
- The repo is public, so the jar is public too. It holds no secrets — prod reads them from Windows
  User variables.

### Required environment variables

The dev profile is active by default (`application.yml`) and still reads these env vars at startup — without them the context fails to load:

- `DB_USER`, `DB_PASSWORD` — for the datasource. In dev these can be `sa` / empty (see `.run/TradeengineApplication.run.xml`).
- `TELEGRAM_BOT_TOKEN`, `TELEGRAM_CHAT_ID` — referenced in dev YAML too, but the Telegram publisher bean is `@Profile("prod")` only; in dev `LoggingAlertPublisher` is wired instead.

Activate prod against PostgreSQL (`localhost:5432/postgres`) with `-Dspring.profiles.active=prod`.

The portfolio module adds `CMC_API_KEY`, `PORTFOLIO_RABBY_ADDRESS` and
`PORTFOLIO_TREZOR_EVM_ADDRESS` — all optional at startup, see [Portfolio module](#portfolio-module).
Supply them outside the repository, in `config/application-{profile}.yml` (git-ignored).

## Database schema (Flyway)

The prod schema is built by **Flyway** from `src/main/resources/db/migration`, at startup, before
Hibernate's `validate`. Nothing is run by hand before a jar any more. Flyway is on only in prod
(`application-prod.yml`); dev and tests stay on H2 with `ddl-auto: create`.

- **A schema change is a new migration** `V<n>__what.sql` in the same PR as the entity change:
  a new table, column, index, or a value added to an enum stored in one of the four oldest tables
  (below). Never edit a migration that is already on master — Flyway checksums it and refuses to
  start.
- **V1 is special: it converges any earlier state.** Prod existed before Flyway, built by hand from
  `sql/*.sql`, and which of those scripts ran there is not known for sure. So prod is baselined at
  **0, not 1** (`spring.flyway.baseline-version` in `application.yml`), V1 runs there like on an
  empty database, and everything in it is idempotent and additive (`IF NOT EXISTS`). From V2 on,
  migrations are ordinary.
- **Enum CHECKs of the four oldest tables** (`divergence_signal`, `fvg_zone`, `market_bias`,
  `swing_point`): Hibernate created them with the enum values of the day, `validate` never reads
  them, and a new value fails only as an INSERT at runtime. V1 replaces every one of them — whatever
  it is called — with `<table>_<column>_check` holding the full current enum, `NOT VALID` (new rows
  are checked, old ones are not, so a row with a value since removed cannot stop the start).
  **A new enum value needs a migration doing the same**; `FlywayMigrationTest` fails until there is
  one. The newer tables (from `sql/*.sql`) have no enum CHECKs.
- `sql/*.sql` is **history** now: everything in it is in V1. `sql/check_prod_tables.sql` and the
  other read-only queries are still useful for looking around.
- The first start with Flyway on prod creates `flyway_schema_history` with a `0 BASELINE` row and a
  `1` row. Afterwards `SELECT version, description, success FROM flyway_schema_history` is the
  answer to "what ran on prod".

## Testing

### Stack
- JUnit 5 + Mockito (already on the classpath via `spring-boot-starter-test`)
- AssertJ for fluent assertions
- Use `@ExtendWith(MockitoExtension.class)` for pure unit tests (no Spring context)
- Use `@SpringBootTest` + `@ActiveProfiles("test")` only for integration tests that need the full context

### Coverage

`jacoco-maven-plugin` runs on every `mvn test`; the report lands in
`target/site/jacoco/index.html`. **There is deliberately no `check` rule** — coverage is there to
be looked at, never to fail a build.

### Test profile

`src/test/resources/application-test.yml` exists and holds the H2 datasource plus stubs for the
env-var placeholders that the dev/prod YAML reads. Two things in it are load-bearing and easy to
delete by accident:

- **`app.strategies` must be present.** `ScenarioRegistry` reads it in `@PostConstruct` and in both
  getters, so a profile without that key fails context startup with an NPE, not with a readable
  message.
- **`LoggingAlertPublisher` is `@Profile({"dev", "test"})`.** `AlertPublisher` has no other
  implementation outside `prod` (Telegram), so without `test` on that list every
  `@SpringBootTest @ActiveProfiles("test")` dies on a missing `AlertPublisher` bean. That is why
  `contextLoads` used to run under `dev` — and therefore depended on `DB_USER` in the environment
  and on the git-ignored `config/application-dev.yml`.

### Conventions
- Test class name: `<ClassName>Test` in the same package under `src/test/`
- One test class per production class. Exception: `WebhookProcessingService` is split per entry
  point (`...HandleFvgTest`, `...HandleDivergenceTest`, `...HandleMomentumAlertTest`,
  `...HandlePriceUpdateTest`, `...EventEmissionTest`), because one class per method keeps the
  arrange blocks honest.
- Use `InMemory*Repository` adapters (already exist in `backtest/`) as fakes — **do not mock repositories**
- **`Mockito.verify` is not used anywhere in this suite.** To assert what a collaborator received,
  write a fake that records it. The ones that exist, all in `src/test/java/pl/tradeengine/`:
  `FakeAlertPublisher` (records published lists), `InMemoryAlertMuteRepository` and
  `FakeSeenSymbols` (alert mutes, in `application/service/`), `RecordingScenario` (records every `DomainEvent`
  it saw), `RecordingBiasRepositoryFake` (keeps `reason`, which `InMemoryBiasRepository` logs and
  drops), `StatefulFvgRepositoryFake` and `StatefulSwingPointRepositoryFake`.
- `application/service/WebhookChainHarness` assembles the real production chain without Spring:
  `WebhookProcessingService → ScenarioEngine → ScenarioRegistry → RecordingScenario` and
  `AlertDispatchService → FakeAlertPublisher`. Use it whenever the assertion is about **which**
  domain event was emitted — a mocked `ScenarioEngine` stubbed with `any()` cannot see that.
- Fixtures: static factories in `TestFixtures` (not builders, despite what this file used to say).
- For `GrinderStrategyScenario` tests: instantiate directly (like `BacktestApplication` does), don't load Spring

### Where fakes disagree with the JPA adapters

Relevant whenever a scenario test is green: the in-memory fakes and the real adapters have
**opposite** window boundaries, so a fixture sitting exactly on the edge proves nothing.

| Port | In-memory fake | JPA adapter |
| --- | --- | --- |
| `DivergenceRepository.findAllByDirectionSince` | `!isBefore(since)` — inclusive | `…DetectedAtAfter…` — **exclusive** |
| `SwingPointRepository.findRecentSwings` | `isAfter(since)` — exclusive | `detectedAt >= :since` — **inclusive** |

`StatefulSwingPointRepositoryFake` follows the adapter (inclusive) and implements
`getLastSwingDirection`, which `InMemorySwingPointRepository` returns `null` from — without it the
direction gate in `GrinderStrategyScenario` (lines 93 and 192) is always permissive and its two FVG
branches cannot be tested at all. These boundaries can only be pinned for real with a
`@DataJpaTest` on the adapters, which does not exist yet.

### Migrations run on a real PostgreSQL

The `@DataJpaTest`s on H2 build the schema from the entities, so they never see a migration.
`src/test/java/pl/tradeengine/db/` does: `TestPostgres` starts an embedded PostgreSQL (zonky,
binaries from Maven Central — **no Docker**, so it runs in CI too; major version in `pom.xml`).

- `EmptyDatabaseSchemaTest` — a new machine: the migrations alone must satisfy Hibernate's
  `validate` for every entity. A new entity or column without a migration fails here.
- `PreFlywayProdSchemaTest` — the first prod start with Flyway, on `db/pre-flyway-prod.sql`, a
  reproduction of the hand-built prod made deliberately worse (old enum CHECKs, one under an odd
  name, missing tables and columns, rows).
- `FlywayMigrationTest` — the same with the Flyway API: baseline at 0, rows survive, V1 run again
  changes nothing, every enum CHECK equals its Java enum. It reads `spring.flyway.*` from
  `application.yml` rather than keeping a copy.

### What NOT to test
- DTOs and Lombok-generated code
- `TradeengineApplication` (covered by existing `contextLoads`)
- Pine Script output formatting in `backtest/`

## Architecture

This is a hexagonal/ports-and-adapters DDD application. The signal flow is:

```
TradingView webhook  →  adapter.inbound.TradingViewWebhookController
                     →  application.service.WebhookProcessingService  (maps DTO → domain event, persists via ports)
                     →  domain.scenario.ScenarioEngine                (fan-out to enabled Scenarios)
                     →  domain.scenario.* Scenario implementations    (return List<AlertToSend>)
                     →  application.service.AlertDispatchService
                     →  domain.port.AlertPublisher                    (Logging in dev, Telegram in prod)
```

Key things that are not obvious from any single file:

### Two entry points, two wirings

1. **`TradeengineApplication`** — Spring Boot. Scenarios are Spring beans (some `@Component`, some declared in `config/GrinderStrategyConfig`). `ScenarioRegistry` collects all `Scenario` beans into a map keyed by `name()` and cross-references them against the `app.strategies` list in YAML to decide which are enabled and on which timeframes. Repositories are JPA-backed (`adapter.outbound.persistence.*PersistenceAdapter` → `Jpa*Repository`).

2. **`BacktestApplication`** — a plain `main` with no Spring context. It instantiates `GrinderStrategyScenario` directly, registers them in `BacktestScenarioRegistry`, and uses `InMemory*Repository` adapters. It drives the system by replaying CSV candles via `HistoricalCandleLoader` + `CandleTimeline` and feeding them through `BacktestRunner`, which synthesizes the same `DomainEvent`s the webhook flow would produce. Output is Pine Script written under `output/`.

When changing scenario logic, make sure both paths still work. `GrinderStrategyScenario` currently has `handleFvgTouchTrigger` / `handleFvgInteraction` branches commented out in `onEvent` with a `// TURN IT OFF FOR BACKTESTING` marker — that comment is load-bearing context, not dead code.

### Strategy enablement is data-driven

Strategies are not selected by classpath presence. Each `Scenario` bean declares a stable `name()` (e.g. `"GRINDER_SWING_D1_H1"`, `"DOUBLE_DIVERGENCE_STRATEGY"`), and `application-{profile}.yml`'s `app.strategies` list decides which are `enabled` and which `timeframes` they apply to. Adding a new strategy means: implement `Scenario`, register the bean, and add a YAML entry. Renaming `name()` without updating YAML silently disables the strategy.

### The Grinder strategy uses three timeframes at once

`GrinderStrategyScenario` is parameterized by **biasTimeframe** (D1 or W1, where market bias is derived), **poiTimeframes** (HTF FVG zones to look for), and **triggerTimeframe** (LTF swing-point or FVG-touch trigger). Two beans of this class are wired in `GrinderStrategyConfig` — `GRINDER_SWING_D1_H1` and `GRINDER_POSITION_W1_H4` — so the same code drives swing- and position-trading variants. The `triggerTimeframe` in YAML must match the value passed in `GrinderStrategyConfig`, otherwise `ScenarioRegistry.getScenariosFor` will skip the scenario.

### FvgLtfConfirmationScenario — the only enabled strategy in dev

`name()` = `"FVG_LTF_CONFIRMATION"` · `id()` = `3L` · registered as `@Component` (no factory config needed)

This strategy is `enabled: true` in `application-dev.yml` across timeframes `[M1, M3, M5, M15, H1, H4]`.
It operates in two layers: a structural **HTF context** (H1/H4 FVG zone) and a **LTF confirmation trigger**.

**Signal flow:**

1. An HTF FVG on **H1 or H4** is touched (`FvgTouchedEvent`) → the zone becomes "armed". No alert is fired at this stage — only logging. The zone stays armed as long as its status is `TOUCHED` (not `FILLED`/`CONSUMED`).
2. While any HTF FVG is armed for the given symbol+direction, the strategy listens for one of two LTF triggers:
    - **Divergence trigger** — `DivergenceDetectedEvent` on any of `[M1, M3, M5, M15, H1, H4]`, but with a minimum count requirement within a rolling `DIV_LOOKBACK_CANDLES = 40` candle window:
        - `M1` → 4 divergences minimum
        - `M3` → 2 divergences minimum
        - `M5, M15, H1, H4` → 1 divergence (single is sufficient given HTF context)
    - **LTF FVG trigger** — `FvgCreatedEvent` on `[M5, M15, H1]` in the **same direction** as the armed HTF FVG
3. Either trigger fires an `AlertToSend`. Risk management fields (`sl`, `tp`) are intentionally `ZERO` / `Optional.empty()` — not in scope yet.

**HTF FVG selection rule:** when multiple armed HTF FVGs exist for the same symbol+direction, H4 is preferred over H1 (higher TF context is stronger). This is hardcoded in `findArmedHtfFvg()` via `HTF_CONTEXT_TIMEFRAMES` index sort — do not reorder that list without understanding the impact.

**Important distinctions from GrinderStrategy:**
- This scenario does **not** use `BiasRepository` or `SwingPointRepository` — only `FvgRepository` and `DivergenceRepository`.
- `BIAS_TIMEFRAMES = {D1, W1}` in `WebhookProcessingService` is **unrelated** to this strategy's timeframe sets. FVG_LTF_CONFIRMATION has its own `HTF_CONTEXT_TIMEFRAMES = {H1, H4}` and `LTF_DIVERGENCE_TIMEFRAMES = {M1…H4}`.
- This strategy has **no backtest path** — it is Spring-only and cannot be run via `BacktestApplication`.

### Bias vs. swing points split

In `WebhookProcessingService.handleMomentumAlert`, the set `BIAS_TIMEFRAMES = {D1, W1}` decides whether an incoming momentum alert updates the bias (via `BiasRepository`) or registers a swing point (via `SwingPointRepository`). The same split is mirrored in `BacktestRunner` (`handleWaveTrendCross`). Keep them in sync.

### FVG lifecycle is stateful in the DB

FVG status transitions (`CREATED → TOUCHED → FILLED → CONSUMED`) and the `AlertMode` (ARMED/PAUSED) are driven by `handlePriceUpdate`. Two timing constants live there: `X_OUTSIDE_CANDLES_TO_PAUSE = 4` (pause alerts after price leaves the zone) and `Y_AFTER_FILLED_TO_EXPIRE = 5` (TTL after fill before consumption). The backtest path in `BacktestRunner.updateFvgStates` re-implements similar transitions against `InMemoryFvgRepository` — but its rules differ slightly (e.g., backtest doesn't use AlertMode pausing). When changing FVG state semantics, check both.

### Webhook payloads come from TradingView Pine Script

The DTOs in `application/dto/` are tuned for specific Pine Script payloads, not generic alerts. The `Symbol`, `Timeframe`, `Direction`, `FvgKind` mappers (`fromCode` / `fromSignal` / `fromSignalType`) define the wire contract.

A planned replacement — computing these signals in the app from Hyperliquid candles, so the paid
TradingView plan can go — is in progress: candles are collected (stage 2) and divergences are
computed from them in shadow mode, with `HL · ` alerts next to the `TV · ` ones (stage 3). Findings, the market list and the plan are in `docs/tradingview-to-hyperliquid.md`;
see [Market data](#market-data-candles-from-hyperliquid) for the implementation.

### Market data (candles from Hyperliquid)

`market-data.hyperliquid.enabled` (on in prod, off in dev/test) collects closed candles of 43
markets into `market_candle`. It **emits no domain events** yet — that is stage 3.

```
CandleCollectionRunner (one worker thread for everything)
  → CandleCollectionService.catchUp per market, then HyperliquidCandleStream (WebSocket, 5m)
  → CandleStreamTracker closes candles → CandleCollectionService.onClosed
  → CandleAggregator: M5 → M15…D1, D1 → D2, D3, W1 → MarketCandlePersistenceAdapter
```

Things that are not obvious from the code:

- **Only M5 is live; everything else is built from it.** Natives come from REST only on the first
  run (history), after an outage longer than the 17 days of M5 Hyperliquid keeps, and to replace a
  bucket built with a hole (`AggregatedCandle.complete() == false`). Built and native candles were
  verified identical on real data (`CandleAggregatorTest`, a real BTC day).
- **W1 starts on Monday, not on Hyperliquid's Thursday** (`CandleBuckets`), so W1, D2 and D3 are
  never fetched natively.
- **Candles are closed by the clock, 5 s after their end** — Hyperliquid sends nothing at the
  boundary, the next candle appears with its first trade (38 s late on TRB in the recording). The
  last update before the boundary equals the REST candle; verified on recorded frames
  (`src/test/resources/hyperliquid/ws-candle-frames.txt`). After a disconnect the candles in
  progress are dropped and the gap is filled by REST.
- **`ScheduledExecutorService` must not become a bean** in `MarketDataConfig`: with
  `@EnableScheduling` Spring would run every `@Scheduled` task (portfolio, fill alerts) on it.
- `RequestWeightBudget` caps candles at 900 of the 1200/min per IP; the first run takes ~35–40 min.
- `symbol` in the YAML must be the name TradingView sends today (`syminfo.ticker`) — mutes and
  signal history match it exactly. The prod names are an assumption until confirmed.

The tables (`market_candle`, `shadow_divergence`) exist whether the flag is on or off — the
entities are scanned either way, and prod runs `validate`; they come from the Flyway migrations.

**Adding a value to `Timeframe` needs a migration too.** The original tables
(`divergence_signal`, `fvg_zone`, `market_bias`, `swing_point`) carry
`CHECK (timeframe IN (…))` constraints, and `validate` does not look at them — a new value only
fails as an INSERT at runtime. See [Database schema](#database-schema-flyway); `FlywayMigrationTest`
fails until the migration is there.

#### Divergences from candles (stage 3, shadow mode)

`ClosedCandleListener` → `ShadowDivergenceService` computes the TradingView divergence algorithm on
every closed candle M15…W1 and stores it in `shadow_divergence`; with `shadow.alerts: true` (prod)
`ShadowDivergenceAlerts` runs the double-divergence strategy on those and sends `HL · …` messages
next to the `TV · …` ones from webhooks. Not obvious from the code:

- **The live divergence alerts come from "Wavetrend in Dynamic Zones"**, ported as
  `domain/indicator/WavetrendDivergenceDetector` (wt1, pivots 5/1, no thresholds) — 80 of 80
  production alerts reproduced to the candle on charts that share Hyperliquid's data.
  `backtest/indicators/WtDivergenceDetector` is Cipher B and matches 2–15% of them; it is **not**
  the alert source, whatever older notes say.
- **Shadow divergences never go into `divergence_signal`.** The TV-fed `DoubleDivergenceScenario`
  pairs from that table, so one there would send a real alert. The second strategy instance reads
  `shadow_divergence` through `ShadowDivergenceSignals`.
- **Neither `ShadowDivergenceSignals` nor the second `DoubleDivergenceScenario` is a bean**: a
  second `DivergenceRepository` would break injection, and `ScenarioRegistry` builds a map by
  `name()`, so a second scenario of the same name fails startup. `MarketDataConfigTest` pins both.
- **Do not use `PriceCandleUtils.hlc3` on these prices** — it rounds to 8 decimal places, and
  `kPEPE` per token is ~0.000004. `ShadowDivergenceService.hlc3` keeps 16 significant digits.
- The warm-up (300 candles per timeframe from the database) emits nothing, and alerts are skipped
  for candles that closed more than 15 minutes ago — a restart or a gap fill never replays alerts.
- Mutes apply to both sides: `scenarioName` stays `DOUBLE_DIVERGENCE_STRATEGY`, only the
  description gets the prefix.

#### Signal sources (stage 4)

`market-data.signals.divergences` and `market-data.signals.momentum-price-fvg` (`TV` | `HL`,
`SignalSources`) decide where each signal type comes from. Candle-made signals enter through the
**same doors as the webhooks** — `WebhookProcessingService.record*(…, SignalSource)`, which the
`handle*` webhook methods delegate to — so FVG lifecycle, strategies and mutes run the same code.

- **Every strategy alert is prefixed with the source of the event that caused it**: `TV · ` or
  `HL · ` (`SignalSource.label`, applied in `WebhookProcessingService.process`). Tests that compare
  dispatched alerts compare fields, not the instance.
- A type switched to `HL`: the webhook still answers 202 but is ignored; `HL` without candle
  collection fails startup (`SignalSourceConfig`).
- Momentum, price and FVG switch **together** — zones from one source touched by prices from the
  other would be decided on mixed data.
- From candles a swing point carries the real close price and the candle's close time; from
  TradingView it is still price 0 and the receipt time (the Cipher B JSON has neither).
- FVG on W1 stays off unless `signals.w1-fvg` — the TV script labelled the weekly chart `"W"`,
  which `Timeframe.fromCode` rejects, so W1 zones never arrived from TradingView.
- `FvgDetector` lives in `domain/indicator` now and requires the LuxAlgo `close[1]` condition.

### Alert mutes (runtime, per strategy and pair)

YAML still decides which strategies exist and on which timeframes; on top of it, rules in the
`alert_mute` table silence a `(strategy, symbol)` pair — optionally a single timeframe — without a
restart. Driven from the dashboard through `/api/strategies` (`adapter.inbound.StrategyController`
→ `application.service.AlertMuteService`).

- **Filtering happens in `AlertDispatchService`, on the way out.** Scenarios still receive every
  event and still produce the alert; only delivery is dropped (logged as `🔇 MUTED`). That is
  deliberate: a strategy that stopped seeing events would resume on a broken context after
  unmuting. It also means the filter keys on `AlertToSend.scenarioName`, so a scenario that put
  something other than its `name()` there could not be muted.
- **Rules are read from the database on every dispatch that carries alerts**, not cached — alerts
  are rare and there is nothing to invalidate. If the read fails, everything is sent: a redundant
  alert beats a silenced application.
- **A rule is matched exactly.** `TAO` does not mute `TAOUSDT`, no case folding. A `null`
  timeframe means every timeframe, and the two kinds are separate rules: lifting an H1 rule leaves
  an all-timeframes rule in place. Only strategies listed in `app.strategies` can be muted (404
  otherwise), disabled ones included, so a rule is ready when the strategy is switched on.
- **The list of pairs comes from the data**, because `Symbol` is a free string: every symbol seen
  in `divergence_signal`, `swing_point`, `market_bias` or a touched `fvg_zone` within 30 days, plus
  every muted one. `fvg_zone` has no creation time, so a pair that only ever sends untouched FVGs
  is not listed — it can still be muted through the API by name.
- `mute_key` (`strategy|symbol|timeframe`, `*` for all) is the primary key, because `UNIQUE` on
  three columns treats the all-timeframes `NULL` as distinct and would store the same rule twice.
- **No backtest path**: `BacktestApplication` never goes through `AlertDispatchService`.
- **No roles yet**: everyone behind Cloudflare Access on the portfolio host can change mutes.

The table comes from the Flyway migrations, see [Database schema](#database-schema-flyway).

### Price alerts (Telegram)

Commands in the owner's Telegram chat: `/alert btc 45123 dobijamy h1 fvg` stores a one-shot alert,
`/alerts` lists the active ones, `/del 12` (or `/del 12 14`) cancels. When the price touches or
crosses the level a message with the note goes out through `NotificationPublisher`. No expiry.

Buttons: the `/alert` confirmation carries "❌ Anuluj #N" and `/alerts` one button per alert. A
tap cancels like `/del` and edits the message it sat under (confirmation → "anulowany" without the
button, list → refreshed). Nothing is configured on Telegram's side — inline buttons work for any
bot and taps arrive through the same long polling. Callback data is `pa:del:N` / `pa:list-del:N`
(Telegram caps it at 64 bytes, `BotReply.Button` checks).

```
TelegramAlertPublisher (the one long-polling bot: messages and button taps)
    →  PriceAlertCommands (parsing, buttons)
    →  PriceAlertService.create / active / cancel   (table price_alert)
CandleCollectionRunner.onUpdate   →  PriceAlertService.onLiveUpdate   (every trade, seconds)
CandleCollectionService (M5 closed, gap fill, warm-up)  →  PriceAlertService.closedCandles()
```

- **Prices come only from candle collection.** With `market-data.hyperliquid.enabled: false`
  (dev, test) the command answers "no fresh price" and stores nothing. Only the 43 collected
  markets; names resolve by coin, coin without `xyz:`, coin without `k` for per-1000 markets, the
  app symbol, or with a quote suffix stripped (`MarketNames`). A name fitting two markets fits none.
- **Commands and taps are accepted only from `app.telegram.chat-id`** — anyone can find the bot.
  `TelegramAlertPublisher` is `@Profile("prod")`, so there is no way to send a command in dev.
- **Direction is fixed at creation** (level above the price → wait for a rise). A level more than
  10× from the price is refused as a typo; that also catches `45,123` (comma is always decimal).
- **Only prices after creation count.** A candle's high/low cover its whole span, so the candle in
  progress at creation counts by its close plus any high/low beyond the state captured at creation
  (`Watched.baseline`, in memory only — after a restart that candle counts by its close).
- **Warm-up is checked too**, unlike the indicators: a touch while the app was down arrives late,
  marked "wykryte z opóźnieniem", rather than being lost.
- `PriceAlertService` is a bean but **not** a `ClosedCandleListener` — a second bean of that type
  would break injection into `CandleCollectionService`; `closedCandles()` is the listener.
- Prices are `NUMERIC(38, 18)` like the candles: PEPE per token is ~0.000004, and per token is what
  the user types (not Hyperliquid's per-1000 `kPEPE` price).
- **Cancelling and firing exclude each other**: both run under the service's lock. Triggered and
  cancelled rows stay in `price_alert` (status, `triggered_at` / `cancelled_at`), so an old number
  or an old button answers what happened to it.

**Ratio of two markets**: `/alert tao/btc 0.0035 note`, `/alert btc/nasdaq 4.6` (`nasdaq`, `nq`, `ndx` → `xyz:XYZ100`).
Same service, list, buttons and `/del`; `PriceAlert.quote` / `price_alert.quote_symbol` is the second market, `null`
for a plain alert, and every "price" of such an alert is the ratio.

- **Candle high/low are never used for a ratio** — the high of A/B is not the high of A over the high of B. Live, the
  ratio is last price / last price on every update of either leg, only when both are at most 60 s old
  (`MAX_RATIO_LEG_AGE`). A quiet leg loses nothing: its next trade runs the check with two fresh prices.
- **After a gap or a restart** only closes of the *same* M5 candle are divided. Markets catch up one after another, so
  closes of the first leg wait in memory for the second. A ratio wick inside a gap cannot be recovered.
- Creating and listing allow legs up to 5 min old: TAO goes up to 4 min without a trade (measured 2026-12-17…20;
  XYZ100 trades through Saturday, at most 3 min quiet).
- A live update counts as observed no later than its candle's close, so a candle resent after a reconnect is not a
  fresh price.

`price_alert` (with `quote_symbol`) comes from the Flyway migrations, see [Database schema](#database-schema-flyway).

### Pair stop loss (Telegram, alert only)

`pair-stop.enabled` (on in prod) watches **one** long + short pair (e.g. long ETH, short BTC) on a
Hyperliquid sub-account: the stop is a signed USD level of the pair's combined unrealised result
(`/sl -10`, `/sl +0.5`, `/sl be`, `/sl`, `/sl off`), and when the result reaches it one Telegram message says
"close the pair". **Stage 0 — it places no orders.** Plan, stages and open decisions:
`docs/pair-stop-loss-plan.md`.

```
CandleCollectionRunner.onUpdate → PairStopService.onLiveUpdate (next to PriceAlertService, same stream)
own "pair-stop" thread, every 5 s → HyperliquidPairPositionSource (clearinghouseState of PAIR_STOP_ADDRESS)
TelegramAlertPublisher → PairStopCommands → PairStopService.set / cancel / status   (pair_stop, pair_stop_change)
```

- **Result = Σ `szi·(last trade − entryPx)`** in the exchange's units (candles are per token, so the price is
  divided by `priceMultiplier`). No fees, no funding. `/sl` also shows the exchange's own `unrealizedPnl`
  (mark price) for comparison — cents apart is normal.
- **Exactly two positions, opposite sides**, when the stop is created; afterwards it counts only its two coins
  (a third position gets one warning). HL nets positions per coin, so two pairs sharing BTC cannot be told
  apart — hence one pair.
- **A number without a sign is refused** — `10` would otherwise mean −10 here and +10 there.
- **Positions are re-read every 5 s** (was 30 s): between reads the stop counts the old leg sizes. On testnet a
  5 900 $ BTC short added on a thin book started at −7 $ and the stop fired at −7.56 $ instead of −0.5 $.
- **A blind stop must not be silent**: no price of a leg for `max-price-age` (60 s, counted from startup when
  nothing arrived yet) or no position read for `blind-after` (5 min) sends one warning and one "back".
- A failed position read never ends the stop (empty would mean "everything closed"); both legs gone in a
  successful read ends it (`ENDED`).
- Fires once: removed from memory and sent before the write, so a failed write cannot swallow the alert.
- Not a `ClosedCandleListener` and needs `market-data.hyperliquid.enabled` (startup fails otherwise,
  `PairStopConfigTest`); a missing `PAIR_STOP_ADDRESS` only logs a warning.
- `PAIR_STOP_AGENT_KEY` (`pair-stop.agent-key`, the API wallet's private key for stage 1) is only format-checked at
  startup by `AgentKey`, which never prints it (`toString`, error messages). Stage 0 logs a bad key as an error and
  keeps alerting. Never put a real key in a test, not even a testnet one.
- **Stage 1, `pair-stop.auto-close` (off in prod)**: on trigger `HyperliquidPairCloser` closes both legs in one
  `/exchange` call — IOC, reduce-only, limit = mid ± `close-slippage` rounded against us — re-reads positions and
  makes **one** second attempt; then a second message says what was closed and what is still open ("ZAMKNIJ
  RĘCZNIE"), with the fees read back from `userFillsByTime` by order id (the `/exchange` answer has none; shown
  only when the fills cover every filled size, otherwise "unknown"). Closing runs on its own thread (`pair-stop-close`), never on the candle thread or under the lock; every
  outcome, an exception included, ends in a message. With `auto-close` a missing or bad `PAIR_STOP_AGENT_KEY` or a
  missing address fails the start. The network (and so the signature) follows `base-url`; `subaccount: false` only
  for a pair on the agent's own account (testnet). Orders go out through `HyperliquidSigner` (EIP-712 via web3j) and
  `HyperliquidExchange` (`/exchange`: place, cancel). `HyperliquidMsgpack` is hand-written on purpose —
  `msgpack-core` calls `sun.misc.Unsafe` on Java 25, and signing is the last thing that may break on a JDK upgrade.
  Signatures equal the official Python SDK byte for byte (`HyperliquidSignerTest`, vectors and their generator in
  `src/test/resources/hyperliquid/`); a wrong byte gives a different valid signature, which the exchange answers
  with "User or API Wallet … does not exist". Asset numbers differ between testnet and mainnet — always read
  `meta`. Verified live on testnet 2026-12-19 (post-only order placed, seen, cancelled).
- **Testnet from a terminal**: `scripts/pairs/testnet-sl.sh` (`--alert-only` without closing) runs the same
  `PairStopService` + `PairStopCommands` + `HyperliquidPairCloser` with testnet `allMids` as prices (testnet has its
  own prices) and commands typed in the terminal (`tools/TestnetPairStopConsole`, test scope). Key and account from
  the git-ignored `config/hl-testnet.env`; the exchange URL is fixed to testnet, so it cannot touch a real account.
- The sub-account is in Hyperliquid's `unifiedAccount` mode: spot USDC is the perp collateral and
  `marginSummary.accountValue` is only the margin in use. Positions read the same way.

The entities are scanned whether the flag is on or off; `pair_stop` and `pair_stop_change` come from the Flyway
migrations, see [Database schema](#database-schema-flyway).

### Momentum accumulation dry run (Telegram, no orders)

`accumulation.dry-run.enabled` (on in prod) runs the momentum accumulation strategy researched on branch
`momentum-accumulation` on live Hyperliquid candles: buy signals H4 > M15 > M5 (wt1 below −60/−50), sell
signals D1 > M15 > M5 (above +40/+40), a virtual perp account sized by the **floor budget** — the plan in
`docs/momentum-accumulation-research.md` part 5: 500 USD + 500 USD at 35k, buying zone down to 30k (`target-price`),
survival floor 20k with at most −70% of the deposits there (`floor-price`, `loss-at-floor`), a 30% base on the first
buy, 2x cap at purchase, a sale only repays the loan, no stop — and a Telegram
message per buy, sale, zone, top-up, liquidation warning and liquidation. **It places no orders.** The plan towards a
bot on a Hyperliquid sub-account is in `TODO.txt`.

```
CandleCollectionService → (closed M5, M15, H4, D1 of the symbol) → AccumulationDryRunService
    → AccumulationRule ×2 (buy; sell on mirrored candles) → AccumulationLedger → NotificationPublisher
                                                          → AccumulationLedgerStore (JSON file)
                                                          → AccumulationTradeRepository (table)
```

- **One rule for backtest and live.** `domain/accumulation/AccumulationRule` is the state machine;
  `backtest/accumulation/MomentumAccumulationSimulator` only replays history through it. Selling is the same
  rule on mirrored candles (`Bar.mirrored()`: prices 1/p, wt negated, crosses swapped).
- **Order matters**: at one instant the entry candle must come before window and context — the
  non-repainting order, and the order `CandleCollectionService` emits (M5, then the timeframes built from it).
  The warm-up replays the merged histories in that order, so a restart continues the cycle it was in;
  `AccumulationDryRunServiceTest` cuts the warm-up inside a cycle to pin that (a dry run without the replay
  fails it).
- **The account lives in a JSON file** (`state-file`, relative to the working directory, git-ignored). A broken
  file stops the start rather than resetting the account; delete it to start over. The rules' state is never
  stored: it comes back from the candles.
- **History goes to the table `accumulation_dry_run_trade`**: every signal acted on, executed or skipped (cap
  full, nothing above the core) with its reason, plus the account after it. A sale's wt1 is stored with its
  real sign. A failed write is logged and never stops the run — the JSON file, not the table, is the account.
- **Zones are announced too**: a buy or sell cycle opening (🟦 / 🟧) or closing (⬜, with its trades and the account)
  on a context close. Detected by cycle **number**, not by `inCycle()` — one context close can end a cycle and start
  the next, which happens on real BTC H4 (the test fails with the `inCycle` version). Sent after the trades of that
  instant, because a buy on the closing candle still belongs to the cycle; real data has no such buy, so that order is
  pinned only by the code.
- Signals and zone changes from candles closed longer than `max-signal-delay` ago (a gap filled late) are logged, not
  acted on.
- **Only the one `symbol`, and outside the strategy mutes**: it is not a `Scenario` and sends through
  `NotificationPublisher`, not `AlertDispatchService`, so the dashboard neither lists nor mutes it. Off is
  `ACCUMULATION_DRYRUN_ENABLED=false`. The table keeps `core_btc_after` (always 0 now) and stores the leverage
  in `exposure_after` — the schema did not change, so prod needs no migration for the switch.
- **Not a bean**, like the shadow `DoubleDivergenceScenario`: a second `ClosedCandleListener` bean would break
  injection into `CandleCollectionService`. Built in `MarketDataConfig`; a symbol that is not a collected
  market stops the start.
- `AccumulationDryRunServiceTest` runs on real BTC candles from `data/btc_m5.csv` and is **skipped** where that
  git-ignored file is missing.
- **The account moves on every closed M5 candle, signal or not**: funding on the whole position, a virtual
  liquidation at the candle low (maintenance 1.25%; the account is then zero and blocked), planned top-ups. Unlike
  signals, these apply to late candles too — a top-up during a gap is real money.
- **A buy pays for every 2.5% level the price fell since the last buy** (counted down to the target, priced by the
  loss down to the survival floor), not per signal, so the sizing follows the price however few signals come.
  `AccumulationLedgerTest` pins it to `scripts/accumulation/zone_plan.py` (within 1%) and, with the target at the
  floor, to `topup_scenarios.py` (within 3%) — the models the decisions were made on; change them together.
- No fees, no slippage. The state file changed format with the floor budget, hence its new default name
  `accumulation-floor-budget.json`; a file of the old 20%/core rule stops the start (`usuń plik`).

- **A second dry run, `accumulation.dry-run-h8`** (2026-12): buy H8 > M10 > M5 −50/−50, sell H12 > M10 > M5 +50/+40, the
  same plan, its own state file (`accumulation-h8-floor-budget.json`) and history rows (`variant` = `H8`, the first run
  writes `H4`), messages prefixed `H8 · ` (`notify: false` = table only). **M10 is built by the dry run from M5**
  (`DryRunInterval`): Hyperliquid has no 10-minute candles and adding it to `Timeframe` would touch the collection of
  all 43 markets. A bucket with a missing M5 is dropped, not emitted short. Both runs are built in `MarketDataConfig`
  from `AbstractAccumulationDryRunProperties`; two runs on one state file stop the start.
  `AccumulationDryRunH8ServiceTest` pins that its live signals equal the backtest with M10 grouped by hand.

- **A third dry run, `accumulation.overlay-tao`** (2026-12): TAO as **HODL plus a leveraged overlay**
  (`docs/momentum-accumulation-research.md` 3.29), a different account (`domain/accumulation/OverlayLedger`,
  `OverlayDryRunService`): 1000 USD of core bought at the first live price and never sold (that is the HODL it is
  compared with), a buy signal borrows 25% of equity up to 1.25x, the loan is repaid on a sell signal or at the take
  profit +5% over the overlay's average (checked on the M5 high of candles after the last buy), no stop, maintenance 10%
  (Hyperliquid TAO 5x). Signals H8 > M10 > M5 −60/−50, sell D2 > M10 > M5 +30/+40 (part 3.27). File
  `accumulation-tao-overlay.json` (another account kind's file fails the read), rows `variant` = `TAO` in the same table
  — there `btc*` columns hold TAO, `core_btc_after` the core coins, and a take profit is a `SELL` with cycle 0 and
  `skip_reason` = `take profit +5%`. Messages `TAO · `. The signal half is shared: `DryRunSignals` (rules, warm-up
  replay, M10 buckets, zones) drives both account kinds, so the H4/H8 tests pin it for the overlay too;
  `OverlayDryRunServiceTest` pins signals = backtest and the account = `OverlayBacktest`'s arithmetic on M5, restart
  included.

The entity is scanned whether the flag is on or off; `accumulation_dry_run_trade` (with `variant`, default `H4` for
the rows from before the second run) comes from the Flyway migrations, see [Database schema](#database-schema-flyway).

## Portfolio module

Hourly snapshots of a crypto portfolio plus a read API for the dashboard. Independent of the
trading strategies — it shares only the Spring context and the database. **`docs/portfolio-api.md`
is the source of truth for the response shapes**; this section describes the implementation.

### Flow

```
@Scheduled (cron 0 0 * * * *, UTC)   ·  or POST /api/portfolio/snapshots
    → application.service.portfolio.PortfolioSnapshotService
        → domain.port.portfolio.HoldingsSource     (EVM via JSON-RPC, xpub via Blockbook,
                                                   Hyperliquid via /info, Coinbase via CDP,
                                                   manually entered amounts)
        → domain.port.portfolio.PriceProvider      (CoinMarketCap, USD + PLN)
        → domain.port.portfolio.PortfolioSnapshotRepository  (JPA; one hour, one snapshot)

GET /api/portfolio/summary | /history
    → application.service.portfolio.PortfolioQueryService  →  PortfolioMetrics (rounding, sampling)
```

`config.HoldingsSourceRegistry` builds the sources from configuration: EVM wallet entries are
grouped by label, so `Rabby` on ethereum + arbitrum is one source, while every xpub becomes a
source of its own. **The label decides the split in `summary.sources[]` and in the donut**, so it
is chosen for what should be visible separately, not for where the keys happen to live:

- `Trezor` is an EVM address on bsc **and** a Bitcoin xpub — one label, one donut slice, while
  `HoldingsSource.networks()` narrows a failure down to the affected half.
- `Hyperliquid` is **the same address as `Rabby`**, but a separate label, because that capital is
  meant to be its own slice in the donut. Hence it uses `PORTFOLIO_RABBY_ADDRESS` under a
  different name.

Renaming a label resets the carry-forward history for that source: stored positions carry the old
name in the `source` column, so until the first successful snapshot there is nothing to carry
forward from. It heals itself after one cycle.

**Since 2026-12-04 the donut splits by asset, not by source.** The dashboard sums `positions[]` by
`asset` (BTC from `Trezor` and `Hyperliquid` is one slice, TAO from `TAO staking` and `Coinbase`
another); the donut shows no source labels — the positions table does. That works only because every source
names an asset by what it really is (`UBTC` → `BTC`, `UETH` → `ETH` in `spot-tokens`) — keep it
that way, or a wrapped token becomes a slice of its own. `USD` (Hyperliquid perps equity) is
folded into the `USDC` slice — the owner's call: idle and on-perps dollars are one slice — while
the positions table keeps it as its own row. Labels still decide `summary.sources[]` and the source column of the
positions table. Colors are bound to asset symbols now (`palette.ts` in the dashboard), so a new
**asset** that reaches the top five is what needs a palette entry; the source-count discussion
below is history.

**When adding a source, warn the dashboard repository — but the reason is not what used to stand
here.** The first version of this note claimed the donut palette only works for three sources and
that a fourth requires changing the color values. **Both statements are false**, and it is worth
knowing why, because the same mistake misled that side first and then me.

What binds is **the ordering of the series, not the choice of colors**. The contrast validator
treats charts where only neighbours touch (bars, lines) differently from those where any pair can
touch. The donut fell into the second category **only because the front end sorted the slices by
value, descending** — with that sorting any two sources can become neighbours. Measured by them,
in both themes:

| How the palette is used | Sources that pass |
| --- | --- |
| ordered by value (every pair possible) | **4**, and only two sets out of the eight colors pass; at **5** none of the 56 subsets passes |
| fixed order (by name, neighbours invariant) | **6** — the current palette passes every check |

So past four sources, repainting the hexes **will not help**: you have to either reduce the number
of series (fold them into "Other"), or split them across panels, or fix the slice order. That
changes how the chart is read, so it is **the user's decision**, neither ours nor theirs.

As of today: **seven sources** — `Rabby`, `Trezor`, `Hyperliquid`, `Coinbase`, `TAO staking`,
`TRB staking`, `NEAR staking`. `NEAR staking` is the one that arrived last; the six before it were
everything this note described earlier. With slices sorted by value this is past the range in which
**any choice of colors from the documented eight passes the checks in both themes** — already at
five none of the 56 subsets passed, and every further slice only adds pairs that can touch. The
donut works and every slice is labelled, but the contrast threshold is exceeded for some pair of
neighbours.

Seven is also past the **fixed-order** check, which stopped at six. So the one option that used to
need nothing but a reordering is no longer measured either, and `NEAR staking` needs a palette
entry on the dashboard side regardless: `sources[].name` is the stable key a color is bound to.

The fix lies **neither in the backend nor in the palette**: either fold the smallest sources into
"Other", or split them across panels, or fix the slice order. Fixing the order is the one option
that needs least — the current palette was measured as passing every check at six sources in a
fixed order, one short of where the portfolio now stands. This is the user's decision about how his
own chart is read — it is waiting for him.

Observed on the dashboard on 2026-10-27, with amounts masked: six slices at 44.0 / 36.8 / 10.5 /
3.1 / 3.1 / 2.4 percent — so the two smallest are the obvious candidates for "Other" if that is the
route chosen. `NEAR staking`, added 2026-10-30, came in at **0.16 percent**, well below all of
them, which makes it the first candidate of all.

An **eighth** source would exhaust the documented palette outright: eight colors, eight series, no
subset left to choose from. Before adding one, ask the dashboard side to re-run the validator
rather than assuming it fits.

### Degradation rules

Fail softly, but never invent numbers:

| What breaks | Behavior |
| --- | --- |
| A source throws | Amounts carried forward (rule below), positions `stale=true`, snapshot `complete=false` |
| No price for a `cmcId` | Last known price from the database, position `stale=true`, `complete` unchanged |
| No price and no history | Position skipped, `complete=false` — a zero would lie about the portfolio's value |
| Prices unavailable (401/429/network) | Nothing stored, only an `ERROR` in the log |
| No source configured | Nothing stored, a `WARN` in the log |

#### Carrying amounts forward when a source fails

The goal: no hole in the total and no step on the chart, while still not lying. The service walks
snapshots **backwards** and stops at the first conclusive answer:

| What it sees in a snapshot | Conclusion |
| --- | --- |
| positions from that source are present | carries those amounts forward, prices them at **current** prices, `stale=true` |
| no positions, but the snapshot is `complete` | in that snapshot **every** source answered, so the absence of positions is the source itself saying "I no longer hold this" — carrying an older amount forward would resurrect something sold, so it carries nothing |
| no positions, snapshot `complete=false` | inconclusive, because the source may have been failing then too — it keeps looking further back |

The search window is bounded by `portfolio.carry-forward-max-age` (7 days by default). An older
amount is not used: it could have been sold in the meantime, and a wrong number is worse than an
honest hole.

The distinction between "emptied" and "unreachable" is **the essence** here, not a detail. The
first version of this mechanism read only the newest snapshot and lost a position forever once it
was missing from it; the naive fix — "keep looking until you find something" — would resurrect
sold assets. Both behaviors are pinned by tests
(`doesNotResurrectAPositionThatTheSourceReportedAsEmptied`,
`looksPastAnInconclusiveSnapshotInsteadOfLosingThePosition`).

Measured live by breaking the Ethereum RPC: the total fell from 5,321.60 to 5,321.38 USD, i.e. by
0.004% stemming from price movement — without this mechanism it would have fallen by 317.51 USD.

`taken_at` is always truncated to the full UTC hour and is `UNIQUE` — a repeated snapshot within
the same hour **replaces** the previous one. In the JPA adapter, `deleteByTakenAt` + `flush()`
before the write is necessary: without the flush Hibernate would run the INSERT before the DELETE
and blow up on uniqueness.

### Configuration

Prefix `portfolio`, class `config.PortfolioProperties`. The repo is **public**, so the addresses
and the key are read exclusively from outside, with an empty default — a missing variable is a
warning in the log, never a startup failure.

| Variable | Role |
| --- | --- |
| `CMC_API_KEY` | CoinMarketCap key. Without it a snapshot logs an error and stores nothing. |
| `PORTFOLIO_RABBY_ADDRESS` | EVM address for the `Rabby` label (ethereum, arbitrum). |
| `PORTFOLIO_TREZOR_EVM_ADDRESS` | EVM address for the `Trezor` label (bsc). |
| `PORTFOLIO_NEAR_ACCOUNT_ID` | NEAR account for the `NEAR staking` label — named (`x.near`) or implicit 64-hex. Read from the chain, so it never needs refreshing. |
| `PORTFOLIO_TREZOR_BTC_XPUB` | BTC extended public key for `Trezor` (zpub, BIP84). |
| `PORTFOLIO_TREZOR_BCH_XPUB` | BCH account key (xpub, BIP44 — **a different path than BTC**). Dormant today, Blockbook hosts return 403. |
| `PORTFOLIO_TREZOR_BCH_AMOUNT` | BCH amount entered by hand, as long as reading it from the xpub is impossible. Zero it out when enabling the xpub. **Read only on the first startup** — the database rules afterwards, see [Manual amounts](#manual-amounts). |
| `PORTFOLIO_TAO_STAKING_AMOUNT` | TAO amount in staking. **It grows for two reasons — refresh it**, but through `PUT`, not through this variable. |
| `PORTFOLIO_TRB_STAKING_AMOUNT` | TRB amount in staking. As above. |
| `COINBASE_KEY_NAME` | CDP key name: `organizations/{org}/apiKeys/{id}`. Not a secret in itself. |
| `COINBASE_PRIVATE_KEY` | EC private key (SEC1 PEM, `\n` accepted). **This one is a secret — make it read-only.** |
| `DB_USER`, `DB_PASSWORD` | As in the rest of the application. |

Hyperliquid uses `PORTFOLIO_RABBY_ADDRESS` — it has no variable of its own, even though it appears
under its own `Hyperliquid` label in the source breakdown.

`portfolio.carry-forward-max-age` (`7d` by default) bounds how old an amount may be and still be
carried forward after a source fails — see
[Carrying amounts forward](#carrying-amounts-forward-when-a-source-fails).

Values are supplied **outside the repo**, in `config/application-dev.yml` (or `-prod`), which is
in `.gitignore`. A file in `./config/` takes precedence over the one in `src/main/resources`:

```yaml
# config/application-prod.yml — never goes into git
DB_USER: "..."
DB_PASSWORD: "..."
CMC_API_KEY: "..."
PORTFOLIO_RABBY_ADDRESS: "0x..."
PORTFOLIO_TREZOR_EVM_ADDRESS: "0x..."
```

Do not override `portfolio.evm.wallets` there — YAML lists do not merge, they replace, so the
remaining wallets would disappear. Define only the names the placeholders look for.

`portfolio.enabled` turns on **the scheduler only** (`config.PortfolioSchedulerConfig` contributes
`@EnableScheduling`). A manual `POST /api/portfolio/snapshots` works regardless of the flag; in
tests the flag is off.

Networks and the token whitelist live in `application-{profile}.yml`. Contracts and `decimals`
verified on-chain via `symbol()`/`decimals()`, ids via CoinMarketCap:

| Network | Assets | cmcId |
| --- | --- | --- |
| ethereum | native ETH, NPC `0x8eD97a63…08F6`, WOO `0x4691937a…5D4B` (both 18 decimals) | 1027, 27960, 7501 |
| arbitrum | native ETH | 1027 |
| bsc | native BNB, ASTER `0x000Ae314…556A` (18 decimals) | 1839, 36341 |
| bitcoin | BTC from an xpub via Blockbook | 1 |
| hyperliquid | spot, perps equity and staking; separate `Hyperliquid` source | 3408, 34332, 32196, 1027, 1, 34466 |
| coinbase | exchange balances via CDP, whitelist with `min-amount` against dust | 3408, 3773, 13502, 1, 1027 |
| near | native NEAR: staking pools plus the liquid balance, one position | 6535 |
| bittensor, ethereum (staking) | `TAO staking`, `TRB staking` — amounts entered by hand | 22974, 4944 |

Adding an EVM token is **one line of YAML, no code and no schema redeploy**. Follow this procedure
every single time — do not guess the address, the `decimals` or the id:

1. Find the contract address in two independent sources (an explorer + the platform list in CMC).
2. Confirm it on-chain against the target RPC: `symbol()` = `0x95d89b41`, `decimals()` = `0x313ce567`.
3. Check `balanceOf` (`0x70a08231` + the address padded to 32 bytes) against your own address — if
   it comes out zero, it is either the wrong contract or the wrong network.
4. Take the `cmc-id` from CoinMarketCap and add the entry to that network's `tokens`.

This procedure applied to ASTER on bsc: `symbol()` returned `ASTER`, `decimals()` → 18,
`balanceOf` → 354.56577328, CMC id 36341, the platform in CMC matching BscScan.

#### Manual amounts

`portfolio.manual.holdings` holds the entries that cannot be read automatically. **Only the amount
comes from the configuration** — pricing goes down the normal CoinMarketCap path, so the value and
the PLN conversion stay consistent with the rest. A position is **not** `stale` merely because it
is manual (the contract says so), and the source has nothing to call, so it never fails and never
breaks `complete`.

An amount is wealth data, so the tracked YAML holds a placeholder. A zero means "I hold nothing
here right now" — the entry stays declared and comes back once the amount grows. `source` decides
which slice of the portfolio the position joins; `key` is the stable identifier under which
`PUT /api/portfolio/manual-holdings/{key}` addresses it. In production that one path sits
behind an Access application of its own — see
[Two Access applications, two sessions](#two-access-applications-two-sessions).

**The configuration is a registry of WHICH positions exist; the current AMOUNT lives in the
database** (table `manual_holding`). The YAML value is only a seed: `PortfolioConfig` inserts it on
the first startup (`@Bean(initMethod = "seedMissing")`) and from then on only `PUT` changes it —
**editing the YAML no longer does anything**, which is surprising and worth remembering. Without
that split a `PUT` would not survive a restart, and the contractual `updatedAt` would have nowhere
to come from.

The seeding sits in `initMethod` rather than in an `ApplicationRunner`, deliberately: a runner runs
**after** the port opens, so the first request managed to see `updatedAt: null`, which the contract
does not allow.

`ManualHoldingsSource` does not receive the amount in its constructor, but a read function
(`ManualHoldingService::amountFor`), called on every snapshot. That is why changing an amount works
without a restart and without rebuilding `HoldingsSourceRegistry` — but also why it shows up **only
in the next snapshot**, not immediately in `summary`.

Three positions come in this way today: **BCH** (temporarily, because Blockbook hosts return 403)
and **TAO and TRB staking**, which none of our APIs reads.

**The one real weakness: the number is true only up to the moment the state changes.** For BCH that
means "until you move the coins". For staking it is worse, because the amount grows for **two**
independent reasons: **rewards accrue continuously**, and on top of that come **top-ups — the owner
buys regularly and sends to the staking wallet**. The entry therefore ages by itself, always
understating the portfolio, and nothing signals it: neither `stale` nor `complete=false`. Reading
from the chain or an API is always better wherever it is possible.

The practical consequence when updating these amounts: **the rate of growth tells you nothing**. A
jump larger than the reward rate alone would produce — several times within a single day, even — is
an ordinary top-up, not a mistake, and there is nothing to ask about. Only these are suspicious: a
**smaller** value without explanation (unstaking?), an order-of-magnitude slip, or a comma instead
of a decimal point (the API rejects it as `invalid_body`).

**Watch out for double counting.** Positions aggregate by `(source, network, asset, cmcId)`, so a
manual BCH entry and an xpub source under the same label would silently add up.
`HoldingsSourceRegistry` warns about this at startup (`TWO SOURCES COVER '…'`), but the warning
does not replace the decision: when enabling the xpub read, zero out
`PORTFOLIO_TREZOR_BCH_AMOUNT`.

#### Deposits (result against invested capital)

`summary.invested` — how much was paid in and how far the portfolio is above or below it — comes
from `portfolio_deposit`: **one running net total per currency**, not a ledger. The owner pays in
both PLN and USD and chose a single sum per currency over dated entries, so each is set with
`PUT /api/portfolio/deposits/{currency}` (the whole total; a withdrawal lowers it).

- **The other currency is converted with the rate implied by the summary's own snapshot**
  (`total_pln / total_usd`), i.e. today's rate, not the one on the day of the deposit — a single
  sum has no date to look one up for. In exchange the percentage is identical in USD and PLN.
- **Computed on read** in `PortfolioQueryService`, so a `PUT` shows up in `summary` at once —
  unlike manual holdings, which wait for the next snapshot.
- `null` when both totals are zero/unset, or when a deposit in the other currency would have to be
  converted against a snapshot worth zero — no number beats one on a guessed rate.
- Because the totals carry no dates, `change.h24/d7/d30` still **include** deposits; a deposit looks
  like a gain there. Netting flows out of those would need dated entries — a deliberate non-goal.
- In production the `tradeengine-staking` service token needs a **Service Auth policy on the
  host-wide `portfolio` application** to reach `/deposits` (and `/summary`, which `staking list`
  reads); otherwise `scripts/staking` gets a `302`. **Do not add `/summary` to the path-scoped
  application instead**: the dashboard fetches it with the host-wide cookie and would get a `302`
  — the trap described in [Two Access applications](#two-access-applications-two-sessions).

#### Coinbase

`portfolio.coinbase` reads balances through the Advanced Trade API
(`GET /api/v3/brokerage/accounts`). Authentication is a **CDP key**: the name
(`organizations/{org}/apiKeys/{id}`) plus an EC private key in PEM — two separate values, both
from outside. The key should have **read-only** permissions; the portfolio needs nothing more.

`CoinbaseJwt` builds the token per request, and three things are easy to get wrong in it, because
each one ends in a bare `401` with no hint:

- **the algorithm must be ES256** (ECDSA P-256); Ed25519 keys are not accepted;
- **`uri` is `{METHOD} {HOST}{PATH}`** — the host without a scheme, the path without the query
  string — and the token binds to that one request and lives for 120 seconds;
- **JCA signs in DER, while JWS requires a raw `R||S`** of 32 bytes each. Without that conversion
  the token is correctly built and never verifies, and a padding bug surfaces **at random** — only
  when `r` or `s` starts with a byte ≥ 0x80. That is why the conversion has a round-trip test at
  both extremes rather than one example vector.

Coinbase hands the key over as SEC1 PEM (`BEGIN EC PRIVATE KEY`), which `KeyFactory` does not read
— it wants PKCS#8. Rather than adding a library, the 32-byte scalar is extracted from the DER in
`CoinbaseJwt`.

**The currency whitelist matters more here than on-chain.** An exchange account collects dust from
fees and conversions: this portfolio holds `7E-7` BTC and `3.6E-9` ETH, a few cents in total. That
is why a whitelist entry has an optional `min-amount`, which cuts off the dust without dropping the
currency from the configuration.

#### Hyperliquid

`portfolio.hyperliquid` reads capital from the public `POST /info` API (no key, the address goes in
the body). Three separate requests, because none of them covers the whole: `clearinghouseState`
(perps equity), `spotClearinghouseState` (spot balances), `delegatorSummary` (staking). The address
is the same `PORTFOLIO_RABBY_ADDRESS` — **no new environment variable**.

All three buckets land on **one network**, `hyperliquid`, separated by asset. Do not split that
`network` into three: it is the user's decision, and the aggregation key is
`(source, network, asset, cmcId)`, so splitting by network adds nothing when the assets differ anyway.

Three things the code does not show:

- **Tokens wrapped by Unit are priced as what they actually are**, and Hyperliquid states it itself
  in `fullName`: `UETH` is "Unit Ethereum" (ETH, 1027), `UBTC` is "Unit Bitcoin" (BTC, 1),
  `HPENGU` is "Pudgy Penguins" (PENGU, 34466). When adding a token to the whitelist, check
  `fullName` in `spotMetaAndAssetCtxs` — do not guess from the ticker.
- **`accountValue` is not a token balance**, but the account equity in USD after unrealized PnL. It
  is reported as an amount of the `USD` asset priced with USDC (~1), so it comes out as a separate
  row worth exactly that many dollars instead of blending into spot USDC. This position is the most
  volatile one in the portfolio — the account is leveraged (40× observed on BTC) and a liquidation
  can take it to zero.
- **The spot whitelist is mandatory.** Hyperliquid also returns balances for tokens never touched
  (zero UBTC, USDE, USDT0, USDH). Zeros are skipped and everything outside the whitelist is
  ignored — so after a new spot purchase the token has to be added, otherwise it silently
  disappears from the portfolio.

What we deliberately do not read: vault deposits (`userVaultEquities`) and sub-accounts
(`subAccounts`) — checked for this portfolio, they return `[]` and `null`. Once they show up, a
fourth bucket will have to be added.

An API pitfall that cost me a wrong valuation: in `spotMetaAndAssetCtxs` **`universe` and `ctxs`
are not positionally aligned** (330 vs 1003 entries). Join on `ctx.coin` equal to
`universe[].name`, never by `zip`. Our adapter does not use that endpoint — prices come from
CoinMarketCap — but I am noting it, because it is the natural reflex when diagnosing.

#### Fill alerts (Telegram)

Independent of the snapshots and of `portfolio.enabled`: a fixed-delay poll that sends a Telegram
message whenever an order of this address fills — spot buy/sell, perp open/reduce, liquidation.
Config is `portfolio.hyperliquid.fill-alerts`, **off by default**, on in prod. It deliberately
lives under `portfolio.hyperliquid`, because it reuses that section's address, base-url, timeouts
and spot whitelist — **still no environment variable of its own**.

```
FillAlertScheduler (fixedDelay 45s)  →  FillAlertService
    →  TradeFillSource        (HyperliquidFillSource: POST /info, userFillsByTime)
    →  TradeFillRepository    (table hyperliquid_fill — cursor and dedup in one)
    →  NotificationPublisher  (Telegram in prod, log in dev/test)
```

**Not reusing `AlertPublisher`/`AlertToSend` is deliberate.** Only `description` ever reaches
Telegram (`AlertToSend.toString()` returns it alone), so a fill *would* pass through with four
nulls — but `Symbol`/`Direction`/`Timeframe`/`scenarioName` are strategy-shaped (a spot buy is
neither LONG nor SHORT, a fill has no timeframe) and `BacktestRunner` already reads those getters.
Hence a one-method port `NotificationPublisher`. `LoggingNotificationPublisher` is
`@Profile({"dev", "test"})` for the same reason `LoggingAlertPublisher` is — without `test` on that
list every `@SpringBootTest @ActiveProfiles("test")` would die on a missing bean.

**Nor does it reuse `TelegramAlertPublisher`**, which registers a `TelegramLongPollingBot`: a
second bot on the same token means two `getUpdates` and a 409 from Telegram.
`TelegramNotificationPublisher` just POSTs to `sendMessage` through a `RestClient` — no bot
registration, and testable with `MockRestServiceServer`, which the long-polling one is not.

Five things that are easy to get wrong here:

- **Dedup is by `tid`, not by time.** `startTime` in `userFillsByTime` is *inclusive* and several
  fills can share a millisecond, so the last handled fill comes back on every single run. What
  rejects it is the primary key on `tid`; the cursor is just `max(fill_time)`. One table does both
  jobs, there is no cursor row.
- **An empty table means "first run", not "nothing happened".** The API remembers up to 10000
  fills, so a first run stores what it sees from `bootstrap-lookback` (24h) back **without
  notifying** and sends one confirmation message instead. That message is also the proof that the
  whole path to Telegram works.
- **A fill is stored as handled even when no message went out** (over the per-run cap). That is why
  `NotificationPublisher.send` must never throw — otherwise one network error would repeat the
  alert forever. Both implementations swallow and log.
- **`max-messages-per-run` (10) caps a backlog**, sends the oldest and closes with one summary
  line. After a long outage a run can see dozens of fills; a flooded channel is worse than a lost
  detail.
- **A spot fill's `coin` is not a ticker** but a market index (`"@107"`, or `"PURR/USDC"` for
  canonical pairs). `SpotAssetNames` resolves it through one cached `spotMeta` call and then
  through the same `spot-tokens` aliases the valuation uses (`UETH`→ETH, `HPENGU`→PENGU). The
  **raw** name goes to the database and the resolved one into the message: dedup must not depend on
  whether that dictionary answered. When it does not, the message carries `@107` — ugly, but
  better than no alert.

**A market order clicked in the exchange UI gets no message** — perp or spot, opening or
closing; the owner just placed it. A fill does not carry its order type, and `crossed` (taker)
cannot tell either: TP/SL are taker market orders too, and a limit placed across the book fills as
taker at once. So the source asks `orderStatus` (weight 2) once per `oid`, and only
`orderType = Market` with `tif = FrontendMarket` counts as manual — TP/SL come back as
`Stop Market`/`Take Profit Market` with `tif: null`. Liquidations are never looked up, so their
alert cannot depend on that answer. A market order sent through the API (`Ioc`) still alerts, and
so does a fill whose order cannot be read — a redundant message beats a missed limit fill. Such a
fill is still marked seen and does not count against `max-messages-per-run`. Measured on this
account over 30 days: 236 of 312 fills were clicked market orders.

`FillAlertScheduler` registers its task through `SchedulingConfigurer`, **not** with
`@Scheduled(fixedDelayString = …)`: that attribute accepts only a millisecond number or ISO-8601,
so a readable `poll-interval: 45s` from YAML would fail the startup with a `NumberFormatException`.
`ScheduledTaskRegistrar` takes a `Duration` directly. It is `fixedDelay`, not `fixedRate`, so a
slow exchange response cannot build up overlapping polls.

Rate limits are a non-issue: the query weighs 20 against 1200/minute per IP, so a 45 s poll uses
about 3%. A WebSocket subscription (`userFills`) would push in a second but adds reconnects,
ping/pong and filtering the first `isSnapshot: true` frame — deliberately not taken.

What it deliberately does not read: funding (`userFunding`), transfers
(`userNonFundingLedgerUpdates`) and TWAP slice fills (`userTwapSliceFills`). Each is a separate
endpoint and a separate mapping; a TWAP order shows up here as a series of ordinary fills.

#### UTXO chains (xpub via Blockbook)

`portfolio.blockbook` reads balances from an extended public key through Trezor's public Blockbook
(`GET /api/v2/xpub/{xpub}?details=basic`, balance in satoshi). Blockbook derives the addresses
itself and applies a gap limit, so a `zpub` (BIP84) is enough — there is no key derivation on the
application side. Adding BCH means a `bitcoin-cash` network entry with
`base-url: https://bch1.trezor.io`, `cmc-id: 1831`, `decimals: 8` plus a wallet entry under the
same `Trezor` label.

Two things the code does not show:

- **`User-Agent` is mandatory.** Without the header Trezor's server returns `403` with a Cloudflare
  page, not JSON. That is why `portfolio.blockbook.user-agent` is configurable.
- **The xpub travels in the URL path**, and `RestClient` messages quote the URL. That is why
  `BlockbookClient` never lets the source exception's message through — it composes its own, with
  the network name and the HTTP code. An xpub reveals the wallet's entire balance and history, so
  it must not reach the log. There is a test for it (`hasMessageNotContaining`).

A single host is a single point of failure (`btc2.trezor.io` was answering `503` during
implementation), but there is deliberately no failover here: a Blockbook outage is an ordinary
source failure, so the BTC amount carries forward from the previous snapshot and the position gets
`stale=true`.

**BCH is configured, but dormant and currently unreachable.** Two independent obstacles:

- `PORTFOLIO_TREZOR_BCH_XPUB` is missing. BCH has a different derivation path than BTC, so this is
  **a separate key from Trezor Suite** — not the same `zpub`. Without the variable the entry is
  skipped with a `Wallet 'Trezor' has no xpub configured` warning, so nothing breaks.
- As of 2026-10-05: **every host from `bch1` to `bch5.trezor.io` returns `403`** with a Cloudflare
  "Sorry, you have been blocked" page, on every path and regardless of `User-Agent` (checked with a
  browser one too). A control request to `btc1.trezor.io/api/v2` at the same moment: `200`. So it
  is a firewall rule on Trezor's side for the BCH hosts, not a problem with our request, and not
  something to work around.

As long as the block lasts, setting the xpub will only make the source report a failure — i.e.
carry-forward and `stale=true`, with the snapshot `complete=false`. The options once BCH is needed:
wait (the host worked before), point `base-url` at another Blockbook instance (but an xpub reveals
the whole wallet, so that is a trust decision), or run your own instance.

#### NEAR (native staking)

`portfolio.near` reads one account's whole NEAR position: everything delegated to validators plus
the liquid balance, summed into **one** `Holding`. Two public, keyless hosts, which is why the
client carries no `baseUrl`: `api-base-url` (FastNEAR) discovers the pools, `rpc-url` (any NEAR RPC
provider) reads the balances.

This is read from the chain rather than entered by hand on purpose. A staking pool books each
epoch's rewards by **raising the price of a stake share**, so the delegator's balance compounds
with no action — a manual amount would start understating the position the moment it was typed,
exactly the way `TAO staking` and `TRB staking` do. The difference is that this number is readable.

Three things verified against mainnet that no response shape reveals:

- **NEAR reports failures under HTTP 200.** An unknown account answers `200` with a populated
  `error` (`cause.name = UNKNOWN_ACCOUNT`); a missing view method answers `200`, an **empty
  top-level `error`**, and the real failure one level down, *inside* `result`. Both fields are
  checked on every call — status-based handling alone reads either as a successful empty answer.
- **A view call's payload is a JSON array of byte values** (`[34,51,...]`), not a string: decode to
  UTF-8 first, then parse, because a `U128` comes back quoted.
- **Pool discovery lists pools the account has left.** Verified: such a pool reports
  `last_update_block_height: null` and answers `get_account_staked_balance` with `"0"`. The zero is
  what drops it — the block height is not used as a filter, because only the balance is conclusive.

`decimals` is deliberately **not** configurable: yoctoNEAR is 24 places fixed by the protocol, so it
sits in `NearClient.YOCTO_DECIMALS` the way `NATIVE_DECIMALS` does in the EVM client. Blockbook has
it in YAML only because it serves chains with different units.

**One unreadable pool fails the whole source**, rather than contributing a zero. A partial sum
would quietly understate the portfolio and look like a real drop on the chart; the exception hands
the job to carry-forward instead — previous amount, today's prices, `stale=true`, snapshot
incomplete.

Pointing `rpc-url` at a dead host confirmed the first half of that live: the source failed, the
snapshot came back `complete: false`, and the service logged its attempt to fall back. The carry
itself could not be shown that way and is pinned by `PortfolioSnapshotServiceTest` instead —
**a devtools restart re-runs `ddl-auto: create`, which empties the in-memory H2**, so after
changing the config there is never a previous snapshot left to carry from. Worth knowing before
trying to reproduce any carry-forward behaviour by hand in dev.

Pools are discovered per snapshot, so **changing validator needs no configuration change**. What is
configured is only the account id, and it is the sole value from outside. The account id stays out
of every message and log line: it is not a secret the way an xpub is, but it ties the owner to an
on-chain identity, so the discovery error drops its cause (the URL carries the id) while the RPC
error keeps it (the id travels in the body).

Rate limits are a non-issue: one discovery call plus one per pool plus one `view_account`, so three
requests an hour for this portfolio. `free.rpc.fastnear.com` publishes no limit; `rpc-url` is
configuration, so swapping in dRPC, Lava or BlockPI is one line. There is deliberately no failover
— an outage is an ordinary source failure, the same decision as for Blockbook.

What it deliberately does not read: `unstaked_balance` (NEAR in the 2-3 day unbonding window) and
liquid-staking receipts such as Meta Pool's stNEAR. The first is one field away if it is ever
wanted — switch the view method to `get_account`, which returns staked, unstaked and
`can_withdraw` in the same single call. On this account it stands at 1 yoctoNEAR, i.e. rounding
dust. The second is an ordinary FT balance, not staking, and would need a token read instead.

### Market prices (the dashboard's "Rynek" tab)

`GET /api/portfolio/market?range=…` (`MarketPriceController` → `MarketPriceService`): price, chart,
ATH and the last low of the assets in `portfolio.market.assets` (BTC, TAO). Contract in
`docs/portfolio-api.md`, section "Ceny rynkowe".

- **From Hyperliquid candles, not from CoinMarketCap**, so USD only and no `currency` parameter:
  an ATH converted at today's PLN rate would be made up. Needs candle collection; without it
  (dev, test) `assets` is empty.
- **Nothing is stored.** Every request recomputes from all D1 candles, the M5 candles since the last
  closed day and the live candle in `LiveCandles` (fed by `CandleCollectionRunner` next to the price
  alerts), so a new low or ATH shows at once. `LiveCandles` is a bean in `PortfolioConfig`, always —
  empty means only "no live price".
- **The low is the lowest low after the ATH** (the last bear market's bottom), counted from the candle
  after the ATH candle: inside one daily candle the low may have come before the peak.
- **`ath-seed`** is the ATH from before Hyperliquid listed the market (TAO 780 $, 2024-04-11). A
  higher candle replaces it on its own.
- Under `/api/portfolio` on purpose: Cloudflare Access already covers that prefix on the portfolio
  host.

### Database

**Five** tables: `portfolio_snapshot`, `portfolio_position`, `manual_holding`, `hyperliquid_fill`
and `portfolio_deposit`, created in prod by the Flyway migrations (see
[Database schema](#database-schema-flyway)); `sql/portfolio_schema.sql` is where they came from.
Dev (H2, `create`) builds them from the entities itself.

`hyperliquid_fill` is not a trade history: it holds no price and no amount, only the knowledge that
a fill was already handled. Losing it costs nothing worse than one bootstrap message — see
[Fill alerts](#fill-alerts-telegram).

It is pruned to `fill-alerts.retention` (30 days) on every run, **except when that would empty it
completely**. After 30 days without a trade every row is older than the window, and an empty table
means "first run", which stays silent — so without that guard a fill landing between those two runs
would get no alert. The newest row therefore always survives, which also keeps the cursor alive.

`portfolio_snapshot` keeps **both** totals (`total_usd`, `total_pln`), because history, changes and
the ATH are computed separately for each currency — the peak in PLN may fall on a different day
than in USD and cannot be derived by conversion.

### API

| Endpoint | Notes |
| --- | --- |
| `GET /api/portfolio/summary?currency=USD\|PLN` | `204` when there is no snapshot at all. `400` for an unknown currency. |
| `GET /api/portfolio/history?range=24H\|7D\|30D\|90D\|1Y\|ALL&currency=…` | `200` with an empty array when there is no data — not `204`. `400` for a missing/unknown `range`. |
| `POST /api/portfolio/snapshots` | Operator-facing, outside the UI contract: returns the snapshot as stored, in both currencies and at full precision. `503` when nothing was stored. |
| `GET /api/portfolio/manual-holdings` | Registry of manual positions: no values and no prices. Ordered as in the configuration. |
| `GET /api/portfolio/deposits` | Net deposits, one total per currency; both always listed, an unset one as `0` / `updatedAt: null`. |
| `PUT /api/portfolio/deposits/{USD\|PLN}` | Sets the **whole** total, not an increment. `400` → `missing_amount`, `invalid_amount` (negative or more than 2 decimals), `invalid_body`. `404` → `unknown_currency`. |
| `PUT /api/portfolio/manual-holdings/{key}` | Changes **the amount only**. `400` → `missing_amount`, `invalid_amount` (negative), `invalid_body` (text, `NaN`). `404` → `unknown_key`, with the list of available keys in `message`. |

The lower bound of the history window is **exclusive**, the upper one inclusive — otherwise a
24-hour window would hold 25 hourly points instead of the documented 24. At 4h and 1d resolution
the number of points can still exceed the one in the table by one (`30D` → 181), because the
buckets are aligned to UTC boundaries and the window touches the edge bucket. There is no trimming
it: the last point must remain the same snapshot as `summary`. The contract calls these numbers
approximate, so this conforms to the spec — the UI must not assume a fixed number of points.

Both read endpoints are anchored to **the newest stored snapshot**, not to the clock. That way the
last history point is always the same snapshot that `summary` describes — the requirement from the
"Consistency between endpoints" section — even when collection stopped many hours ago.

Precision: amounts 2 places, `pct` 4 and in percentage points, `amount` full precision.
**Exception: `price`** — 2 places above 1.00, and 6 significant digits below. NPC costs ~$0.022, so
two places would turn it into $0.02 and `value` would stop matching `amount × price`; the UI's
`price()` renders 4 places below a dollar anyway.

Two invariants the dashboard relies on, pinned by tests: `sources` is empty **if and only if**
`positions` is empty (every position contributes its source — that is how the UI recognizes an
empty portfolio), and `pct` at `total = 0` comes out `0`, never `null` or `NaN`.

An `amount` with 18 decimal places **does not survive a `double`** —
`6390.281180127170627929` loads in JavaScript as `6390.28118012717`. For display that is
irrelevant, but if the exact amount ever has to be shown, the number in the JSON will not carry it,
and only then is a string worth considering — the contract requires numbers today.

`server.error.include-stacktrace: never` in `application.yml` is **deliberate**: devtools turns
that value up to `ALWAYS`, so without it the `404` body leaked a stack trace. The production
package has no devtools, but response safety should not depend on the classpath.

Schema: `/v3/api-docs` (OpenAPI 3.1, always on), Swagger UI only in dev at `/swagger-ui.html`.
`OpenApiConfig` contains a customizer that rewrites nullable references into `anyOf: [ref, null]` —
without it springdoc emits `{"type":"null","$ref":…}` and the TypeScript generator produces
`ath: null` instead of `Ath | null`.

No CORS: the dashboard is served from the same origin. Authentication lives outside the application
(Cloudflare Access); TradingView webhooks have to stay open, so the policy never covers the whole
domain.

### Deployment

Two subdomains point at **the same application**, so the access policy has to account for that:

| Host | What it serves | Access |
| --- | --- | --- |
| `webhook.tradeengine.app` | `POST /webhooks/*` only | open — TradingView cannot authenticate |
| `portfolio.tradeengine.app` | the dashboard at the root and `/api/portfolio/*` | Cloudflare Access — **two applications**, see below |

**Port: prod runs on 8080**, because `application-prod.yml` does not set `server.port` and Spring
takes the default. Only dev has an explicit `8081`. So point verification commands on the machine
at `http://localhost:8080`.

**The webhook host proxies every path to the origin, not just `/webhooks/*`.** Without an edge rule,
`https://webhook.tradeengine.app/api/portfolio/summary` serves the whole portfolio publicly. That is
why a *default-deny* rule for this host sits in Cloudflare WAF:

```
(http.host eq "webhook.tradeengine.app" and not starts_with(http.request.uri.path, "/webhooks/"))
```
→ Block. It also closes `/portfolio*`, `/v3/api-docs`, `/api/signals/*` and whatever comes later.
Access on the other host does not take care of this — policies work per host.

Before the first startup on prod: the WAF rule (the tables come from Flyway at startup),
then `config/application-prod.yml` **in the process's working directory** (`./config/` is resolved
against the cwd, not against the jar), then the dashboard build in the directory
`PORTFOLIO_UI_DIR` points at.

**The production machine runs Windows**, which invalidates a few reflexes: there is no `sudo`, no
peer auth and no `systemd`, so Postgres is entered with a password (`psql.exe` from
`C:\Program Files\PostgreSQL\{version}\bin`, usually outside `PATH`), and the working directory is
set by the service configuration, not by a unit's `WorkingDirectory`.

#### The Windows service and `deploy.ps1`

The flow end to end, in Polish, is `docs/deploy.md`. The application runs as the Windows service
`tradeengine` (WinSW 2.15.0), installed once by `deploy/windows/install.ps1` and updated by
`deploy/windows/deploy.ps1` from GitHub releases (see [CI and releases](#ci-and-releases-github-actions)).
**A tag is a deploy**: the Task Scheduler task `tradeengine-deploy` (`deploy/windows/schedule.ps1`, registered by
`install.ps1` after a successful first deploy) runs `deploy.ps1 -Scheduled` every 5 minutes.

- **The working directory is the one the jar always ran from**: the dry-run state files
  (`accumulation-*.json`) are relative to it, and in another directory the dry runs would open new
  accounts from zero. `install.ps1` refuses a directory without them (`-SkipStateCheck` to override).
- **The service runs under the user's account**, so that it reads the same User variables the console
  did. Verified at the first install (2026-12-29): it does. Should that ever change,
  `install.ps1 -CopyUserVariables` writes them into the service's own environment (registry), and
  then has to be repeated after every change of a variable.
- **`deploy.ps1` checks the new version through the actuator** on `127.0.0.1:8091`
  (`management.server` in `application-prod.yml`, pinned by `ActuatorEndpointsTest`): `/health` UP
  and `/info` `build.version` equal to the release. Not reachable through the tunnel, which leads to
  8080. On timeout it puts `tradeengine.jar.bak` back; exit codes 0/1/2/3 are in its header.
- **Never move the actuator onto 8080 or expose more endpoints** than `health, info`: the portfolio
  host would serve them to anyone past Access.
- **The scheduled run must never be worse than a manual one**, hence three rules in `deploy.ps1 -Scheduled`
  (state in `deploy-state\` of the application directory): a release that failed (rolled back, not up, or
  refused) is skipped until a newer one — otherwise it is retried and rolled back every 5 minutes; after
  `-Rollback`, `-Version` or `-Hold` it does nothing until `-Resume` or a plain `deploy.ps1` — otherwise it undoes
  the manual choice within minutes; a service that is stopped or not on automatic start is left alone — the
  first-deploy fallback in `docs/deploy.md` stops it to run the old jar. A no-op run writes nothing to
  `deploy.log`, only `logs\deploy-last-run.txt`. A download failure is not a failed release.
- The release carries only the jar: **`deploy.ps1` does not update itself** on the machine; a change to it is
  copied there by hand (remote access: Tailscale + OpenSSH, `docs/deploy.md`).
- `deploy/windows/test/deploy-e2e.ps1`, run by `.github/workflows/deploy-test.yml` on
  `windows-latest` (Windows PowerShell 5.1, dev profile), installs the service and runs upgrade,
  no-op, a release that fails at startup (rolled back), a bad checksum, a jar with the wrong
  `build.version`, manual rollback, a crash restart, the three scheduled rules and the real task (as SYSTEM,
  deploying a release published mid-test). Change the scripts only with it green.
- **The scripts are UTF-8 with a BOM** — Windows PowerShell 5.1 reads a file without one as ANSI and
  mangles the Polish text and emoji in the Telegram messages. Keep the BOM when editing.
- Three Windows PowerShell 5.1 traps that already broke these scripts once: a `$PSScriptRoot` parameter default came out
  empty under `powershell.exe -File` (the task's every run died, so `schedule.ps1` passes `-AppDir` explicitly); a `[string]` parameter turns any object
  assigned to it into text (`$AppDir = Resolve-Path …` then `.Path` fails under strict mode), and a program's
  redirected stderr (`2>&1`, `*> $null`) becomes an error that `$ErrorActionPreference = 'Stop'` throws.
- Stop the jar running in a terminal window before installing: two Telegram bots on one token fight
  with `409` (`install.ps1` refuses while port 8080 is taken).

The dashboard path **must** then come from `PORTFOLIO_UI_DIR` (e.g.
`file:C:/tradeengine/portfolio/`). The default `file:/opt/tradeengine/portfolio/` expands on
Windows to a non-existent `\opt\tradeengine\portfolio\`: startup passes, the API works, and `GET /`
returns 404 — a silent failure, so check it explicitly after a deploy.

A consequence of Access on the whole host: once the session expires, Cloudflare answers a `fetch`
with a redirect to the login page, i.e. HTML with status 200. The front end recognizes this by
`redirect: 'manual'` and `response.type === 'opaqueredirect'`, which is unambiguous because **the
API never answers 3xx** — checked for every path, including a trailing slash. Adding a redirect
under `/api` would break that detection.

#### Two Access applications, two sessions

`portfolio.tradeengine.app` is covered by **two** Access applications, not one, and each hands out
its **own `CF_Authorization` cookie with its own session duration**:

| Application | `aud` | Covers |
| --- | --- | --- |
| host-wide | `e705954a…` | `/`, `/api/portfolio/*`, `/v3/api-docs` |
| path-scoped | `68dd411d…` | `/api/portfolio/manual-holdings` — the write path |

So a live session is not a live session for everything. Measured on 2026-10-25 with one valid
host-wide cookie: `/`, `/api/portfolio/summary` and `/v3/api-docs` answered `200`, while `GET` and
`PUT` on `/api/portfolio/manual-holdings` answered `302` to the login page. Reads work, the write
does not, and nothing is wrong with the application.

**Logging in at the root does not mint the second cookie.** Access authenticates only the
application a request actually asked for, so a session for the write path comes only from opening
`https://portfolio.tradeengine.app/api/portfolio/manual-holdings` in the browser itself. The
browser then holds **two cookies of the same name**, told apart only by their `Path` attribute
(`/` versus `/api/portfolio/manual-holdings`). Copying the wrong one out of DevTools is the trap,
and it looks exactly like an expired token.

Why the second application exists is not recorded here — deliberately gating writes harder than
reads would be a sensible reason, but it could equally be a leftover. Zero Trust shows its
`Session Duration` and its creation date in the audit log; the same two numbers also settle whether
a failing write means a lapsed session or an application added after the last successful write.
**From outside those two causes are indistinguishable**, so do not guess between them.

Diagnosing this from outside, in order:

1. A `3xx` is always Access, never the API (see the paragraph above).
2. Decode the `meta=` parameter of the login redirect. **`auth_status: NONE` means there is no
   token for *that* application** — not that a token was rejected.
3. Compare `aud` in the cookie against `aud` in that `meta`. Both are genuine application AUDs, so
   a mismatch means two applications are in play, **not** that one was deleted and recreated.
   Reading it the second way costs a pointless re-login, because the root mints the other cookie.
4. `GET /api/portfolio/snapshots` answering **`405`** is the quick proof that a request crosses
   Access and reaches Spring: that path lies outside the path-scoped application, so only the
   missing GET handler stops it.

Two consequences worth keeping:

- **From outside, the write needs the service token — and that is the intended path.** The token
  `tradeengine-staking` (Zero Trust → Access controls → Service credentials) is attached to the
  path-scoped application and covers both verbs: verified 2026-10-26, `GET` and `PUT` on
  `/api/portfolio/manual-holdings` each answered `200` carrying `CF-Access-Client-Id` and
  `CF-Access-Client-Secret`. On the dev machine that pair lives in `config/cf-access.env`, kept out
  of the repo by the `/config/` rule in `.gitignore`. **A browser session is simply the wrong
  credential here**: a cookie minted at the root belongs to the host-wide application and is
  refused on this path however fresh it is — which is exactly what makes the failure look like an
  expired token and sends you re-logging in for nothing.
- **`service_token_status: false` in the login `meta` describes the request that was made, not the
  application's configuration.** It never proves that no token is attached; only the application's
  policies in Zero Trust do. (An earlier version of this section drew the wrong conclusion here.)
- **On the prod machine none of this applies**: `http://localhost:8080` skips Cloudflare entirely
  and needs no credential at all.
- **An amount can be verified without read access to `/manual-holdings`**: force a snapshot and
  read it out of `positions[]`. That is how `TAO staking` 11.77 → 15.8676 was confirmed on
  2026-10-25 while the read endpoint stayed gated.

### UI

The backend **does not carry its own UI**. The dashboard is a separate repo
(`tradeengine-dashboard`, Vite + React), built with `base: '/'` and uploaded to a directory on the
production machine. Spring serves that directory from outside the jar:

```yaml
spring.web.resources.static-locations: ${PORTFOLIO_UI_DIR:file:/opt/tradeengine/portfolio/},classpath:/static/
```

`PORTFOLIO_UI_DIR` is supplied in `config/application-prod.yml`, because the path depends on the
machine's operating system — see [Deployment](#deployment).

Releasing the front end then does not force a backend redeploy, and the origin stays single — no
CORS and no second Access policy. `static-locations` **overrides** the defaults, so
`classpath:/static/` has to be listed explicitly. `index.html` lands at the root (`GET /`), the
bundle under `/assets/`, and `config.StaticResourceConfig` splits the cache headers (the reason is
in its javadoc). **Do not add a mapping for `/`** — it would shadow the welcome page and `/` would
return a redirect instead of the dashboard; that is exactly what happened while
`PortfolioPageController` existed.

**No SPA fallback**: the dashboard is a single view with no router, so `/**` does not forward to
`index.html`. Once a router arrives, this will have to be added — it will show up as a 404 when a
subpage is refreshed.

After an API error the front end **never** substitutes demo data — mock mode is enabled only by an
explicit build flag. Quietly slipping in fictional numbers where financial decisions are made is
worse than an error message.

### Out of scope

Deliberately not implemented, so that nobody goes looking for it in the code:

| What is missing | Notes |
| --- | --- |
| A UI form for manual positions | The backend has `GET` and `PUT /api/portfolio/manual-holdings`; the dashboard does not show them. Amounts are changed with curl, see [API](#api). |
| Adding and removing manual positions through the API | Deliberate: `PUT` changes the amount only. A new position means an entry in `portfolio.manual.holdings` and a restart. |
| `unstaked_balance` and stNEAR on NEAR | See [NEAR](#near-native-staking) — the first is a one-field change, the second is an FT balance, not staking. |
| BCH via xpub | The infrastructure is ready: add the `bitcoin-cash` network (`base-url: https://bch1.trezor.io`, `cmc-id: 1831`, `decimals: 8`) and a wallet entry with the `Trezor` label. |
| BTC outside the xpub (e.g. a second wallet) | As above, another entry in `portfolio.blockbook.wallets`. |
| `fxRate` in the response | Contract decision 2 — the rate deliberately does not reach the JSON. |
| Authentication inside the application | Cloudflare Access, see [Deployment](#deployment). |
| Failover between Blockbook servers | An outage is an ordinary source failure: carry-forward and `stale=true`. |
| Fill alerts over WebSocket | Polling every 45s is enough and far less code; see [Fill alerts](#fill-alerts-telegram). |
| Funding, transfers and TWAP slice fills in the alerts | Separate `/info` endpoints, one request and one mapping each. |
| Fill alerts for anything but Hyperliquid | There is no other exchange in this portfolio with an order API. |

### Testing

- `PortfolioMetricsTest` — rounding and history sampling, without Spring
- `PortfolioQueryServiceTest` — `change`/ATH/history on `InMemoryPortfolioSnapshotRepository`,
  including a test that `summary` agrees with the last history point across every range and currency
- `PortfolioSnapshotServiceTest` — carry-forward, price fallback, missing prices, replacing an hour
- `EvmBalanceClientTest`, `CoinMarketCapPriceProviderTest`, `BlockbookClientTest` —
  `MockRestServiceServer`; in tests use a fake xpub, never a real one
- `HoldingsSourceRegistryTest` — including a label spanning EVM and an xpub
- `NearClientTest`, `NearHoldingsSourceTest` — the three traps of [NEAR](#near-native-staking):
  an error under HTTP 200 at both depths, the byte-array payload, and a left-behind pool; plus
  that one unreadable pool fails the whole source instead of summing partially
- `PortfolioSnapshotPersistenceAdapterTest` — `@DataJpaTest`, because JPQL and snapshot replacement
  cannot be checked against a fake
- `PortfolioControllerTest` — `@WebMvcTest` with the real service over a repository fake
- `FillAlertServiceTest` — the three rules of [Fill alerts](#fill-alerts-telegram): a silent first
  run, no repeat on the second, and the per-run cap; over `InMemoryTradeFillRepository`,
  `FakeTradeFillSource` and `FakeNotificationPublisher` with a fixed `Clock`
- `HyperliquidFillSourceTest`, `FillMessageFormatterTest` — `"@107"` resolution (including when
  `spotMeta` fails) and the exact message text
- `TradeFillPersistenceAdapterTest` — `@DataJpaTest`: `tid` really is the primary key, the cursor
  is `max(fill_time)`
- `FillAlertConfigTest` — the only test that loads `FillAlertConfig` at all, because the flag is
  off in the test profile; no address is set, so the context comes up without one exchange call
- `TelegramNotificationPublisherTest` — `MockRestServiceServer`: the token's colon survives the
  URL, and a failed send never reaches the caller

## Source layout

```
src/main/java/pl/tradeengine/
├── adapter/
│   ├── inbound/        — REST controllers (TradingView webhooks, FVG admin)
│   └── outbound/       — Telegram publisher + JPA persistence adapters
├── application/        — DTOs and orchestration services (WebhookProcessingService, AlertDispatchService)
├── backtest/           — Standalone backtest runner (no Spring), in-memory repos, Pine Script export
├── config/             — Spring config, StrategyProperties (@ConfigurationProperties "app"), ScenarioRegistry
└── domain/
    ├── event/          — DomainEvent hierarchy (FvgCreated/Touched/Filled, DivergenceDetected, SwingPointDetected, PriceCandle)
    ├── model/          — Value objects and enums (FvgZone, AlertToSend, Timeframe, Direction, BiasStatus, …)
    ├── port/           — Repository + AlertPublisher interfaces
    ├── scenario/       — Strategy implementations + ScenarioEngine
    └── util/           — PriceFormatter, PriceCandleUtils
```

The portfolio module lives in a `portfolio/` sub-package of each layer
(`domain/model/portfolio`, `domain/port/portfolio`, `application/service/portfolio`,
`adapter/outbound/persistence/portfolio`) plus `adapter/outbound/evm`, `adapter/outbound/near` and
`adapter/outbound/cmc`.
Its tables come from the Flyway migrations (history in `sql/portfolio_schema.sql`); the dashboard it feeds lives in
a separate repository and is deployed next to the jar (see [UI](#ui)).

The Telegram fill alerts follow the same shape in a `fill/` sub-package (`domain/model/fill`,
`domain/port/fill`, `application/service/fill`, `adapter/outbound/persistence/fill`) and share
`adapter/outbound/hyperliquid` with the portfolio — see [Fill alerts](#fill-alerts-telegram). Their
only Spring entry points are `config/FillAlertConfig` and `adapter/inbound/FillAlertScheduler`.

Candles follow the same shape in a `candle/` sub-package (`domain/model/candle`, `domain/port/candle`,
`application/service/candle`, `adapter/outbound/persistence/candle`), with the indicators in
`domain/indicator`, and share `adapter/outbound/hyperliquid` — see [Market data](#market-data-candles-from-hyperliquid). Their only
Spring entry points are `config/MarketDataConfig` and `adapter/inbound/CandleCollectionRunner`; the
tables come from the Flyway migrations.

CSV historical data for backtests lives in `data/` (BTCUSDT, GOLD, USDPLN at H1/H4/D1/W1). Backtest output (Pine Script) goes to `output/`.
`data/` is git-ignored and local only: the candles are TradingView exports, and the repo is public — do not add them back.
