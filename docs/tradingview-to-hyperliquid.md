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
| `/fvg` | nowe FVG | Grinder (POI H4/D1/W1) | ⚠️ `FvgDetector` — zwykłe 3-świecowe FVG; warunki skryptu TV nieznane |
| `/price` | high/low/close świecy M5, wysyłane po zamknięciu | przejścia FVG (TOUCHED/FILLED, AlertMode) | ✅ to zamknięta świeca M5, nic do liczenia |

**IFVG odpada** (decyzja 2026-11-28): skrypt TV nie odróżnia IFVG od FVG, wszystko idzie jako
FVG i na razie tak zostaje. `FvgKind.IFVG` i prefiks `IFVG_` w `fromSignalType` zostają w kodzie,
ale źródło świec ich nie produkuje.

`BacktestRunner` robi już prawie wszystko: ze świec produkuje te same `DomainEvent`y co webhooki.
Brakuje tylko źródła świec na żywo.

Przy okazji: `WebhookProcessingService.registerSwingPoint` zapisuje dziś cenę jako
`BigDecimal.ZERO` (placeholder) — przy własnych świecach dostanie prawdziwą cenę zamknięcia.

## Skrypty TV i kontrakt webhooków

### Który skrypt wysyła który webhook

| Webhook | Skrypt na TV | Status |
|---|---|---|
| `/momentum` | **VuManChu Cipher B [BOT]** — przerobiony Cipher B z blokiem `alert()` na końcu | ✅ źródło znane (wklejone 2026-11-28) |
| `/divergence` | **ulepszona wersja „Wavetrend in Dynamic Zones”** — oryginał zaginął, wklejona wersja bazowa | ✅ baza znana, zmiany nieznane |
| `/fvg` | ❓ skrypt FVG | brakuje |
| `/price` | ❓ prawdopodobnie ten sam co FVG | brakuje |

Oryginału skryptów nie ma w repo ani w historii gita (sprawdzone: pliki, `git log --all -S` po
`alertcondition`, `f_tf_pretty`, „Dynamic Zones”). `output/*.pine` to wyłącznie eksporty
backtestów.

Pełnych źródeł Pine nie trzymamy w repo — **repo jest publiczne**. Miejsce na nie to
`config/pine/` (ignorowane przez `/config/` w `.gitignore`).

### `/momentum` = Cipher B [BOT]

Blok alertu z końca skryptu (autorska część; reszta to publiczny Cipher B):

```pine
isBullishSignal = wtCross and wtCrossUp
isBearishSignal = wtCross and wtCrossDown
if (isBullishSignal or isBearishSignal)
    string direction = isBullishSignal ? "BULLISH" : "BEARISH"
    string levelStr = str.tostring(wt2, "#.##")
    string jsonMsg = '{"symbol": "' + syminfo.ticker + '", "timeframe": "' + f_tf_pretty() + '", "signal": "MOMENTUM_WAVE", "direction": "' + direction + '", "wtLevel": ' + levelStr + '}'
    alert(jsonMsg, alert.freq_once_per_bar_close)
```

Zgodność z Javą:

- WaveTrend: `wtChannelLen = 9`, `wtAverageLen = 12`, `wtMALen = 3`, źródło `hlc3` — dokładnie
  `new WaveTrendIndicator(9, 12, 3)` z `BacktestRunner`.
- `ta.cross(wt1, wt2)` + `wtCrossUp = wt2 - wt1 <= 0` odpowiada `crossUp`/`crossDown` w
  `WaveTrendIndicator.next` (poprzednio `<=`, teraz `>`).
- `request.security(syminfo.tickerid, timeframe.period, …)` w `f_wavetrend` liczy na tym samym
  interwale, więc nic nie zmienia.
- `EMA` w Javie startuje od pierwszej wartości; rozgrzewka (setki świec) zjada różnicę w
  inicjalizacji względem `ta.ema`.
- `wtLevel` (wt2 przy przecięciu) przychodzi, ale `MomentumAlertDto` go nie ma — Jackson w Spring
  Boot ignoruje nieznane pola. Gdyby się przydał, przy własnym liczeniu jest za darmo.

Ustawienia dywergencji w tym skrypcie (wejścia domyślne) zgadzają się z założeniami
`WtDivergenceDetector`: regularne WT włączone, progi 45/-65, druga para 15/-40 włączona,
RSI/Stoch/ukryte wyłączone. **Ale alert dywergencji idzie z innego skryptu** — patrz otwarte
pytania.

### Skrypt „Wavetrend in Dynamic Zones” — źródło `/divergence`

Ustalone 2026-11-28: alerty dywergencji szły z **ulepszonej wersji** tego skryptu, której nie da
się odnaleźć; na czym polegały zmiany — nie wiadomo, wklejona wersja jest „dobrą bazą”. To znaczy
też, że **zdanie z README** („Divergences are recomputed … by a 1:1 port of the VuManChu Cipher B
… the indicator that produces the live alerts”) **jest nieprawdziwe** dla alertów na żywo —
`DoubleDivergenceBacktest` liczy dywergencje innym algorytmem niż ten, który je wysyłał.

Algorytm dywergencji z wersji bazowej (do portu w etapie 3):

- oscylator: `tsi1 = ema(ci, 12)` — czyli **wt1**, nie wt2 jak w Cipherze;
- piwoty `ta.pivotlow/pivothigh(osc, 5, 1)`: 5 świec z lewej, **1 z prawej** — potwierdzenie
  świecę po piwocie (Cipher: fraktal 2+2, potwierdzenie 2 świece po);
- regularna bycza: oscylator wyższy dołek niż poprzedni piwot, cena niższy dołek
  (`low[1] < valuewhen(plFound, low[1], 1)`), poprzedni piwot 2–100 świec wstecz; niedźwiedzia
  symetrycznie na szczytach;
- **bez progów wykupienia/wyprzedania** (Cipher: 45/-65 i 15/-40) — dywergencji będzie więcej.

**Etap 3 liczy w trybie cienia oba algorytmy** (kolumna `algorithm` w `shadow_divergence`) i
porównuje każdy z alertami z TV — dane pokażą, który jest bliżej, i co zmieniała zaginiona wersja.
Dla `/momentum` dalej Cipher B [BOT] (wt2 = SMA 3), patrz wyżej.

Pozostałe różnice tego skryptu, gdyby kiedyś wracał jako źródło momentum:

Jego alerty w wersji bazowej to `alertcondition` z tekstem (`'WT Cross Up {{ticker}}'`), nie
JSON — ulepszona wersja musiała je zmienić.

- linia sygnałowa `ta.sma(tsi1, 4)` zamiast 3 — przecięcia przesunięte czasem o świecę;
- dywergencje przez `ta.pivotlow/pivothigh` na **wt1** (`lbL = 5`, `lbR = 1`, zakres 2–100 świec),
  a nie fraktale 5-świecowe na wt2;
- etykiety alertów są zamienione: `'WT Crossed Up'` odpala na `ta.crossunder`.

Momentum liczymy jak Cipher B — użytkownik potwierdził, że przecięcia praktycznie się pokrywają.

### Kontrakt payloadów

Z DTO, mapperów i `TradingViewWebhookControllerTest`. Testy pisaliśmy sami — potwierdzają, co
aplikacja przyjmuje, nie co dokładnie wysyła TV.

| Webhook | Payload | Wartości |
|---|---|---|
| `/momentum` | `{"symbol","timeframe","signal":"MOMENTUM_WAVE","direction"}` (+ `wtLevel`) | `direction`: `BULLISH`/`BEARISH` → `BiasStatus.valueOf` |
| `/divergence` | `{"symbol","timeframe","signalType","direction"}` | `direction`: `LONG`/`SHORT` (`Direction.valueOf(upper)`); `signalType` ignorowany |
| `/fvg` | `{"symbol","timeframe","signalType","direction","fvgLow","fvgHigh","fvgStatus"}` | `signalType` musi zaczynać się od `FVG_` (lub `IFVG_`); `fvgStatus` ∈ `CREATED TOUCHED FILLED CONSUMED` |
| `/price` | `{"symbol","timeframe","signalType","currentHigh","currentLow","close"}` | `signalType` nieużywany (w testach `PRICE_UPDATE`) |

- **`symbol` = `syminfo.ticker`**, czyli ticker **bez prefiksu giełdy** (`BINANCE:TAOUSDT` →
  `TAOUSDT`). To te nazwy trzeba odtworzyć w mapowaniu `market-data.hyperliquid.markets[].symbol`.
- **`timeframe` = `f_tf_pretty()`**: `M5 M15 M30 H1 H2 H4 H8 H12 D1 W1` — wprost nazwy enuma
  `Timeframe` (`fromCode` to `valueOf`). Pułapka bez znaczenia dla nas: miesięczny interwał
  daje `"M1"`, czyli kolizję z minutą.
- `handleFvg` emituje `FvgCreatedEvent` niezależnie od `fvgStatus` z payloadu — przy własnym
  liczeniu nowe FVG zawsze startuje jako `CREATED`, a resztę cyklu robi `handlePriceUpdate`.

## Porównanie z historycznymi alertami TV

**2026-11-28: alerty dywergencji to algorytm „Wavetrend in Dynamic Zones” w wersji wklejonej —
nie Cipher B.** Policzone `scripts/tv_divergence_compare.py` na eksporcie `divergence_signal` z
90 dni (2927 alertów, z czego 1604 na naszych 41 rynkach i interwałach H1–D1) i świecach perpów
Hyperliquid (`scripts/hyperliquid_history_fetch.py`).

Dopasowanie: rynek, interwał, kierunek, świeca potwierdzenia ta sama albo sąsiednia. Okno: od
pierwszego alertu TV na danym interwale — alerty na TV zakładano osobno dla każdego, a liczenie
od pierwszego alertu rynku dawało „nadmiarowe” dywergencje z okresu, gdy alertu jeszcze nie było.

| Źródło wykresu TV | Alertów TV | Wavetrend DZ: odtworzone / trafność | Cipher B (oba zakresy) | Cipher B (1 zakres) |
|---|---|---|---|---|
| **`HYPERLIQUID:`** (te same dane) | 80 | **100% / 98,8%** — 80/80 co do świecy | 15% / 10% | 6% / 8% |
| perpy Bybit/Binance (`*USDT.P`, do ~13.10) | 485 | **93% / 88%** | 12% / 10% | 6% / 8% |
| `CRYPTO:` (od ~15.10) | 1006 | **92% / 88%** | 9% / 6% | 2% / 3% |
| `GOLD`, `005930` (świece wg sesji) | 33 | 52% / 35% | 9% / 4% | 3% / 3% |

Wavetrend DZ po interwałach, wszystkie źródła — odtworzone / trafność: H1 91/83, H2 93/92,
H4 91/91, H8 96/96, H12 98/98, D1 94/100 (%).

Wnioski:

- **Na tych samych danych algorytm jest odtworzony w całości.** Jedyna nadwyżka (XYZ100 H4,
  2026-10-24 20:00, LONG) to najpewniej zgubiony webhook. „Ulepszona” wersja nie zmieniała logiki
  dywergencji — zmieniała wysyłane wiadomości (JSON zamiast tekstu `alertcondition`).
- **7–8% różnicy na `CRYPTO:` i perpach innych giełd to różnica danych**, nie algorytmu: inne
  knoty przesuwają albo usuwają piwot. To koszt przejścia na Hyperliquid, nie do usunięcia.
- **Cipher B nie jest źródłem dywergencji** (2–15% to poziom przypadku). Port w
  `WtDivergenceDetector` i oparty na nim `DoubleDivergenceBacktest` liczą **inny sygnał** niż ten,
  na którym gra strategia — zdanie z README o „1:1 porcie wskaźnika, który wysyła alerty” jest
  błędne. Etap 3 to naprawia.
- Alert przychodził 15–30 s po zamknięciu świecy (mediana) — na zamknięciu, zgodnie z
  `alert.freq_once_per_bar_close`. Odstają tylko `GOLD` i `005930` (świece TV wyrównane do sesji).
- Nazwy symboli zmieniły się w połowie października (`BTCUSDT.P` → `BTCUSD` itd.) — historia i
  wyciszenia sprzed zmiany są pod starymi nazwami; mapowanie w YAML używa nowych.
- W obecnej erze dywergencje TV są tylko na H1, H2, H4, H8, H12, D1 — na M15/M30 nie było żadnego
  alertu, mimo że `app.strategies` je wymienia.

### Momentum i FVG — ustalenia przed etapem 4 (2026-11-28)

**Momentum = przecięcie wt1/wt2 z Cipher B [BOT]** (wt2 = SMA 3), potwierdzone na eksporcie
`swing_point` (90 dni, H1 i H4): perpy Bybit/Binance 7022 alertów TV → **98,0% odtworzonych /
98,6% trafności**, `CRYPTO:` 7277 → **98,7% / 92,6%**; H1 98,2/94,9, H4 98,2/94,5. Na D1/W1 ten sam
alert ustawia **bias** (`WebhookProcessingService.BIAS_TIMEFRAMES`) — historii biasu w bazie nie ma
(`market_bias` trzyma tylko bieżący stan), więc tam do porównania zostaje bieżący stan.

**FVG = „Fair Value Gap [LuxLemaneiro]”** (LuxAlgo z JSON-owym alertem), wejścia domyślne:

- byczy: `low > high[2] and close[1] > high[2] and (low - high[2]) / high[2] > 0`, strefa
  `[high[2], low]`; niedźwiedzi symetrycznie: `high < low[2] and close[1] < low[2]`, strefa
  `[high, low[2]]`;
- **`FvgDetector` w Javie nie ma warunku `close[1]`** (świeca środkowa ma zamknąć się za
  krawędzią pierwszej) — do dodania w etapie 4; zmieni to też wyniki backtestu Grindera;
- alert na `barstate.isconfirmed`, `signalType: "FVG_CREATED"`, `fvgStatus: "CREATED"`;
  „mitigation” ze skryptu (zamknięcie za strefą) służy tylko do rysowania — cykl życia strefy robi
  aplikacja z `/price`;
- **`formatTf3` zna tylko `60`→H1, `240`→H4, `D`→D1.** Na każdym innym wykresie interwał
  przychodzi surowy (`W`, `120`, `15`), `Timeframe.fromCode` go odrzuca i webhook kończy się 400.
  Wniosek: **FVG z TV docierały wyłącznie z H1, H4 i D1** — `GRINDER_POSITION_W1_H4` (POI na D1
  i W1) nigdy nie dostał strefy W1.

Bias brany z momentum Ciphera B — potwierdzone w kodzie i przez zgodność szczytów/dołków powyżej
(ta sama reguła na każdym interwale).

**Wyniki na eksportach `fvg_zone` i `market_bias`** (`scripts/tv_fvg_bias_compare.py`):

- **Bias:** dla 47 z 49 par rynek+interwał (D1, W1) kierunek w `market_bias` = ostatnie przecięcie
  WaveTrend ze świec HL, **na tej samej świecy**; w 2 pozostałych kierunek też się zgadza, różni się
  dzień ostatniego przecięcia.
- **FVG:** 3351 stref TV z obecnej ery; odtworzone **82%** przy tolerancji granic 0,2% i **91%** przy
  0,5% (trafność 67% / 75%). Warunek `close[1]` zmienia 21 stref na 4100 — różnicę robią dane
  (`CRYPTO:` to wygładzony indeks, ma mniej i inne luki niż perp). Stref z wykresów `HYPERLIQUID:`
  w bazie nie ma, więc porównania na identycznych danych dla FVG nie da się zrobić.
- Strefy są wyłącznie na H1, H4 i D1 — zgodnie z `formatTf3` w skrypcie.

## Nazwy rynków: TradingView → Hyperliquid

**Decyzja 2026-11-28: zawsze perpy Hyperliquid**, także tam, gdzie jest spot. Alerty służą do
rozgrywania dynamicznego, a różnica między perpem a spotem (funding, nieco inne knoty) jest dla nich
bez znaczenia. Spot i tak odpadał prawie wszędzie: płynny jest tylko dla BTC (`@142` UBTC, $36 mln),
HYPE (`@107`, $29 mln), ETH (`@151` UETH, $11 mln) i PURR (`PURR/USDC`, $0,7 mln); reszta nie ma
spotu albo ma obrót rzędu tysięcy dolarów — spot NEAR zgubił 3 świece M5 w tygodniu.

Wykresy na TV pochodzą głównie z `CRYPTO:` (indeks TradingView z najdłuższą historią, np.
`BTCUSD`), a czego tam nie było — z `HYPERLIQUID:`. **`symbol` w YAML to ticker z TV**
(`syminfo.ticker`, bez prefiksu giełdy), bo pod tą nazwą są zapisane wyciszenia i historia
sygnałów. To pole jest całym „mapperem”: świece BTC z Hyperliquid zapisują się jako `BTCUSD`
i dalej łączą się ze wszystkim, co przyszło z TV.

| Ticker TV | Rynek HL | Uwagi |
|---|---|---|
| `BTCUSD` | `BTC` | doszedł 2026-11-28 (nie było go na pierwszej liście) |
| `ETHUSD` | `ETH` | |
| `TAOBUSD` | `TAO` | potwierdzone eksportem (27 alertów od 26.09) |
| `HYPEUSD` | `HYPE` | |
| `ANTUSDC.P` | `xyz:ANT` | z `HYPERLIQUID:` |
| `XYZ100USDC.P` | `xyz:XYZ100` | z `HYPERLIQUID:`; z listy wyszło `XYZUSDC.P`, eksport pokazał `XYZ100USDC.P` |
| `GOLD` | `xyz:GOLD` | TV: sesje i weekendy zamknięte, HL 24/7 |
| `005930` | `xyz:SMSN` | ⚠️ TV: KRX w **KRW**, tylko w godzinach giełdy; HL w USD, 24/7 — inny instrument, porównanie sygnałów bez sensu |
| `ASTER2USD` | `ASTER` | |
| `SKY2USD` | `SKY` | |
| `PENGUPUDUSD` | `PENGU` | |
| `LITLUSD` | `LIT` | Lighter |
| `PURRUSDC` | `PURR` | perp, choć ticker wygląda na spot |
| `PEPEUSD`, `FLOKIUSD` | `kPEPE`, `kFLOKI` | mnożnik 0.001 |
| `AAVEUSD` `ALGOUSD` `BCHUSD` `BNBUSD` `CAKEUSD` `CRVUSD` `DASHUSD` `DOGEUSD` `FARTCOINUSD` `FETUSD` `HBARUSD` `ICPUSD` `INJUSD` `KASUSD` `LINKUSD` `LTCUSD` `NEARUSD` `ONDOUSD` `RENDERUSD` `SUIUSD` `SUPERUSD` `VIRTUALUSD` `XLMUSD` | ta sama nazwa bez `USD` | |
| `SPCXUSDC.P`, `BONKUSD`, `TRBUSD` | `xyz:SPCX`, `kBONK`, `TRB` | nie było ich na liście, ale alerty mają — nazwy potwierdzone eksportem |
| `DRAMUSDC.P`, `NVDAUSDC.P` | `xyz:DRAM`, `xyz:NVDA` | dopisane 2026-11-30, bez alertów na TV — ticker w konwencji `HYPERLIQUID:`, niepotwierdzony; historia HL od 2026-05-04 (DRAM) i 2025-11-12 (NVDA) |

Razem **43 rynki** (41 z 2026-11-28 + DRAM i NVDA). Zmiana nazwy po fakcie to `UPDATE market_candle SET symbol = … WHERE symbol = …`.

**Pominięte — z listy tickerów TV, a nie ma ich na Hyperliquid:**

| Ticker TV | Dlaczego |
|---|---|
| `ETHBTC` (Binance) | para ETH/BTC nie istnieje na HL. Z dwóch perpów da się policzyć open i close ilorazu, ale **nie high i low** (maksimum ilorazu nie jest ilorazem maksimów), więc świeca byłaby nieprawdziwa |
| `TOTAL3` | indeks kapitalizacji TradingView (bez BTC i ETH) — nie jest rynkiem, nie ma go nigdzie poza TV |
| `NEXOUSD`, `ORCAUSD`, `QNTUSD`, `TELUSD`, `THETAUSD` | brak perpa na HL (`xyz:QNT` to inny instrument) |

Gdyby miały wrócić: drugie źródło świec (Binance), ten sam port `CandleSource`.

## Interwały i progi strategii

**Decyzja 2026-11-28.**

Świece: **M15 M30 H1 H2 H4 H8 H12 D1 D2 D3 W1**, plus **M5** jako baza do składania i bieżąca
cena (`/price`). D2 i D3 są nowe — dziś aplikacja ich nie zna.

`DOUBLE_DIVERGENCE_STRATEGY`:

| Interwały | Alert po | Dziś w kodzie |
|---|---|---|
| M15 M30 H1 H2 H4 | **podwójnej** dywergencji (druga w tym samym kierunku w ciągu 35 świec) | podwójna na M15…**H8** |
| H8 H12 D1 D2 D3 W1 | **pojedynczej** dywergencji | pojedyncza tylko na H12, D1 |

Co to zmienia w kodzie:

- **`Timeframe`**: nowe `D2(Duration.ofDays(2))`, `D3(Duration.ofDays(3))` między `D1` a `W1`.
  Żaden `switch` nie wylicza wartości enuma (sprawdzone), więc nic nie pęka po cichu.
- **`DoubleDivergenceScenario.SINGLE_SIGNAL_TIMEFRAMES`**: z `{H12, D1}` na
  `{H8, H12, D1, D2, D3, W1}`. Do poprawienia README („up to H8 … on H12 and D1 a single one”)
  i testy scenariusza.
- **`app.strategies`** (prod): `DOUBLE_DIVERGENCE_STRATEGY.timeframes` z
  `[M15 … H12, D1]` na `[M15, M30, H1, H2, H4, H8, H12, D1, D2, D3, W1]` — bez tego
  `ScenarioRegistry` pominie nowe interwały.
- **Składanie D2/D3 z D1, wyrównane do epoki** (`floor(dzień od 1970-01-01 / n)`). Natywne `3d`
  na HL jest wyrównane tak samo — sprawdzone: świece startują w sob 2026-11-21, wt 11-24,
  pt 11-27, wszystkie `dzień epoki % 3 = 0`. **Jak TV kotwiczy 2D/3D — niesprawdzone**, więc kropka
  na wykresie TV może wypaść na inny dzień niż w aplikacji.
- **Momentum na D2/D3 — pułapka.** `WebhookProcessingService.BIAS_TIMEFRAMES = {D1, W1}`, więc
  przecięcie WaveTrend na D2/D3 trafiłoby do `registerSwingPoint` jak na interwale wejściowym.
  Momentum liczymy tylko tam, gdzie go używa Grinder (H1, H4 — swingi; D1, W1 — bias), a nie
  na każdym składanym interwale.
- Miejsce: D2 + D3 to ~33 wiersze na dobę dla 40 rynków, ~2 MB rocznie — bez znaczenia.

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

### Dostępne (40 + BTC = 41)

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

Założenia: 40 rynków; interwały M15 M30 H1 H2 H4 H8 H12 D1 D2 D3 W1 plus M5 jako bieżąca cena.
D2, D3 i W1 nie kosztują żadnego zapytania — składamy je z D1.

**Wyższe interwały składamy z M5 w aplikacji.** Świece HL są wyrównane do UTC, a rynki chodzą
24/7, więc H1 z dwunastu M5 ma te same OHLC co natywne H1. Sprawdzone 2026-11-28 na BTC,
`xyz:XYZ100` i `kFLOKI`: 415 świec H1, 103 H4 i 16 D1 złożonych z M5 — **zero różnic** względem
natywnych. Natywne wyższe interwały pobieramy tylko na rozgrzewkę (M5 sięga 17 dni wstecz, a D1
potrzebuje miesięcy); W1 nigdy natywnie, bo zaczyna się w czwartek. Pobieranie każdego interwału osobno
po REST to zły pomysł: o 00:00 UTC zamyka się wszystko naraz (40 × 9 × 21 ≈ 7500 wagi).

| Wariant | Szczyt | W normalnej pracy |
|---|---|---|
| A. REST: tylko M5, co 5 min | ~870/min w minucie zamknięcia (**~72%**) | ~170/min + fille |
| **B. WebSocket M5** ← rekomendacja | 40 z 1000 subskrypcji | **0 wagi REST** na świece; razem z fillami ~2% |

REST zostaje w wariancie B tylko do:

- **uzupełnienia dziury po zerwaniu połączenia** — jednorazowo ~840 wagi;
- **pierwszej rozgrzewki** — 9 zapytań na rynek (M5…D1), większość po 5000 świec, czyli
  20 + 84 wagi. Razem ~800 wagi na rynek, **~32 000 dla 40 rynków — ok. 35–40 minut** przy
  budżecie 900/min. (Wcześniejsza wersja tego dokumentu podawała ~10 000 i 15–20 min — zaniżone,
  bo pomijało wagę za zwrócone świece.) Zdarza się raz: potem świece są w bazie.

**Zapis zamkniętych świec w bazie** skraca restart do pobrania brakującego kawałka (< 1 min) —
decyzja i szczegóły w [Zapis świec w bazie](#zapis-świec-w-bazie).

## Zapis świec w bazie

**Decyzja 2026-11-28: zapisujemy każdą zamkniętą świecę na każdym interwale, M5 włącznie.**

Dziś aplikacja **nie zapisuje żadnych świec**. Świeca z `/price` służy tylko do przejść FVG w
`handlePriceUpdate` i znika; w bazie lądują wyłącznie wyniki (`divergence_signal`, `swing_point`,
`market_bias`, `fvg_zone`). Tabela świec jest nowa.

### Dlaczego wszystkie interwały, a nie tylko M5

- **HL oddaje tylko 17 dni M5.** Starszej historii D1/H4 nie da się złożyć z M5, bo tych M5
  nigdy nie mieliśmy — historię wyższych interwałów pobraną natywnie przy pierwszej rozgrzewce
  trzeba zapisać taką, jaka przyszła.
- Odbudowa D1 z M5 przy każdym starcie wymagałaby trzymania miesięcy M5 tylko po to, żeby je
  przeliczać.

Każda świeca zapisuje się więc **raz, w chwili zamknięcia** — obojętnie, czy pobrana natywnie
(rozgrzewka), czy złożona z M5 (praca ciągła).

### Tabela

```sql
CREATE TABLE market_candle
(
    symbol    VARCHAR(32)              NOT NULL,  -- nazwa w aplikacji (np. TAOUSDT), nie coin z HL
    timeframe VARCHAR(8)               NOT NULL,  -- M5 … W1
    open_time TIMESTAMP WITH TIME ZONE NOT NULL,
    open      NUMERIC(38, 18)          NOT NULL,
    high      NUMERIC(38, 18)          NOT NULL,
    low       NUMERIC(38, 18)          NOT NULL,
    close     NUMERIC(38, 18)          NOT NULL,
    volume    NUMERIC(38, 18)          NOT NULL,
    PRIMARY KEY (symbol, timeframe, open_time)
);
```

Szkic — typy i skale do potwierdzenia eksportem DDL Hibernate'a, jak przy
`sql/portfolio_schema.sql`.

- **Klucz `(symbol, timeframe, open_time)`** czyni zapis idempotentnym: restart i uzupełnianie
  dziur mogą nadpisywać tę samą świecę bez duplikatów.
- **Tylko świece zamknięte.** Trwająca żyje w pamięci.
- **Stanu wskaźników nie zapisujemy** — przy starcie przeliczamy go na świecach z bazy
  (milisekundy, dane są lokalne).
- Prod ma `ddl-auto: validate`: skrypt w `sql/` trzeba uruchomić **przed** wdrożeniem jarki.

### Retencja (40 rynków)

| Interwał | Wierszy na dobę | Trzymamy |
|---|---|---|
| M5 | 11 520 | **30 dni** (~345 tys. wierszy) |
| M15 | 3 840 | 1 rok |
| M30 | 1 920 | 1 rok |
| H1, H2, H4, H8, H12, D1, W1 | ~1 900 razem | bez limitu |

Rozmiar **zmierzony** 2026-11-28 na Postgresie 15: 200 tys. prawdziwych świec HL (10 rynków,
od ETH po kFLOKI, wstawiane na przemian jak na żywo) zajęło 31 MB, czyli **~162 B na świecę**
(94 B tabela + 68 B indeks klucza). Po roku przy powyższej retencji:

| Część | Wierszy | MB |
|---|---|---|
| M5 (30 dni) | 345 600 | 56 |
| M15 (1 rok) | 1 401 600 | 226 |
| M30 (1 rok) | 700 800 | 113 |
| H1–W1 (rok przyrostu) | 702 880 | 114 |
| Rozgrzewka, jednorazowo (górna granica) | 864 000 | 140 |
| **Razem** | **~4 mln** | **~650** |

Dalej rośnie tylko H1–W1, ~115 MB/rok (M5/M15/M30 stoją w miejscu dzięki przycinaniu). Plus
10–20% na martwe wiersze po usuwaniu, zanim autovacuum odzyska miejsce. Dla porównania: bez
przycinania M5 ~1.1 GB po roku; M15/M30 trzymane 90 dni zamiast roku — ~250 MB + rozgrzewka. Przycinanie przy okazji zapisu albo raz
na dobę — tak jak `hyperliquid_fill` jest przycinane przy każdym przebiegu.

### Restart

```
start → wczytaj ostatnie świece z bazy → przelicz wskaźniki (bez emitowania zdarzeń)
      → dociągnij z HL tylko M5 od ostatniej zapisanej świecy → złóż z nich wyższe interwały
      → subskrybuj M5 i działaj dalej
```

Jedno zapytanie na rynek (~21 wagi) zamiast ~800. Wyjątek: przerwa dłuższa niż 17 dni — brakujących M5 na HL
już nie ma, więc wyższe interwały uzupełniamy natywnie, a dziura w M5 zostaje (nie przeszkadza:
M5 służy tylko do bieżącej ceny).

**Pierwsze uruchomienie** to jedyna pełna rozgrzewka (~35–40 min przy budżecie 900/min).

### Efekt uboczny: dane do backtestów

Tabela może zastąpić CSV eksportowane z TV (`data/`, `HistoricalCandleLoader`). Historia rośnie z
każdym dniem ponad limit 5000 świec HL.

### Bieżąca cena

Przy WebSockecie świeca przychodzi przy każdej transakcji, więc bieżąca cena jest na żywo bez
osobnego pobierania. **Na start przejścia FVG zostają na zamknięciu M5** (tak jak dziś
`/price`), żeby dało się porównać z TV. Sprawdzanie przy każdej transakcji (dotknięcie
wykryte natychmiast) to późniejsza opcja — zmienia zachowanie strategii.

## Kształt w aplikacji

Etap 2 (zbieranie świec) jest zaimplementowany; od etapu 3 dochodzą wskaźniki.

```
CandleCollectionRunner (adapter/inbound; SmartLifecycle; JEDEN wątek na wszystko)
  ├─ start: CandleCollectionService.catchUp(rynek)  ← rozgrzewka/restart, potem dopiero strumień
  ├─ HyperliquidCandleStream (adapter/outbound/hyperliquid; WebSocket 5m, ping, ponowne łączenie)
  │     └─ onUpdate → CandleStreamTracker (application/service/candle)
  │                    zamknięcie: zegarem (koniec + 5 s) albo przejściem na nową świecę
  ├─ co 1 s: przegląd — zamknięcia zegarem; rynek milczący → fillGap (REST, raz na M5)
  └─ co 6 h: retencja
CandleCollectionService (application/service/candle)
  ├─ zamknięta M5 → zapis → CandleAggregator M5 → M15…D1 → zapis
  │                          niepełna (dziura) → natywna z HyperliquidCandleSource
  └─ zamknięta D1 → CandleAggregator D1 → D2, D3 (od epoki), W1 (od poniedziałku) → zapis
HyperliquidCandleSource (REST candleSnapshot; RequestWeightBudget 900/min)
MarketCandlePersistenceAdapter → market_candle
```

Od etapu 3 (jeszcze nie ma):

```
zamknięta świeca dowolnego interwału → LiveCandleProcessor (WaveTrend / WtDivergenceDetector / FvgDetector)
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

Konfiguracja (prod: 43 rynki w `application-prod.yml`; interwały są stałe w kodzie, nie w YAML):

```yaml
market-data:
  hyperliquid:
    enabled: true
    # domyślne: request-weight-per-minute 900, history-candles 5000, close-grace 5s,
    # sweep-interval 1s, ping-interval 50s, max-reconnect-delay 60s, prune-interval 6h,
    # retention {M5: 30d, M15: 365d, M30: 365d}
    markets:
      - { coin: TAO,        symbol: TAOUSDT }   # symbol = nazwa, pod którą dziś przychodzi z TV
      - { coin: xyz:XYZ100, symbol: XYZ100 }
      - { coin: kPEPE,      symbol: PEPEUSDT, price-multiplier: 0.001 }
```

**`symbol` ma znaczenie**: wyciszenia (`alert_mute`, dopasowanie dokładne), historia dywergencji
i strefy FVG są zapisane pod nazwami z TV. Bez mapowania `TAO` byłby nowym rynkiem obok
`TAOUSDT`. **Nazwy w `application-prod.yml` to założenie** (`<COIN>USDT` dla krypto, bo tak
wygląda `TAOUSDT` w notatkach SQL) — do potwierdzenia zapytaniem z [Otwarte pytania](#otwarte-pytania)
przed etapem 3. Zmiana nazwy później to `UPDATE market_candle SET symbol = …`.

### Strumień WebSocket — co pokazało nagranie

Nagrane 2026-11-28 14:32–14:39 UTC, 4 rynki (BTC, `xyz:XYZ100`, kFLOKI, TRB); wycinek w
`src/test/resources/hyperliquid/ws-candle-frames.txt`, odtwarzany w testach.

- Aktualizacja przychodzi **przy każdej transakcji** i niesie **pełny stan świecy** od otwarcia
  (OHLCV, `n`) — wystarczy pamiętać ostatnią; po ponownym połączeniu jedna aktualizacja daje
  pełny stan trwającej świecy.
- **Na granicy świecy nie przychodzi nic.** Nowa świeca pojawia się dopiero z pierwszą
  transakcją: BTC po 0,5 s, `xyz:XYZ100` po 1,3 s, kFLOKI po 29 s, **TRB po 38 s**. Czekanie
  na nią opóźniałoby rzadkie rynki o dziesiątki sekund — dlatego **zamykamy zegarem**, 5 s po
  końcu świecy.
- **Ostatnia aktualizacja przed granicą = świeca z `candleSnapshot`** — sprawdzone dla świecy
  14:30 na wszystkich 4 rynkach (OHLC, wolumen i `n` identyczne). To jest podstawa zamykania
  zegarem.
- Po zerwaniu połączenia trwające świece są **porzucane** (zegar zamknąłby je z nieaktualnym
  stanem), a brakujące M5 dociąga REST.
- Po subskrypcji przychodzi `subscriptionResponse`, na `{"method":"ping"}` — `pong`. Ping co 50 s;
  brak jakiejkolwiek wiadomości przez 100 s = połączenie martwe, zrywane i nawiązywane od nowa
  (1 s, 2 s, 4 s… do 60 s).

### Budżet wagi

`RequestWeightBudget` — wiadro żetonów na 900/min (z limitu 1200/min/IP; reszta dla alertów
o filach i portfela, które budżetu nie liczą). Waga płacona w dwóch ratach: 20 przed zapytaniem,
1 za każde rozpoczęte 60 świec po odpowiedzi — liczenie z góry z zakresu zawyżałoby D1
kilkukrotnie (5000 dni zakresu, ~1100 świec w odpowiedzi).

## Plan

Każdy etap to osobny PR; do etapu 4 włącznie TV dalej wysyła alerty i nic się dla użytkownika
nie zmienia.

**Testy w każdym etapie** — to duża migracja, więc poprzeczka jest wyższa niż zwykle:

- konwencje z CLAUDE.md: fake'i zamiast mocków repozytoriów, bez `Mockito.verify`;
- każda granica (interwał, okno świec, wyrównanie D2/D3/W1, retencja) ma test po **obu**
  stronach, a kluczowe reguły przechodzą test mutacyjny: cofnij zmianę → test musi paść;
- klienci HTTP przez `MockRestServiceServer` (jak `HyperliquidFillSourceTest`), nowe tabele
  przez `@DataJpaTest` (jak `TradeFillPersistenceAdapterTest`), WebSocket przez nagrane ramki;
- konfiguracja z prawdziwych plików profili (`StrategyPropertiesTest`), bo prod nie startuje
  w testach;
- przed przełączeniem: tryb cienia na prodzie i porównanie z tym, co przychodzi z TV.

**Etap 0 — dane wejściowe** (blokuje tylko porównania, nie kod)
- skąd idzie `/divergence` i czy alert obejmuje drugi zakres Ciphera (15/-40);
- skrypt FVG (i `/price`, jeśli osobny);
- lista symboli z produ (zapytanie w [Otwarte pytania](#otwarte-pytania)) — do mapowania nazw.

**Etap 1 — interwały i strategia** — ✅ **zrobione 2026-11-28** (bez commita)
- `Timeframe`: `D2`, `D3`;
- `DoubleDivergenceScenario`: pojedyncza dywergencja od H8 w górę (H8 H12 D1 D2 D3 W1),
  podwójna M15–H4;
- `app.strategies` (prod i dev): `[M15, M30, H1, H2, H4, H8, H12, D1, D2, D3, W1]`; README.
- Testy: `DoubleDivergenceScenarioTest` (każdy interwał od H8 odpala sam, M15–H4 wymaga pary,
  pełny podział enuma przypięty, okno 35 świec na H4 = 140 h), `TimeframeTest` (kody D2/D3,
  rosnąca kolejność deklaracji), nowy `StrategyPropertiesTest` — wiąże `app` z prawdziwych
  `application-prod.yml` i `application-dev.yml`, bo profil prod nie startuje w żadnym teście.
  Przywrócenie starego podziału `{H12, D1}` wywala 2 testy — sprawdzone.
- Działa od razu z webhookami TV na H8 (teraz pojedyncza). D2/D3/W1 ożyją dopiero ze świecami
  z etapu 2 — **nie zakładaj alertów TV na wykresie 2D/3D**: `f_tf_pretty()` zwraca `"D1"` dla
  każdego dziennego interwału, więc taki alert trafiłby do D1.
- **Przed wdrożeniem na prod** sprawdź, czy kolumny `timeframe` nie mają CHECK z listą wartości
  (Hibernate 6 generuje takie dla `@Enumerated(STRING)`, jeśli tabele powstały z jego DDL-a).
  Prod ma `validate`, który CHECK-ów nie sprawdza, więc zapis `D2` wyłożyłby się dopiero przy
  pierwszej dywergencji:
  ```sql
  SELECT conrelid::regclass AS tabela, conname, pg_get_constraintdef(oid)
  FROM pg_constraint
  WHERE contype = 'c' AND pg_get_constraintdef(oid) LIKE '%''W1''%';
  ```
  Pusto — nic do zrobienia. Wiersze — każdy CHECK trzeba odtworzyć z `D2` i `D3`.

**Etap 2 — świece** — ✅ **zrobione 2026-11-28** (bez commita). Kształt: [Kształt w aplikacji](#kształt-w-aplikacji).
- REST `candleSnapshot` z budżetem wagi; WebSocket M5 z zamykaniem zegarem, pingiem i ponownym
  łączeniem; składanie M5 → M15…D1 i D1 → D2, D3, W1; niepełna świeca zastępowana natywną;
- `market_candle` + `sql/market_candle_schema.sql` (sprawdzony na Postgresie 15: Hibernate
  `validate` przechodzi, zapis/nadpisanie/usuwanie działają), retencja, rozgrzewka, restart z bazy,
  przestój > 17 dni (wyższe interwały natywnie);
- 43 rynki w `application-prod.yml` (`enabled: true`), 3 w dev (`enabled: false`).
- Testy (stan 591, było 481): `CandleAggregatorTest` (w tym **prawdziwa doba BTC** — H1 i D1
  złożone z 288 M5 = natywne z HL), `CandleBucketsTest`, `CandleStreamTrackerTest` (odtwarza
  **nagrane ramki**: świeca 14:30 oddana z wartościami równymi REST, TRB/kFLOKI zamknięte
  zegarem o 14:35:05), `CandleCollectionServiceTest` (giełda-atrapa z 5000 świec historii:
  pierwszy start, restart, przestój 20 dni, praca na żywo przez weekend do poniedziałkowej W1,
  dziury, awarie, retencja — wszystko porównane z natywnymi świecami atrapy liczonymi
  niezależnie od agregatora), `HyperliquidCandleSourceTest`, `RequestWeightBudgetTest`,
  `HyperliquidCandleStreamTest`, `CandleCollectionRunnerTest`, `MarketCandlePersistenceAdapterTest`
  (`@DataJpaTest`), `MarketDataPropertiesTest` (prawdziwe YAML), `MarketDataConfigTest`.
- Testy mutacyjne (reguła zepsuta → testy padają, sprawdzone): W1 od czwartku, każda złożona
  świeca „pełna”, zamykanie bez `grace`, brak wykrywania przestoju > 17 dni, brak porzucania
  świec po zerwaniu, wolumen `k*` bez przeliczenia.
- **Próba na żywo** (2026-11-28 14:59–15:05 UTC, jednorazowy test, potem usunięty): prawdziwy
  Hyperliquid, BTC, kFLOKI i `xyz:XYZ100`, cały łańcuch bez Springa i bazy. Rozgrzewka 3 rynków po
  300 świec: 5,5 s. **6 świec M5 zamkniętych na żywo zegarem = `candleSnapshot` co do OHLCV**, zero
  różnic. Wyszedł jeden błąd, którego atrapy nie złapały: wiadomość w drodze po zatrzymaniu
  trafiała do zamkniętego wątku (`RejectedExecutionException` w logu) — poprawione, z testami.
- Nic jeszcze nie emituje zdarzeń — tylko zbiera i zapisuje świece.
- **Wdrożenie na prod, w tej kolejności:**
  1. `sql/market_candle_schema.sql` — **przed** jarką. Encję widzi `validate` zawsze, także przy
     `enabled: false`, więc bez tabeli aplikacja nie wstanie.
  2. Jarka. Pierwszy start pobiera historię ~35–40 min (log: `Zbieranie swiec: rozgrzewka gotowa`),
     potem `Strumien swiec Hyperliquid polaczony, 40 rynkow`.
  3. Sprawdzenie: `SELECT timeframe, count(*) FROM market_candle GROUP BY 1 ORDER BY 1;` —
     wszystkie 12 interwałów, M5 rośnie o 40 co 5 minut.

**Etap 3 — dywergencje ze świec, w trybie cienia, z alertami HL obok TV** — ✅ **zrobione 2026-11-28** (bez commita)
- `domain/indicator`: `WaveTrendIndicator`, `EMA`, `SMA` przeniesione z `backtest/indicators`
  (bez logów diagnostycznych — 41 rynków × 11 interwałów to tysiące linii przy starcie) i nowy
  **`WavetrendDivergenceDetector`** — port 1:1 Wavetrend DZ (wt1, piwoty 5/1, poprzedni piwot
  2–100 świec, bez progów, tylko regularne). `WtDivergenceDetector` (Cipher B) zostaje w
  `backtest` z dopiskiem, że to nie jest źródło alertów.
- `DoubleDivergenceBacktest` liczy nowym portem; README poprawione.
- `CandleCollectionService` dostał `ClosedCandleListener`: po rozgrzewce rynku historia z bazy
  (300 świec na interwał, **bez emitowania** — restart niczego nie powtarza, także świec
  zamkniętych w czasie przestoju), potem każda zapisana świeca. Błąd słuchacza nie zatrzymuje
  zbierania.
- `ShadowDivergenceService`: WaveTrend + detektor na rynek i interwał (M15…W1), każda
  dywergencja do **`shadow_divergence`** (wt1 i ceny obu piwotów, świeca piwotu). **`hlc3` liczone
  bez obcinania** — `PriceCandleUtils.hlc3` ucina do 8 miejsc po przecinku, a PEPE za sztukę to
  ~0.000004: WaveTrend liczyłby śmieci.
- `ShadowDivergenceAlerts`: **druga instancja `DoubleDivergenceScenario`** na
  `ShadowDivergenceSignals` (widok `shadow_divergence` jako `DivergenceRepository`, nie bean) —
  ta sama reguła (para M15–H4, pojedyncza od H8), wysyłka przez `AlertDispatchService`, czyli **te
  same wyciszenia** (`scenarioName` bez zmian). Nie wysyła: poza `alert-timeframes` (domyślnie
  H1–W1, bez M15/M30 — TV nie miał tam alertów), gdy strategia jest wyłączona albo nie ma interwału
  w `app.strategies`, oraz dla świecy zamkniętej dawniej niż 15 min (uzupełnienie po przerwie).
- **Przedrostki źródła w wiadomościach:** `TV · …` dla wszystkiego z webhooków
  (`WebhookProcessingService.SOURCE_PREFIX`), `HL · …` dla alertów z Hyperliquid.
- Wyciszenie blokuje tylko wysyłkę: dywergencje zapisują się po obu stronach
  (`divergence_signal`, `shadow_divergence`), wyciszony alert zostawia `🔇 MUTED` w logu.
- `sql/shadow_divergence_schema.sql` (unikalność rynek+interwał+kierunek+świeca) i
  `sql/shadow_divergence_compare.sql` (podsumowanie per interwał i lista wiersz po wierszu: ZGODNE,
  ZGODNE_1_SWIECA, TYLKO_TV, TYLKO_HL) — oba sprawdzone na Postgresie 15, schemat też przez
  Hibernate `validate`.
- Testy (637 w raportach): `WavetrendDivergenceDetectorTest` (**80/80 alertów TV co do świecy** na
  danych z `HYPERLIQUID:`, jedyna nadwyżka to zgubiony webhook XYZ100 H4 24.10), syntetyczne
  granice; `ShadowDivergenceServiceTest` (seria XYZ100 H1 = 30 alertów TV, rozgrzewka cicha, ceny
  rzędu 10⁻⁹ dają to samo), `ShadowDivergenceAlertsTest` (para/pojedyncza, okno 35 świec, kierunek,
  interwały, wyłączona strategia, stara świeca, wyciszenie całej pary i interwału, D2/D3/W1),
  `ShadowDivergenceSignalsTest`, `ShadowDivergencePersistenceAdapterTest` (`@DataJpaTest`),
  słuchacz w `CandleCollectionServiceTest`, `MarketDataConfigTest` (jeden `DivergenceRepository`,
  jedna strategia o tej nazwie w kontekście).
- Testy mutacyjne (reguła zepsuta → testy padają, wszystkie 10 sprawdzone): wt2 zamiast wt1,
  potwierdzenie 2 świecami, brak granicy 100 świec, bycza bez warunku ceny, `hlc3` obcięte do 8
  miejsc, alerty ze starych świec, brak `HL ·`, alert mimo wyłączonej strategii, rozgrzewka
  emitująca świece, brak `TV ·`.
- **Wdrożenie na prod, w tej kolejności:**
  1. `sql/shadow_divergence_schema.sql` — **przed** jarką (`validate`, encja skanowana zawsze).
  2. Jarka. Restart z bazą świec z etapu 2 trwa chwilę; w logu `Alerty HL wlaczone na [...]`.
  3. Na Telegramie od razu: `TV · …` jak dotąd i `HL · …` obok. Dobry znak — pary o tej samej
     treści po przedrostku, kilka-kilkanaście sekund od siebie.
  4. Po kilku dniach `sql/shadow_divergence_compare.sql`; oczekiwane ~92% zgodnych na `CRYPTO:`,
     ~100% na `XYZ100USDC.P`/`ANTUSDC.P`/`SPCXUSDC.P`. `GOLD` i `005930` pomijać.
- Czego nie robi: nie zasila strategii TV, nie liczy momentum/ceny/FVG (etap 4), nic nie wyłącza.

**Etap 4 — momentum, cena i FVG ze świec + przełączniki źródła** — ✅ **zrobione 2026-11-28** (bez commita)

Uproszczenie względem pierwotnego planu (decyzja 2026-11-28): **bez równoległego łańcucha cienia dla
Grindera**. Sygnały ze świec wchodzą **tymi samymi drzwiami co webhooki**, a o źródle decyduje
przełącznik — sprawdzenie zgodności zrobione wstecz na eksportach (momentum 98%, bias 47/49,
FVG 82–91%, dywergencje 100% na tych samych danych).

- `WebhookProcessingService`: obok `handle*` (webhooki, bez zmian dla wywołujących) metody
  `record*(…, SignalSource)`; **każdy alert strategii dostaje przedrostek źródła zdarzenia, które go
  wywołało** — `TV · ` albo `HL · ` (`SignalSource.label`).
- `CandleSignalService` (`ClosedCandleListener`): cena z każdej zamkniętej M5 (czasy w cyklu życia
  stref = zamknięcie świecy), FVG wg skryptu LuxAlgo na H1/H4/D1 (W1 tylko z flagą), momentum na
  H1/H4 (szczyt/dołek **z prawdziwą ceną zamknięcia**, z TV było 0 — trafia do `entryPrice` alertu
  Grindera, nie do treści wiadomości) i D1/W1 (bias).
- `FvgDetector` przeniesiony do `domain/indicator`, **z warunkiem `close[1]`** ze skryptu (zmienia
  też backtest Grindera, ~0,5% stref).
- `LiveDivergences`: przy `divergences: HL` dywergencje ze świec idą do `divergence_signal` przez
  `recordDivergence` (alerty cienia wtedy wyłączone, żeby nic nie przyszło dwa razy); świeca starsza
  niż 15 min zostaje tylko w `shadow_divergence`.
- `TradingViewWebhookController`: typ przełączony na HL — webhook przyjęty (202) i ignorowany.
- `SignalSourceConfig`: `HL` bez `market-data.hyperliquid.enabled` wywraca start.
- `CompositeClosedCandleListener`: dywergencje i momentum/cena/FVG dostają świece niezależnie.
- Testy (669 w raportach): `CandleSignalServiceTest` (prawdziwy `WebhookProcessingService` na
  fake'ach), `FvgDetectorTest`, `LiveDivergencesTest`, `CompositeClosedCandleListenerTest`,
  `SignalSourceConfigTest`, przełączniki w `TradingViewWebhookControllerTest`, `record*` w testach
  `WebhookProcessingService*`, konfiguracje w `MarketDataConfigTest`. Testy mutacyjne — 11 reguł,
  każda złapana: `close[1]`, W1 bez flagi, cena 0, czas z zegara, źródło TV na sygnałach ze świec,
  każdy alert jako TV, webhook nieignorowany, pomieszane przełączniki, HL bez świec, spóźniona
  dywergencja, błąd jednego słuchacza zatrzymujący drugiego.
- Skrypty porównania: `scripts/tv_momentum_compare.py`, `scripts/tv_fvg_bias_compare.py`.
- Wdrożenie: **bez nowych tabel** — wystarczy jarka; domyślnie oba przełączniki `TV`, więc po
  wdrożeniu nic się nie zmienia poza przedrostkiem `TV · ` na alertach Grindera.

**Etap 5 — przełączenie** (konfiguracja, bez kodu)

```yaml
# config/application-prod.yml albo application-prod.yml
market-data:
  signals:
    divergences: HL          # krok 1
    momentum-price-fvg: HL   # krok 2
    w1-fvg: false            # osobna decyzja: true = GRINDER_POSITION_W1_H4 dostaje strefy W1
```

1. `divergences: HL` — dywergencje mają już za sobą cień na żywo (porównanie
   `sql/shadow_divergence_compare.sql`). Od teraz wszystkie alerty dywergencji mają `HL ·`, a `TV ·`
   przestają przychodzić (webhook ignorowany).
2. `momentum-price-fvg: HL` — po kilku dniach. Alerty Grindera dostają `HL ·`.
3. Tydzień obserwacji, potem usunięcie alertów na TV i anulowanie subskrypcji.
4. Powrót w każdej chwili: z powrotem `TV` (alerty na TV muszą jeszcze istnieć).
5. Przy okazji: backtesty czytają `market_candle` zamiast CSV z TV (do napisania loader).

**Później**: czyszczenie starych danych — punkt *Data Retention* w README.

## Otwarte pytania

- ✅ ~~Skąd idzie `/divergence`~~ — z ulepszonej wersji „Wavetrend in Dynamic Zones”, której
  zmian nie znamy. Rozwiązanie: oba algorytmy w cieniu, dane rozstrzygną.
- ✅ ~~Nazwy symboli~~ — lista tickerów TV od użytkownika, patrz
  [Nazwy rynków](#nazwy-rynków-tradingview--hyperliquid), potwierdzone eksportem z 2026-11-28.
- ✅ **Eksport `divergence_signal` z produ** — zrobiony 2026-11-28 (DBeaver, zapytania w
  `config/data/eksport-z-produ.txt`), wynik w [Porównanie z historycznymi alertami](#porównanie-z-historycznymi-alertami-tv).
  Wersja dla `psql`:
  ```sql
  \copy (select symbol, timeframe, direction, detected_at from divergence_signal
         where detected_at > now() - interval '60 days' order by detected_at)
         to 'C:/tmp/divergence_signal.csv' with csv header
  ```
- **Źródło Pine skryptu FVG** (i `/price`, jeśli to ten sam) — bez niego nie wiadomo, czy
  `FvgDetector` ma te same warunki (np. minimalna wielkość strefy, knoty vs korpusy). Potrzebne
  dopiero w etapie 4.
- **Backtesty czytają CSV eksportowane z TV** (`data/`, `HistoricalCandleLoader`). Eksport
  danych z wykresu jest na TV raczej funkcją płatną (niezweryfikowane) — po rezygnacji źródłem
  będzie `market_candle` (patrz [Zapis świec w bazie](#zapis-świec-w-bazie)); do napisania
  loader czytający z bazy.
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
