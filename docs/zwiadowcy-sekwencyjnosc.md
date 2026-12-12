# Zwiadowcy (sekwencyjność) wg mastermindzx.pl: reguły, odpowiedzi i plan backtestu

Uzupełnienie do `docs/mastermind-backtest-brief.md` i `docs/mastermind-intraday-research.md`.
Źródła (przeczytane 2026-12-12): zakładki „Stop loss, sekwencyjność”, „Budowa pozycji bazowej”, „Prowadzenie
pozycji, filtry”, „Algotrading” (sekcja „Sekwencyjność”, cz. 2, cz. 5, cz. 6), „Backtesty 2025/2026”, „Mindset”
oraz kod `img/Bollinger_Bands_EA.mq5`. Cytaty skrócone, reszta własnymi słowami.

## 0. Uwaga: „zwiadowca” ma na stronie dwa znaczenia

1. **Zwiadowcze pozycje** (zakładka „Stop loss, sekwencyjność”): zmniejszone pozycje po pełnym SL.
   **Tego dotyczy ten plik.**
2. **„Patent na zwiadowcę”** (zakładka „Mechanika rynku, patterny”): to świeca, czyli krótki impuls wychodzący poza
   lokalny zakres, który testuje płynność. Służy do obserwacji przejścia rynku z konsolidacji do trendu. To wzorzec
   cenowy, a nie zarządzanie wielkością pozycji. Nie mieszać tych dwóch pojęć (może być osobną kartą).

## 1. Co dokładnie mówi strona

- Strategia jest kontrariańska. Okresy akumulacji i dystrybucji (konsolidacja) to dla niej „efektywność rynku”,
  okresy trendowe to „nieefektywność”. Potrzebny jest więc filtr, który w silnych trendach ogranicza albo wyłącza
  ekspozycję. **Tym filtrem jest sekwencyjność, a nie wskaźnik trendu.**
- Przykładowa sekwencja z jego testów:
  `Long x1 > TP > Short x1 > TP > Long x1 > TP > Short x1 > SL > Short x0.1 > SL > Short x0.1 > SL > Short x0.1 > TP
  > Long x1 > TP > Short x1 > TP > Long x1 > SL > Long x0.1 > SL > Long x0.1 > SL`
- Setupy gra do pierwszego **pełnego** SL. Nie skraca cyklu subiektywnie, bo konsolidacja może trwać dłużej niż
  cierpliwość tradera.
- Pierwszy pełny SL zmniejsza pozycję do x0,1. Kolejne setupy są „zwiadowcze”: ich zadaniem jest potwierdzić, że
  strategia znowu weszła w okres efektywności rynku.
- Pierwsza zyskowna transakcja przywraca x1.
- Pełny SL to taki, który „realizuje się poza statystycznymi zasięgami ATR”. Wprost wyłączone są SL z dokładek
  i z częściowego redukowania pozycji („Pomijając … stop loss wynikający z częściowego redukowania pozycji”).
  Po SL dokładki nie ponawia technik dokładania, a 2% SL pozycji bazowej zostaje buforem.
- Sekcja Algotrading: algorytmy skuteczne w konsolidacji oddają kapitał w trendach. Krzywa kapitału pokazuje
  sekwencyjność faz, czyli okresy wzrostu przeplatane obsunięciami „o charakterze strukturalnym”. Stąd redukcja
  ryzyka po pierwszej stracie i dokładanie po pierwszym potwierdzeniu, że algorytm „wstrzelił się” w strukturę
  rynku. Sam nazywa to podejściem **odwrotnym do martingale**.
- Backtesty: słabością są silne trendy, i to nie zawsze widoczne na wykresie, tylko „skrupulatna kampania wykupu
  lub sprzedaży”. Setup nie daje wtedy dynamiki w zakresach ATR i cena wraca do SL. Sekwencyjne zmniejszanie do
  x0,01 „skutecznie wyłącza kapitał z gry”, co widać jako płaskie odcinki krzywej kapitału.
- Jedno porównanie z jednego miesiąca: z sekwencyjnością +39,04%, ze „sztywnymi regułami R/R” +18,14%.
  Sam dodaje, że w innych miesiącach wynik może być stratą. **To jedna próbka in-sample, nie dowód.**
- Cz. 5 i 6 EA: po stracie lub SL głównego sygnału lewar spada do minimum, a dokładki (`add`, stochastic) są
  zablokowane, aż wróci seria zyskowna. Zasada brzmi: „Strata powoduje redukcję ryzyka, a nie próbę jego odrabiania”.
- Prop (cz. 8): po przekroczeniu dziennego limitu straty lewar spada do x0,01 i auto-handel się wyłącza.
  To osobny mechanizm, nie sekwencyjność.

## 2. Odpowiedzi na pytania

| Pytanie | Strona (opis) | Kod EA | Do testu |
| --- | --- | --- | --- |
| Co to „pierwsza zyskowna”? | „pierwsza zyskowna transakcja”, w praktyce TP na przeciwnym paśmie | każde zamknięcie z wynikiem (zysk + swap + prowizja) **≥ 0**, czyli także zero i odwrócenie z małym plusem | warianty: ≥ 0 / > koszty / dojście do TP |
| x0,1 → x0,01 stopniowo? | nie; w przykładzie wszystkie zwiadowcze to x0,1 | **od razu** do stałej 0,01 (`leverage_loss`) | rozmiar zwiadowcy: 0,1 / 0,01 / 0 (tylko wirtualnie) |
| Ten sam SL i TP? | tak, to te same setupy, inna jest tylko wielkość | tak, ten sam `stoplos`; odwrócenie otwiera nową pozycję z bieżącym lewarem | jak w kodzie |
| Powrót od razu do x1? | tak, „powrót do bazowego poziomu ekspozycji ×1” | tak, do `leverage_profit` (domyślnie 1; przyciski pozwalają ręcznie 0,5 / 0,25) | od razu x1 oraz stopniowo 0,25 → 0,5 → 1 jako wariant |
| Co uruchamia tryb zwiadowców? | **pełny SL** pozycji bazowej (bez SL dokładek) | **każde zamknięcie ze stratą**, także odwrócenie na minusie | oba warianty |
| Dłuższe interwały? | tylko intraday M10–H1 (backtesty, EA). Badanie D1/W1 ma siatkę SL × dźwignia, bez sekwencyjności | — | brak danych: trzeba zbadać |
| Dlaczego działa? | zob. pkt 3 | — | zob. pkt 4 |

## 3. Dlaczego to działa w jego ujęciu (najważniejsze dla przeniesienia na akumulację)

Tak, chodzi o zmianę reżimu, ale w konkretnym sensie:

1. Strategia ma przewagę tylko w jednym reżimie (konsolidacja, mean reversion), a w drugim (trend, kampania
   wykupu lub sprzedaży) traci.
2. Reżimy trwają, więc wyniki transakcji **grupują się w serie**: wygrane przychodzą seriami, straty też.
3. Pełny SL poza zasięgami ATR to najtańszy dostępny sygnał, że reżim mógł się zmienić. Nie trzeba wskaźnika
   trendu, wystarczy własna krzywa kapitału.
4. Zwiadowcy z małą wielkością płacą niewiele za sprawdzenie, czy reżim wrócił. Pierwsza wygrana to potwierdzenie
   i powrót do pełnej wielkości.

Formalnie to **equity curve trading** albo anty-martingale z pamięcią jednej transakcji. Działa **wtedy i tylko
wtedy**, gdy wyniki kolejnych transakcji są dodatnio skorelowane (P(strata | poprzednia strata) >
P(strata | poprzednia wygrana)). Jeśli transakcje są niezależne, zwiadowcy tylko zmniejszają ekspozycję: obniżają
DD i wynik mniej więcej proporcjonalnie, bez prawdziwej przewagi. Jego +39% vs +18% z jednego miesiąca tego nie
rozstrzyga.

**Wniosek dla akumulacji:** przenosić tylko wtedy, gdy w naszych transakcjach long straty grupują się
w spadkach, które się nie odwracają. To jest dokładnie obserwacja z wykresu: zakupy przychodzą seriami w jednym
spadku. Trzeba to zmierzyć, zanim zbudujemy mechanizm (pkt 4, krok 1).

## 4. Plan backtestu

Kod: pakiet `pl.tradeengine.backtest.meanreversion` dla jego strategii. Dla akumulacji osobny dekorator
wielkości pozycji w jej pakiecie, **bez zmiany reguł akumulacji**: nakładka włączana flagą, domyślnie wyłączona.
Wyniki w `output/scouts_*`.

### Krok 1: czy straty się grupują (najpierw diagnoza, potem mechanizm)

Na istniejących listach transakcji (mean reversion wg niego oraz akumulacja, wariant z biasem H1):
- P(strata | poprzednia strata) vs P(strata | poprzednia wygrana) vs P(strata), z przedziałem ufności;
- test serii (Wald–Wolfowitz) na sekwencji wygrana/strata;
- to samo dla „strata po 2 stratach z rzędu”;
- rozkład długości serii strat vs to, czego oczekiwalibyśmy przy niezależnych transakcjach (permutacja kolejności
  transakcji, ≥ 1000 razy).

Brak istotnego grupowania → raport i stop: zwiadowcy nie dadzą przewagi, najwyżej mniejszą ekspozycję.

### Krok 2: maszyna stanów (wspólna dla obu strategii)

Stany `NORMAL` (wielkość x1) i `SCOUT` (wielkość `scoutSize`). Parametry:
- `trigger`: `FULL_SL` (tylko SL pozycji bazowej) | `ANY_LOSS` (jak w EA: każde zamknięcie < 0);
- `scoutSize`: 0,1 | 0,01 | 0 (zwiadowca tylko wirtualny: liczymy jego wynik, nie ryzykujemy kapitału);
- `exitRule`: `PNL_GE_ZERO` (jak w EA) | `PNL_GT_COSTS` | `TP_HIT`;
- `recovery`: `IMMEDIATE` (x1) | `STEPPED` (0,25 → 0,5 → 1 po kolejnych wygranych);
- `lossesToTrigger`: 1 (jak u niego) | 2;
- w `SCOUT` dokładki są zablokowane (jak u niego).

Pozycje zwiadowcze mają te same wejścia, SL i TP co pełne. Inna jest tylko wielkość.

### Krok 3: kontrola, czy to nie jest tylko mniejsza ekspozycja (obowiązkowe)

Porównaj każdy wariant z:
1. zawsze x1;
2. **stała wielkość dobrana tak, żeby średnia ekspozycja była taka jak w wariancie ze zwiadowcami**;
3. **losowe okresy zmniejszenia** o tej samej liczbie i długości co okresy `SCOUT`, ≥ 1000 losowań.

Zwiadowcy mają przewagę tylko wtedy, gdy wygrywają z 2 i 3, a nie tylko z 1.

Miary: wynik, maks. DD, czas wychodzenia z DD, wynik / DD, procent czasu w `SCOUT`, liczba i długość okresów
`SCOUT`, **koszt fałszywych alarmów** (zwiadowca wygrał od razu, więc pełną wielkość straciliśmy na jednej
transakcji), **oszczędność** (suma strat, których uniknęliśmy w `SCOUT`). Wszystko także w podziale na
okna 18-miesięczne, które już mamy.

### Krok 4: adaptacja do akumulacji (tylko long)

Akumulacja nie zamyka pozycji szybko, więc wynik zwiadowcy może być nieznany przez długi czas. Trzeba zdecydować:
- **co jest stratą**: sprzedaż poniżej ceny zakupu albo SL (wariant z biasem H1, jak ustalił użytkownik);
- **kiedy wynik zwiadowcy jest znany**: przy zamknięciu, a jeśli pozycja wciąż jest otwarta, to wycena po N godzin
  (np. 24 / 72 / 168 h; parametr). Bez tego zwiadowcy mogą zablokować się w trybie `SCOUT` na tygodnie;
- **co z kolejnymi zakupami w serii, gdy wynik zwiadowcy jest jeszcze nieznany**: zostają x0,1. O to właśnie
  chodzi: seria zakupów w spadek, który się nie odwraca, idzie małą wielkością;
- porównaj z prostszym filtrem o tej samej idei: limit zakupów na jeden spadek (np. maks. 2 pełne zakupy, potem
  x0,1, aż cena wróci ponad średnią cenę serii). Jeśli wypada tak samo dobrze, wybieramy prostszy.

## 5. Czego strona nie mówi (przyjmij jawnie i opisz w wynikach)

- nie podaje, jak często SCOUT trwa dłużej niż kilka transakcji, ani rozkładu długości tego trybu;
- nie ma testu na dłuższych interwałach ani na strategiach tylko long;
- jedyne porównanie z i bez to jeden miesiąc, in-sample, i nie wiadomo, który;
- w opisie zwiadowcy mają x0,1, w backtestach i EA x0,01.

## 6. Wyniki etapów 1–2 (2026-12-13)

`pl.tradeengine.backtest.scouts.ScoutsBacktest` (silnik `SignalTradeSimulator`, statystyka `LossClustering`, testy
w `src/test/.../scouts`), wynik w `output/scouts_trades_grid.csv` i `.txt`. CRYPTO:BTCUSD M5, 2022-07 → 2026-11
(53 mies.; hold +198%, maks. obsunięcie holdu 53%). Long, x1, prowizja 0,045%/stronę, SL 1–5% co 0,5, wyjście na
alercie sprzedaży albo TP 1–4% co 0,5, TP i SL w jednej świecy M5 → SL. Modele: jedna pozycja naraz (x1) i każdy
alert osobno (¼, maks. 4). Grupowanie: P(S | znana poprzednia S) vs P(S | znana poprzednia Z) — poprzednia to ta,
która zamknęła się przed wejściem (na nią reguła zwiadowców może zareagować); 1000 permutacji.

**Etap 1 — alerty jako transakcje (najlepsze ustawienia):**

| Strategia | Model | Wyjście, SL | Trans./mies. | Zyskowne | Wynik | Maks. DD |
| --- | --- | --- | --- | --- | --- | --- |
| na sucho H4/D1>M15>M5 | jedna naraz | sygnał, 2,5% | 2,9 | 24% | **+251%** | 29% |
| na sucho | każdy alert | sygnał, 4% | 4,8 | 36% | +203% | 27% |
| swing H8/H12>M10>M5 | jedna naraz | sygnał, 3% | 2,5 | 29% | +219% | 39% |
| swing | każdy alert | sygnał, 5% | 4,9 | 43% | +170% | 33% |
| bias H1>M10>M5 | jedna naraz | sygnał, 4,5% | 5,5 | 55% | +21% | 56% |
| bias H1 | każdy alert | sygnał, 4,5% | 16,7 | 55% | +17% | 50% |

Wyjście na alercie sprzedaży bije TP 1–4% wszędzie (TP najwyżej +25%): w hossie TP ucina zyskowne ruchy. Swingowe
strategie jako transakcje x1 biją hold przy obsunięciu 27–39% zamiast 53% (progi wybrane na tej hossie — in-sample).
Bias H1 jako transakcje prawie nic nie zarabia przy obsunięciu ~50–56%.

**Etap 2 — czy straty się grupują** (ustawienia z p < 0,05 po transakcjach / po cyklach; przypadkiem ~5%):

| Strategia | Model | Wyjście sygnał (9 ust.) | Wyjście TP (63 ust.) |
| --- | --- | --- | --- |
| na sucho | jedna naraz | 1 / 0 | 8 / 5 |
| na sucho | każdy alert | 5 / 0 | **20 / 12** |
| swing | jedna naraz | 0 / 0 | 5 / 1 |
| swing | każdy alert | 3 / 0 | 28 / 1 |
| bias H1 | jedna naraz | **5 / 3** | 0 / 0 |
| bias H1 | każdy alert | **8 / 7** | 0 / 0 |

- **Bias H1 z wyjściem na sygnale: straty wyraźnie się grupują** — P(S|S) 0,50–0,57 wobec P(S|Z) 0,40–0,44, także po
  cyklach. To dokładnie przypadek, w którym zwiadowcy mają szansę pomóc (i strategia, która tego potrzebuje).
- **Na sucho, każdy alert, wyjście TP**: umiarkowane grupowanie (P(S|S) ~0,52 vs P(S|Z) ~0,35–0,46), część także po cyklach.
- **Swing**: grupowanie tylko między transakcjami jednego spadku (po cyklach 1 z 72) — filtr reagujący na stratę
  przyszedłby za późno; prędzej limit zakupów na spadek (N=3, docs research 3.20).
- Najlepsze ustawienia swingu (sygnał) — bez grupowania: tam zwiadowcy dadzą najwyżej mniejszą ekspozycję.

Etap 3 (maszyna stanów) i 4 (kontrole) — na bias H1 (sygnał, oba modele) i na sucho (każdy alert, TP).

## 7. Wyniki etapów 3–4: zwiadowcy na biasie H1 (2026-12-13)

`ScoutsFilterBacktest` (`ScoutPolicy` + testy), `output/scouts_filter_h1.csv` i `.txt`. Bias H1, wyjście na alercie
sprzedaży, oba modele, SL 1–5%, 48 polityk (pełny SL / każda strata × 1 / 2 straty × zwiadowca 0,1 / 0,01 /
wirtualny × wyjście ≥ 0 / ≥ 1% × powrót od razu / stopniowo) = 432 warianty na model. Zwiadowca o wielkości 0 nadal
„bierze” transakcję, więc każdy wariant ma dokładnie te same transakcje — różnią się tylko wielkości, dzięki czemu
kontrole są dokładne: (2) stała wielkość o tej samej średniej ekspozycji, (3) wszystkie przesunięcia cykliczne
sekwencji wielkości (te same okresy zmniejszenia w losowych miejscach).

**Bez zwiadowców** bias H1 jako transakcje to szum wokół zera: od −40% do +21% zależnie od SL, obsunięcie 34–67%.

| | Jedna naraz | Każdy alert |
| --- | --- | --- |
| warianty lepsze niż bez zwiadowców | 295 / 432 | 322 / 432 |
| lepsze niż stała o tej samej ekspozycji | 232 / 432 | 313 / 432 |
| p < 0,05 w teście przesunięć (przypadkiem ~22) | **3** | **12** |
| mediana polityk: przewaga nad stałą (53 mies.) | +5,5 pp | +6,5 pp |
| najlepsza stabilna polityka | każda strata, x0–0,01, wyjście ≥ 1%, stopniowo: lepsza od stałej w 9/9 SL, średnio +15 pp, śr. p 0,24 | ta sama: 8/9 SL, +13 pp, śr. p 0,21 |
| jego reguła (pełny SL, x0,1, ≥ 0, od razu) | od −14% do +35% (bez: −23…+21), p 0,09–0,55 | od −12% do +17%, p 0,15–0,75 |

Pojedynczy „zwycięzca” (jedna naraz, SL 4%, każda strata, wirtualny, ≥ 1%, od razu: +71% wobec −20% bez i −4% stałej,
DD 27% zamiast 67%, p 0,048) to wybór z 432 przy SL, który bez zwiadowców wypada wyjątkowo źle (sąsiednie SL: +5%
i +21%) — nie traktować jako wyniku.

**Wnioski:**
- **Kierunek jest spójny**: zwiadowcy częściej pomagają, niż szkodzą, także względem stałej mniejszej pozycji, a
  najlepiej działa wersja z EA (każda strata uruchamia, mały lub wirtualny zwiadowca) z ostrzejszym wyjściem (zysk
  ≥ 1%) i stopniowym powrotem.
- **Ale przewaga czasu nie jest dowiedziona**: te same okresy zmniejszenia w losowych miejscach dają podobny wynik
  (p < 0,05 tylko w 3–12 z 432, mniej niż przypadek). Większość efektu to po prostu mniejsza ekspozycja w słabej
  strategii (zwiadowcy działają w 40–80% transakcji).
- **Strategia nadal jest słaba**: z najlepszymi zwiadowcami +20–45% w 53 miesiące przy obsunięciu 25–40%, wobec hold
  +198% / 53% i swingowego „na sucho” jako transakcji +251% / 29% (pkt 6). Zwiadowcy nie robią z biasu H1 dobrej
  strategii.
- Zgodne z teorią z pkt 3: grupowanie strat jest (pkt 6), ale słabe (P(S|S) 0,50–0,57 vs 0,40–0,44), więc i zysk
  z filtra jest mały.
