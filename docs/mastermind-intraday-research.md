# Intraday mean reversion wg masterminda — osobny projekt badawczy

Założone 2026-12-12. **Osobna strategia obok akumulacji momentum** (`docs/momentum-accumulation-research.md`),
której ten projekt nie zmienia: ani reguł, ani wersji na sucho, ani jej kodu. Status: **przed startem** — zebrane
notatki i potrzebne dane.

## Zasady wydzielenia

- Kod badań w osobnym pakiecie (`pl.tradeengine.backtest.meanreversion`, gdy powstanie), własne skrypty i wyniki
  w `output/mean_reversion_*`. Wspólne mogą być tylko narzędzia ogólne (wczytywanie świec, resampler).
- **Interwały, których aplikacja nie zna (M10, M20, H3, MN), tylko w kodzie badań** — własny resampler po czasie
  trwania / miesiącu kalendarzowym. Nie dodawać ich do `Timeframe`: nowa wartość wymaga migracji CHECK-ów na prodzie
  (`CLAUDE.md`), a na razie to tylko badanie.
- Własne karty na tablicy (tag `mastermind`), własne miary; porównania z akumulacją tylko jako punkt odniesienia.

## Notatki ze strony

Źródło: https://mastermindzx.pl/ (zakładka Algotrading — cz. 3 „Parametryzacja cz. 1”, cz. 4 „Parametryzacja
cz. 2 – adaptacja modelu do zmiennych warunków rynkowych”, backtesty 2025/2026, budowa pozycji bazowej, „Mechanika
rynku, patterny”). Własnymi słowami, z notatek dostarczonych przez użytkownika 2026-12-12.

**Parametryzacja (cz. 4):**
- okno = jeden miesiąc (jego model przepływu kapitału); to, co działa w jednym miesiącu, nie musi w kolejnym;
- start z parametrów 3 poprzednich dni (od 28./29. dnia poprzedniego miesiąca) — w wieloletnich testach starego EA
  na TMA porównywał 1, 2, 3, 5, 7, 13, 21, 34 i 51 dni; 3 dni wygrywały najczęściej;
- codziennie dokłada dzień; dla każdego dnia szuka optymalnych ustawień na M10, M15, M20, M30 i uśrednia je
  statystycznie; pod koniec miesiąca parametryzacja obejmuje cały miesiąc;
- każdy dzień to osobny test na nowych danych — w praktyce walk-forward;
- zastrzeżenia: backtest to „pieśń przeszłości”, najlepsze ustawienia znane dopiero po fakcie; to tylko najbardziej
  intuicyjna z tysięcy metod; proste, surowe rozwiązania działają lepiej niż przekombinowane.

**Inne podstrony:**
- backtesty 2025/26: „skrupulatne wyszukiwanie dziennych ustawień”; w miesiącach z najlepszymi stałymi ustawieniami
  zysk budował się głównie w drugiej połowie miesiąca (na początku uśrednienie ma mało danych);
- budowa pozycji bazowej: parametryzacja szuka najlepszych dziennych zasięgów na M10–M30; same ustawienia wskaźnika
  są nieistotne, liczy się ich parametryzacja;
- cz. 3: optymalizacja w testerze MT5 przez zmienne input; cel to „obszar stabilności”, nie dopasowanie do historii.

**Interwały i ich role (11, od M5 do MN):**

| Interwał | Rola |
| --- | --- |
| M10, M15, M20, M30 | główne interwały algorytmu, na każdym parametryzacja; najlepszy zmienia się z miesiąca na miesiąc (najczęściej M10, M15, M30). Przykład z czerwca 2026: M15, Bollinger 3,2 / 41, SL 1,7% |
| H1 | bazowy przy grze ręcznej: pozycja bazowa, stochastic 14,3,3 jako filtr dokładek; H1 i niżej to „matematyczne punkty odniesienia” |
| H4 | faza rynku (trend / konsolidacja); w „markowaniu” kampanie podażowe, układy świec 1/3 i 3/1 |
| D1 | kontekst i kierunek, bez sygnałów wejścia; stochastic D1 jako sygnał nadrzędny; tu dobiera ryzyko i wielkość pozycji |
| W1 | otwarcie tygodnia, „Fake Monday”, timing D1/W1, potwierdzenie zmiany trendu |
| M5 | tylko do „markowania” H1 przez pierwszą świecę nowej godziny; w algorytmie pomijany — szum, w 8 latach bez przewagi |
| H3 | smart money prowadzi kampanie popytowe na niestandardowych interwałach, np. H3 |
| MN | z W1: szerszy obraz zakończenia trendu spadkowego |

Jego skrót: M10–H1 = dzienne setupy, H4 = faza rynku, D1 = gdzie jesteśmy, W1 i MN = szerszy obraz.

## Co chcemy sprawdzić

1. **Odtworzyć jego podstawę:** mean reversion na Bollingerze (np. 3,2 / 41) z SL w %, na M10 / M15 / M20 / M30,
   z prowizjami; najpierw stałe ustawienia, potem parametryzacja.
2. **Parametryzacja wg niego:** okno miesięczne, start z 3 dni, codziennie +1 dzień, uśrednianie ustawień
   z M10–M30, walk-forward dzień po dniu.
3. **Wariant użytkownika: stałe 30 dni wstecz, przeliczane codziennie** (bez „zimnego startu” na początku miesiąca),
   oraz 7 / 14 / 60 dni — czy 30 to płaskowyż. Miary: wynik na nowych danych, stabilność parametrów z dnia na dzień,
   **pierwsza vs druga połowa miesiąca** (czy jego obserwacja się powtarza i czy okno kroczące ją usuwa).
3a. **Siatka długości okna w dynamicznym backtestingu** (prośba użytkownika): ile dni wstecz brać do parametryzacji
   i jak to wypada w liczbach. Długości: jego lista **1, 2, 3, 5, 7, 13, 21, 34, 51** dni plus **30 i 60**; każda
   w dwóch odmianach — **kroczące** (zawsze N dni wstecz) i **jak u niego** (start z N dni, okno rośnie do końca
   miesiąca, reset co miesiąc). Dla każdej: parametry z okna → następny dzień, walk-forward przez cały zakres.
   Tabela wynikowa: zysk / profit factor / obsunięcie na nowych danych, liczba transakcji, stabilność parametrów,
   pierwsza vs druga połowa miesiąca, porównanie ze stałymi ustawieniami. Szukamy płaskowyżu długości, nie jednej
   najlepszej wartości — i sprawdzamy, czy jego „3 dni” wygrywają też u nas.
4. **Filtry z wyższych interwałów wg jego ról:** stochastic 14,3,3 H1 (dokładki), faza rynku H4, stochastic D1 jako
   sygnał nadrzędny, W1 / MN jako szerszy obraz; H3.
5. **Teza o M5:** u niego szum w mean reversion; w akumulacji momentum M5 jako wejście dawał przewagę (inna
   strategia, inny horyzont) — sprawdzić M5 także tutaj, dla porządku.
6. Ocena jak u nas: kontrola losowa, walk-forward, obszar stabilności (płaskowyż), koszty transakcyjne.

## Dane

Zakres badań: **2022-07 → 2025-10** (cała ostatnia hossa z marginesem), źródło CRYPTO:BTCUSD z TradingView jak
w akumulacji; Binance BTCUSDT M5 (2017-08 → 2026-11, w `data/binance/`) jako drugie źródło i do dłuższej historii.

Stan po dostawie z 2026-12-12 (`data/1212/`, sklejone `scripts/data/tv_candles.py`):

| Co | Plik | Zakres | Sprawdzenie |
| --- | --- | --- | --- |
| CRYPTO:BTCUSD M5 | `data/btc_m5.csv` | **2022-04-28 → 2026-12-12**, bez dziur (koniec doklejony tego samego dnia, zakładka 15 660 świec identyczna) | 3 nowe kawałki bez dziur; zakładki (361, 222, 16 128 świec) identyczne z istniejącym plikiem |
| M10, M20, H3 | składane z M5 | jak M5 | identyczne z eksportami TradingView: M10 20 160, M20 21 240, H3 9 937 świec, 0 różnic |
| M15, M30, H1, H4, W1, MN | składane z M5 | jak M5 | M15 / H1 / H4 sprawdzone wcześniej przy akumulacji |
| CRYPTO:BTCUSD D1 | `data/btc_d1.csv` | **2018-09-06 → 2026-12-11** | z M5 identyczne z eksportem na 1 667 wspólnych dniach |

Zakres badań 2022-07 → 2025-10 jest pokryty w całości, z marginesem (M5 od 2022-04-28, D1 od 2018). Poprzedni
`btc_m5.csv` (od 2022-08-29) leży jako `data/btc_m5.before-20261212.csv`; wyniki akumulacji za 2023–26 po
sklejeniu identyczne (siatka przeliczona ponownie: te same liczby).

## Status

- [x] dane (powyżej) — 2026-12-12
- [ ] resampler badawczy M10 / M20 / H3 / MN + kontrola zgodności z eksportami TradingView
- [ ] punkt 1 (stałe ustawienia) — pierwszy wynik
