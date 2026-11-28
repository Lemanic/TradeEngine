# Migracja sygnałów z TradingView na świece Hyperliquid

Stan na **2026-11-28**: tylko inwestygacja, **nic nie jest zaimplementowane**. Ten dokument
zbiera ustalenia, żeby dało się wrócić do tematu bez powtarzania researchu. Dostępność rynków
odświeża `scripts/hyperliquid_markets.py` (sekcja [Odtworzenie](#odtworzenie)) — liczby niżej
to zrzut z tego dnia.

## Cel

Płatny plan TradingView jest potrzebny **wyłącznie** dla webhooków. Wykresy można oglądać na
darmowym planie. Darmowy Basic nie ma ani webhooków, ani alertów na wskaźnikach, więc nie da się
zostawić części sygnałów na TV — **całe wejście sygnałów musi przejść do aplikacji**.

Najtańszy plan z webhookami to Essential (~$12.95/mies. rocznie, 20 alertów). Sama
`DOUBLE_DIVERGENCE_STRATEGY` to 8 interwałów × liczba symboli, więc w praktyce potrzebny był
Plus (~$29.95–34.95/mies., 100 alertów). Ceny z porównywarek, nie z oficjalnego cennika.

Efekt uboczny migracji: znika limit alertów — nowy rynek albo interwał to jedna linia w YAML.

## Co dziś przychodzi z TradingView i co już jest w Javie

| Webhook | Co niesie | Kto używa (prod) | Odpowiednik w Javie |
|---|---|---|---|
| `/divergence` | dywergencja WaveTrend z VuManChu Cipher B | `DOUBLE_DIVERGENCE_STRATEGY` (M15…D1) | ✅ `backtest/indicators/WtDivergenceDetector` + `WaveTrendIndicator(9, 12, 3)` — port 1:1 |
| `/momentum` | przecięcie wt1/wt2 | Grinder: bias D1/W1, swingi H1/H4 | ✅ `WaveTrendIndicator.next(...).cross()`, jak w `BacktestRunner.handleWaveTrendCross` |
| `/fvg` | nowe FVG / IFVG | Grinder (POI H4/D1/W1) | ⚠️ `FvgDetector` — tylko zwykłe 3-świecowe FVG, **brak IFVG** |
| `/price` | high/low/close świecy M5 | przejścia FVG (TOUCHED/FILLED, AlertMode) | ✅ to zamknięta świeca M5, nic do liczenia |

`BacktestRunner` robi już prawie wszystko: ze świec produkuje te same `DomainEvent`y co webhooki.
Brakuje tylko źródła świec na żywo.

Przy okazji: `WebhookProcessingService.registerSwingPoint` zapisuje dziś cenę jako
`BigDecimal.ZERO` (placeholder) — przy własnych świecach dostanie prawdziwą cenę zamknięcia.

## Hyperliquid API

Całe API jest **darmowe, bez konta i bez klucza**. Nie ma planów płatnych — jedynym
ograniczeniem jest limit zapytań.

### Świece

```json
POST https://api.hyperliquid.xyz/info
{"type":"candleSnapshot","req":{"coin":"xyz:XYZ100","interval":"5m","startTime":0,"endTime":1795872300000}}
→ [{"t":1795872000000,"T":1795872299999,"s":"xyz:XYZ100","i":"5m",
    "o":"26625.0","c":"26621.0","h":"26625.0","l":"26621.0","v":"2.9961","n":46}, …]
```

- Interwały: `1m 3m 5m 15m 30m 1h 2h 4h 8h 12h 1d 3d 1w 1M` — wszystkie nasze są natywne.
- Odpowiedź to **najwyżej 5000 ostatnich świec** (5m ≈ 17 dni, 1h ≈ 7 mies.). Dłuższej
  historii z API nie da się pobrać.
- WebSocket: `wss://api.hyperliquid.xyz/ws`,
  `{"method":"subscribe","subscription":{"type":"candle","coin":"BTC","interval":"5m"}}`.
  Wiadomość przychodzi **przy każdej transakcji** z bieżącym stanem świecy, **bez flagi
  „zamknięta”** — zamknięcie wykrywa się po zmianie `t`.

### Limity

| | Limit |
|---|---|
| REST | **1200 wagi / min / IP**, wspólne dla wszystkich zapytań |
| `candleSnapshot` | waga **20 + 1 za każde 60 zwróconych świec** (2–3 świece ≈ 21, 5000 ≈ 104) |
| WebSocket | osobny budżet: do 1000 subskrypcji, nie zużywa wagi REST |
| Przekroczenie | `429`, chwilowa odmowa, nie ban |

Na tym samym IP produkcji pracują już alerty o filach (~27 wagi/min) i portfolio (kilka zapytań
na godzinę).

### Pułapki sprawdzone na żywym API

- **Świeca `1w` zaczyna się w czwartek 00:00 UTC** (wyrównanie do epoki), a na TV w
  poniedziałek. Bias W1 Grindera wyszedłby inny — **W1 składamy z D1 od poniedziałku**.
- **Rynki `xyz` (akcje, surowce) handlują 24/7, także w weekendy** — zero dziur, Samsung ma
  pełne 2016 świec M5 w tygodniu. Weekendowe świece wchodzą do średnich WaveTrend, więc sygnały
  na `xyz:XYZ100` czy `xyz:GOLD` **nie pokryją się 1:1** z NASDAQ/GOLD na TV. To inny rynek,
  nie błąd.
- **`kPEPE`, `kBONK`, `kFLOKI` są wyceniane za 1000 sztuk.** Wskaźnikom nie szkodzi (WaveTrend
  jest niezależny od skali), ale ceny w Telegramie będą 1000× większe niż na TV.
- **Rynki `xyz:` wystawia zewnętrzny deployer** (trade.xyz, HIP-3), nie samo Hyperliquid —
  rynek może zostać zdjęty albo przemianowany.
- Na innych giełdach HIP-3 stoją podobnie nazwane, ale **inne** rynki (`para:ANTH`, `io:ANTH`,
  dziesiątki zdelistowanych `GOLD`). Bierzemy wyłącznie `xyz:`.
- Krótka historia: `xyz:ANT` od 2026-10-26 (D1 = 34 świece — sygnałom z D1 nie ufać przez
  kilka miesięcy), `xyz:SPCX` od 2026-05-17.

## Rynki

45 pozycji z listy obserwowanych → **40 dostępnych (89%)**, 5 odpuszczonych.

### Dostępne (40)

Wolumen 24h ze zrzutu 2026-11-28. Jakość: tydzień świec M5 — wszędzie 0 brakujących, udział
świec z ≤2 transakcjami podany tylko tam, gdzie > 0%.

| Lista | Coin na HL | Wolumen 24h | Uwagi |
|---|---|---|---|
| nasdaq | `xyz:XYZ100` | $302 mln | 24/7 |
| ant | `xyz:ANT` | $223 mln | historia od 2026-10-26 |
| spcx | `xyz:SPCX` | $42 mln | historia od 2026-05-17 |
| gold | `xyz:GOLD` | $37 mln | 24/7 |
| samsung | `xyz:SMSN` | $16 mln | ≤2 transakcje: 6% |
| eth | `ETH` | $726 mln | |
| hype | `HYPE` | $426 mln | **HYPE, nie HYPER** (Hyperlane, $126 tys.) |
| near | `NEAR` | $29 mln | |
| lit | `LIT` | $15 mln | „litl” z listy = LIT (Lighter), cena zgodna z CMC |
| aave | `AAVE` | $5.9 mln | |
| doge | `DOGE` | $4.9 mln | |
| pepe | `kPEPE` | $4.9 mln | za 1000 szt. |
| bnb | `BNB` | $4.7 mln | |
| sui | `SUI` | $4.2 mln | |
| link | `LINK` | $4.1 mln | |
| fartcoin | `FARTCOIN` | $3.4 mln | |
| fet | `FET` | $3.2 mln | |
| tao | `TAO` | $2.7 mln | |
| crv | `CRV` | $2.7 mln | |
| sky | `SKY` | $2.6 mln | |
| ltc | `LTC` | $2.2 mln | |
| inj | `INJ` | $2.1 mln | |
| ondo | `ONDO` | $1.7 mln | |
| render | `RENDER` | $1.2 mln | |
| aster | `ASTER` | $0.94 mln | |
| hbar | `HBAR` | $0.89 mln | |
| bch | `BCH` | $0.87 mln | |
| icp | `ICP` | $0.76 mln | |
| xlm | `XLM` | $0.73 mln | |
| purr | `PURR` | $0.67 mln | ≤2 transakcje: 3% |
| cake | `CAKE` | $0.43 mln | |
| pengu | `PENGU` | $0.39 mln | |
| virtual | `VIRTUAL` | $0.38 mln | |
| algo | `ALGO` | $0.28 mln | |
| bonk | `kBONK` | $0.28 mln | za 1000 szt. |
| kas | `KAS` | $0.25 mln | ≤2 transakcje: 1% |
| dash | `DASH` | $0.17 mln | |
| super | `SUPER` | $0.10 mln | ≤2 transakcje: 1% |
| trb | `TRB` | $0.09 mln | ≤2 transakcje: 5% |
| floki | `kFLOKI` | $0.06 mln | za 1000 szt. |

### Odpuszczone (5)

| Lista | Powód |
|---|---|
| qnt | Brak perpa. `xyz:QNT` to **inny instrument**: $33.9 na HL vs $141 Quant na CoinMarketCap. |
| theta | brak |
| nexo | brak |
| tel (Telcoin) | brak |
| orca | brak |

Jeśli kiedyś miałyby wrócić: Binance spot jako drugie źródło świec (niesprawdzone przez API).

## Budżet limitu dla naszych potrzeb

Założenia: 40 rynków; interwały M15 M30 H1 H2 H4 H8 H12 D1 W1 plus M5 jako bieżąca cena.

**Wyższe interwały składamy z M5 w aplikacji.** Świece HL są wyrównane do UTC, a rynki chodzą
24/7, więc H1 z dwunastu M5 ma te same OHLC co natywne H1. Pobieranie każdego interwału osobno
po REST to zły pomysł: o 00:00 UTC zamyka się wszystko naraz (40 × 9 × 21 ≈ 7500 wagi).

| Wariant | Szczyt | W normalnej pracy |
|---|---|---|
| A. REST: tylko M5, co 5 min | ~870/min w minucie zamknięcia (**~72%**) | ~170/min + fille |
| **B. WebSocket M5** ← rekomendacja | 40 z 1000 subskrypcji | **0 wagi REST** na świece; razem z fillami ~2% |

REST zostaje w wariancie B tylko do:

- **uzupełnienia dziury po zerwaniu połączenia** — jednorazowo ~840 wagi;
- **rozgrzewki przy starcie** — historia na wszystkie interwały ≈ **10 000 wagi**. Przy
  ograniczniku na ~połowę limitu (żeby fille dalej działały) to **15–20 min**. Waga zależy
  głównie od liczby zapytań (bazowe 20), nie od liczby świec, więc „brać mniej świec” niewiele
  daje.

**Zapis zamkniętych świec w bazie** skraca restart do pobrania brakującego kawałka (< 1 min), a
do tego historia rośnie ponad limit 5000 świec — przydatne do backtestów. M5 to ~11.5 tys.
wierszy/dobę dla 40 rynków, więc M5 trzeba przycinać (np. 30 dni), wyższe interwały można
trzymać.

### Bieżąca cena

Przy WebSockecie świeca przychodzi przy każdej transakcji, więc bieżąca cena jest na żywo bez
osobnego pobierania. **Na start przejścia FVG zostają na zamknięciu M5** (tak jak dziś
`/price`), żeby dało się porównać z TV. Sprawdzanie przy każdej transakcji (dotknięcie
wykryte natychmiast) to późniejsza opcja — zmienia zachowanie strategii.

## Proponowany kształt w aplikacji

```
HyperliquidCandleStream (WebSocket, subskrypcja 5m na każdy rynek)
  + HyperliquidCandleSource (REST candleSnapshot: rozgrzewka, uzupełnianie dziur; na HyperliquidClient)
  → CandleAggregator            (M5 → M15 … D1, D1 → W1 od poniedziałku)
  → LiveCandleProcessor         (stan WaveTrend / WtDivergenceDetector / FvgDetector na parę rynek × interwał)
       zamknięta M5           → odpowiednik handlePriceUpdate   (/price)
       WaveTrend cross        → handleMomentumAlert              (/momentum)
       dywergencja            → handleDivergence                 (/divergence)
       nowe FVG               → handleFvg                        (/fvg)
  → ScenarioEngine → AlertDispatchService → Telegram   (bez zmian)
```

- Wskaźniki leżą dziś w `backtest/indicators` — przy użyciu w Springu warto je przenieść do
  warstwy domenowej (np. `domain/indicator`), żeby produkcja nie zależała od pakietu
  `backtest`. Obie ścieżki muszą dalej działać (CLAUDE.md, „Two entry points”).
- **Rozgrzewka przy starcie nie emituje zdarzeń** — tylko buduje stan wskaźników. Zdarzenia
  idą wyłącznie dla świec zamkniętych po starcie, więc restart niczego nie powtórzy.
- Webhooki `/webhooks/*` zostają — jako zapasowe wejście albo do ręcznego testu.

Szkic konfiguracji:

```yaml
market-data:
  hyperliquid:
    enabled: true
    shadow: true          # liczy i loguje, ale nie emituje zdarzeń — etap porównania z TV
    timeframes: [M5, M15, M30, H1, H2, H4, H8, H12, D1, W1]
    markets:
      - { coin: TAO,        symbol: TAOUSDT }   # symbol = nazwa, pod którą dziś przychodzi z TV
      - { coin: xyz:XYZ100, symbol: XYZ100 }
      - { coin: kPEPE,      symbol: PEPE, price-multiplier: 0.001 }
```

**`symbol` ma znaczenie**: wyciszenia (`alert_mute`, dopasowanie dokładne), historia dywergencji
i strefy FVG są zapisane pod nazwami z TV. Bez mapowania `TAO` byłby nowym rynkiem obok
`TAOUSDT`.

## Plan

1. **Świece + dywergencje w trybie cienia** — WebSocket M5, agregacja, rozgrzewka, zapis świec;
   dywergencje liczone i logowane obok webhooków, porównanie z `divergence_signal`. Ma sens
   głównie dla krypto — dla `xyz:` webhooki z TV przychodzą z innego rynku.
2. **Momentum, cena, FVG/IFVG** — wymaga źródła Pine wskaźnika FVG.
3. **Przełączenie** — `shadow: false`, wyłączenie alertów w TV, dopiero potem anulowanie
   subskrypcji.

## Otwarte pytania

- **Źródło Pine wskaźnika FVG/IFVG** — nie ma go w repo. Bez niego nie wiadomo, czy
  `FvgDetector` ma te same warunki (np. minimalna wielkość strefy), a IFVG trzeba napisać od zera.
- **Pod jakimi nazwami symbole przychodzą dziś z TV** — potrzebne do mapowania `symbol`. Na
  prodzie:
  ```sql
  select symbol, timeframe, count(*) from divergence_signal
  where detected_at > now() - interval '30 days' group by 1, 2 order by 1, 2;
  ```
- **Backtesty czytają CSV eksportowane z TV** (`data/`, `HistoricalCandleLoader`). Eksport
  danych z wykresu jest na TV raczej funkcją płatną (niezweryfikowane) — po rezygnacji źródłem
  może być zapis świec w bazie.
- Czy sprawdzać FVG przy każdej transakcji zamiast na zamknięciu M5 — po etapie 3.

## Odtworzenie

```bash
SSL_CERT_FILE=/etc/ssl/cert.pem python3 scripts/hyperliquid_markets.py            # dostępność + wolumen
SSL_CERT_FILE=/etc/ssl/cert.pem python3 scripts/hyperliquid_markets.py --quality  # + jakość świec M5 z tygodnia
```

`SSL_CERT_FILE` jest potrzebne tylko dla Pythona z python.org na macOS (brak certyfikatów CA).
Lista rynków i odpuszczonych jest w stałych `MARKETS` i `DROPPED` na górze skryptu.

## Źródła

- [Hyperliquid docs — Rate limits and user limits](https://hyperliquid.gitbook.io/hyperliquid-docs/for-developers/api/rate-limits-and-user-limits)
- [NautilusTrader — Hyperliquid rate_limits.rs](https://nautilustrader.io/docs/core-latest/src/nautilus_hyperliquid/http/rate_limits.rs.html) (waga `candleSnapshot`)
- [Dwellir — Hyperliquid OHLCV](https://www.dwellir.com/docs/hyperliquid/hyperliquid-index/ohlcv-data) (limit 5000 świec)
- [crosstrade.io — Which TradingView plan for webhook alerts](https://crosstrade.io/blog/tradingview-plan-for-webhook-alerts)
- [pineify.app — TradingView pricing 2026](https://pineify.app/resources/blog/how-much-does-tradingview-cost-a-complete-pricing-guide)
