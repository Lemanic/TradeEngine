# Zadanie: backtest mean reversion wg mastermindzx.pl — uzupełnienie do docs/mastermind-intraday-research.md

Przeczytaj najpierw `docs/mastermind-intraday-research.md` (zasady wydzielenia, notatki, plan, dane) — ten plik
go nie zastępuje, tylko dopisuje **reguły strategii i liczby ze strony, których tam brakuje**, oraz ustala pierwszy
krok. Wszystko w pakiecie `pl.tradeengine.backtest.meanreversion`, wyniki w `output/mean_reversion_*`.
Na koniec dopisz najważniejsze z tego pliku do `docs/mastermind-intraday-research.md` (sekcja „Reguły strategii”).

## 1. Czego nie ma w kodzie (stan na 2026-12-12)

- Brak wskaźników: Bollinger Bands, TMA z pasmami ATR, ATR, Stochastic. W `backtest/indicators` jest tylko
  `WtDivergenceDetector`.
- `backtest/accumulation/CandleResampler` resampluje tylko do wartości `Timeframe` (`target.getDuration()`).
  M10 / M20 / H3 / MN → własny resampler badawczy po `Duration` / miesiącu kalendarzowym (jak w docs, bez zmian
  w `Timeframe`).
- Dane: `data/binance/btcusdt_m5.csv` (2017-08 → 2026-11) to **to samo źródło co u niego (BTCUSDT)** — używaj go
  do odtwarzania jego wyników; CRYPTO:BTCUSD z TradingView zostaje głównym zakresem badań jak w docs.

## 2. Reguły strategii (budowa pozycji bazowej, sekwencyjność, dokładki)

Wskaźnik pasmowy: TMA z pasmami ATR (jego backtesty), Bollinger (jego EA), Nadaraya–Watson (wspomniany).
**Uwaga na repaint:** TMA „centered” przerysowuje się. Liczyć wyłącznie wersję przyczynową (tylko dane do bieżącej
świecy), inaczej backtest jest bezwartościowy. Napisz test, który to sprawdza (wynik na świecy t nie zmienia się
po dopisaniu świec t+1…).

**Wejście SHORT (LONG lustrzanie, dolne pasmo):**
1. Cena dociera do górnego pasma.
2. Czekamy na zamknięcie świecy na wybranym interwale.
3. Pierwsza świeca „reakcyjna” w dół z otwarcia nowego interwału → SHORT x1.
   Niejednoznaczne — zaimplementuj dwa warianty i porównaj:
   (a) wejście na otwarciu następnej świecy po zamknięciu przy/za pasmem,
   (b) wejście po zamknięciu następnej świecy, jeśli zamknęła się w kierunku reakcji.

**Wyjście:**
- TP = przeciwne pasmo. Jeśli jesteśmy LONG, górne pasmo zamyka LONG i jednocześnie jest miejscem wejścia SHORT
  (sekwencja L → TP → S → TP → L…).
- SL procentowy od ceny wejścia (bazowo 2%, w optymalizacji 1–2%). **Bez trailing stopu i bez break even** — jego
  testy wypadały z nimi gorzej.
- Kolejność SL/TP wewnątrz świecy rozstrzygaj na M5 (odpowiednik jego „1 Minute OHLC” w MT5). Jeśli w jednej
  świecy M5 są oba poziomy, zakładaj gorszy przypadek (SL) i policz, ile takich przypadków było.

**Wielkość pozycji:** x1 = dźwignia całościowa 1 (1% ruchu ceny = 1% kapitału). Jego limit: nie przekroczyć x2
i 3% ryzyka na kapitale po zbudowaniu pozycji; w propie wszystko dzielone przez 2.

**Sekwencyjność (kluczowy element, nie pomijać):**
- Pełny SL → kolejne pozycje x0.1 (w backtestach i EA schodzi do x0.01 — parametr, testuj oba).
- Pozycje zmniejszone to „zwiadowcy”; **pierwsza zyskowna transakcja przywraca x1**.
- Jego porównanie z jednego miesiąca: z sekwencyjnością +39,04%, bez niej +18,14%. Zrób to samo porównanie.

**Dokładka (cz. 5 EA):** po otwarciu pozycji bazowej, jeśli pierwsza zamknięta świeca potwierdza kierunek → +x1,
SL dokładki 1%. **Zablokowana w trybie zmniejszonym** (po SL), dopóki nie wróci seria zyskowna.

**Filtr stochastic (cz. 6 EA):** dodatkowe wejście/dokładka, gdy K przecina D od dołu w strefie < 20 (LONG) lub
od góry w strefie > 80 (SHORT). Poziomy 80/20 stałe. Również zablokowany po SL. Na H1 w grze ręcznej: 14,3,3.

## 3. Zakresy parametrów (dokładnie z jego stron)

**Bollinger (cz. 3 EA, test podstawowy):** period 1–50 krok 1; deviation 0.1–5.0 krok 0.1; SL 1.0–2.0% krok 0.1
→ 50 × 50 × 11 = 27 500 kombinacji na interwał; interwały M10, M15, M20, M30.
Jego wynik dla czerwca 2026: M15, deviation 3.2 / period 41 / SL 1.7%.

**TMA (backtesty 2025/26, brute force M10–H1, BTCUSDT, x1):** w jego miesięcznych optimach
ATR_Multiplier 1.0–3.0 (krok 0.1), ATR_Period 100–290 (krok 10), SL 1.0–1.9%. Użyj zakresu
ATR_Multiplier 1.0–3.0 / 0.1, ATR_Period 50–300 / 10, SL 1.0–2.0 / 0.1.

**Stochastic:** K 1–30, D 1–30 (krok 1). Parametryzuj **sekwencyjnie**: najpierw pasma, potem stochastic na
znalezionych pasmach — nie w jednym przeplocie (eksplozja kombinacji).

**Pułapka, którą sam opisuje:** przy szerokich ustawieniach najlepszy wynik może dać jedna transakcja (wskaźnik
poza rynkiem 99,9% czasu). Wymagaj minimalnej liczby transakcji na okno (np. ≥ 20 / miesiąc, parametr) i raportuj
czas w rynku.

## 4. Krok 1 — kalibracja silnika na jego liczbach (zanim cokolwiek optymalizujemy)

Jego miesięczne wyniki to **ustawienia najlepsze po fakcie (in-sample)** — sam przyznaje, że to dopasowanie do
historii. Nie służą do oceny strategii, ale świetnie nadają się do sprawdzenia, czy nasz silnik liczy to samo.
Odtwórz na Binance BTCUSDT, TMA, x1, z sekwencyjnością, i porównaj wynik / liczbę transakcji / % zyskownych / DD:

| Miesiąc | TF | ATR_Mult | ATR_Period | SL | Wynik | Transakcje | Zyskowne | DD equity |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 2026-03 | M10 | 1.6 | 210 | 1.1% | +39,78% | 160 | 60,00% | 4,32% |
| 2026-06 | M10 | 2.4 | 110 | 1.8% | +19,65% | 68 | 64,71% | 7,83% |
| 2026-09 | M15 | 1.0 | 100 | 1.4% | +17,41% | 200 | 66,00% | 3,70% |
| 2025-07 | M30 | 1.7 | 210 | 1.1% | +35,93% | 54 | 66,67% | 3,36% |
| 2025-03 | H1 | 1.4 | 240 | 1.6% | +33,43% | 38 | 50,00% | 6,56% |

Pełna tabela 2025-01 → 2026-11 na https://mastermindzx.pl/backtesting2025.html. Dokładnej zgodności nie będzie
(inna formuła TMA, prowizje MT5, wariant wejścia) — celem jest ten sam rząd wielkości i liczba transakcji.
Rozbieżności opisz; pomogą wybrać wariant wejścia (a)/(b) i formułę TMA.

## 5. Krok 2 — parametryzacja wg niego vs okno kroczące (punkty 2–3 z docs)

„Uśrednianie najlepszych ustawień” jest u niego niedookreślone. Zaimplementuj dwa sposoby i porównaj:
- **A (zalecany):** w oknie (np. 3 dni → cały miesiąc) wybierz kombinację z najlepszym łącznym/średnim wynikiem
  na wszystkich dniach okna (z min. liczbą transakcji). Odporne na wyskoki pojedynczego dnia.
- **B (dosłownie):** dla każdego dnia znajdź optimum, potem weź medianę wartości parametrów z dni okna.
Interwał też jest wybierany (M10 / M15 / M20 / M30) — tym samym kryterium.
Każdy dzień handlowany ustawieniami wybranymi **wyłącznie** z danych przed tym dniem. Miary jak w docs pkt 3
oraz: stabilność wybranych parametrów z dnia na dzień, odległość wyniku walk-forward od in-sample.

## 6. Na później (osobne karty)

- Strategia timingowa D1/W1 (https://mastermindzx.pl/timing.html): dla każdego dnia tygodnia 4 warianty —
  kontra / kontynuacja względem poprzedniej W1 (poniedziałek) lub D1 (wt–pt), tylko LONG, tylko SHORT; ruch
  open→close D1 w UTC; potem przeplot SL 1–3% / 0.1 × dźwignia x1–x3 / 0.1, ocena wynik / maks. DD / zysk do ryzyka.
  Sam ostrzega, że wybór wariantów z jednego roku to dopasowanie — testuj w oknach kroczących od 2017 (Binance D1).
- Zasady propowe z cz. 8 EA (dzienny limit straty → wyłączenie i x0.01, zamykanie przed weekendem) — tylko jeśli
  będziemy symulować konto Breakout.

Przypomnienie: TradeEngine tylko generuje alerty. To jest badanie; żadnych zmian w strategiach produkcyjnych,
`Timeframe` ani w akumulacji momentum.
