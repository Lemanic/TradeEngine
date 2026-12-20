# Akumulacja momentum BTC: wyniki i przemyślenia

Stan na 2026-12-12 · branch `momentum-accumulation`.

Jedno miejsce na to, co wyszło z badań i rozmów. Gdzie jest reszta:

- **reguły** wariantu z lewarem 2x i core 50%, z przykładem krok po kroku: `docs/momentum-accumulation-leverage-rules.txt`;
- **zadania i pomysły** (dywergencja, ATR, prop trading, plan bota): `TODO.txt`;
- **jak działa wersja na sucho na prodzie**: `CLAUDE.md`, sekcja *Momentum accumulation dry run*.

---

## W skrócie

1. **Sygnały mają małą, ale prawdziwą przewagę.** Kupując na dołkach H4 > M15 > M5 dostajesz ok. 1–2% więcej BTC
   niż zwykłym DCA za te same pieniądze. To pobija 100% losowych wariantów, ale samo w sobie nie jest dużo.
2. **Sprzedaż na szczytach w hossie kosztuje, w bessie pomaga.** Runner (core) to tylko pokrętło między
   „trzymaj” a „sprzedawaj”, a drabinka wielkości zakupów nic nie dała.
3. **Lewar zwiększa zysk i ryzyko po równo.** 2x bez stopu nie przeżywa bessy 2025–26.
4. **Obecna definicja core puchnie.** Core to 50% każdego kupionego BTC, nigdy nie sprzedawane i częściowo na
   pożyczce. Po kilku cyklach jest wart średnio 173% kapitału, więc strategia na stałe siedzi w ~2x longu,
   a w bessie lewar rośnie do 9–22x.
5. **Przy założeniu, że od 50k dno to 25k**, akumulacja z „budżetem do dna” i limitem lewara 3x daje ok. 3,5×
   więcej BTC niż zwykłe trzymanie przy tej samej stracie na dnie (wcześniej zapisane 6,6× było zawyżone przez
   jeden zakup tuż nad dnem, patrz uwaga w 3.7). To jednak **zakład, że dno się utrzyma**, a nie przewaga z sygnałów.
   Przebicie dna oznacza likwidację (szczegóły w części 3.7). Plan „likwidacja 30k, dopłata przy 35k” wypada gorzej
   niż budżet do dna 20k za te same pieniądze (część 3.8).
   Parametry (część 3.9): strata na dnie −50% (większa jest gorsza), limit lewara 2x albo 3x, stop pod dnem.
   **Wybrany plan (część 3.10):** 500 + 500 przy 35k, dno 20k, limit 3x, stop 16–17k na zamknięciu D1.
6. **Minimalne konto: ok. 300–400 USD**, żeby żadna transakcja nie spadła poniżej minimum Hyperliquid (10 USD).
7. **Wersja na sucho liczy od 2026-12-12 plan z części 3.11:** zakupy w strefie 50k → 30k, 20k tylko jako poziom
   przetrwania (strata przy nim maks. 70%), baza 30% (część 3.14), limit 2x, 500 + 500 USD przy 35k, sprzedaż spłaca pożyczkę,
   bez stopu; zasady w części 5. Stara reguła 20% / core 50% nie nadawała się na prawdziwe pieniądze.

---

## 1. Strategia

„Chmura” to wt1 WaveTrend (9, 12, 3). Wszystko liczone jest na zamkniętych świecach.

**Zakup (H4 > M15 > M5, −60 / −50):**
- strefa (cykl): zamknięta świeca H4 z wt1 < −60 w fali w dół; kończy się 3 świece H4 po dołku H4;
- okno: zamknięta świeca M15 z wt1 < −50 w fali w dół; trwa do dołka tej fali M15;
- zakup: pierwszy dołek M5 w oknie (wt1 przecina wt2 w górę); jeden na okno; kolejny w tej samej strefie
  co najmniej 1% niżej.

**Sprzedaż (D1 > M15 > M5, +40 / +40):** lustro zakupu: szczyty zamiast dołków, wt1 powyżej progów.

**Ile alertów:** ok. 3 strefy zakupu miesięcznie, w każdej średnio 1,5 zakupu (ok. 4,8 zakupu miesięcznie,
seriami do 14 w dwa tygodnie). Strefy sprzedaży ok. 1,3 miesięcznie, w każdej ok. 3,4 sprzedaży.

## 2. Jak oceniamy sygnały

- Dane: CRYPTO:BTCUSD M5 2022-08…2026-11 (`data/btc_m5.csv`, plik poza gitem). H1/H4/D1 są złożone z M5
  i co do świecy zgadzają się z TradingView.
- Budżet 1000 USD miesięcznie, paczka ¼, gotówka niewydana przez 90 dni wydawana „na ślepo”. Porównanie z DCA.
- **Ranking według przewagi nad medianą 1000 losowych zakupów** z tą samą liczbą zakupów w miesiącu.
  Sama przewaga nad DCA myliła: w hossie losowe zakupy miały −9%, bo wygrywa szybkie wydawanie pieniędzy.
- Parametry wybierane na latach 2023–24 (IS), sprawdzane na 2025–X 2026 (OOS). OOS jest już „zużyty”:
  kolejne strojenie potrzebuje nowych danych (np. Binance od 2017).

## 3. Co wyszło, po kolei

### 3.1 Moment zakupu a DCA

| | IS 2023–24 | OOS 2025–26 |
| --- | --- | --- |
| Przewaga nad DCA | +2,13% | +1,35% |
| Losowe zakupy (mediana) | −3,53% | −0,69% |
| **Nad losowymi** | **+5,66 pp** | **+2,04 pp** |

- Najwięcej zależy od interwału kontekstu: H4 i D1 są dobre, H1 słaby. M15 i H1 jako okno różnią się niewiele.
- Progi −60 / −50 leżą na płaskowyżu, nie na pojedynczym szczycie wyniku: sąsiednie progi dają podobne wyniki.
- Rok po roku: 2023 +2,3, 2024 +4,3, 2025 +2,7, 2026 +0,1 pp.

### 3.2 Sprzedaż na szczytach, procent składany, runner

- W hossie (X 2022 – X 2025) każda sprzedaż przegrywa z trzymaniem: od −16% do −36%. Przy procencie składanym
  od 1000 USD wynik to +269% wobec +491% samych zakupów, za to obsunięcie −18% zamiast −28%.
- Na 2023 – X 2026, czyli razem ze spadkami, sprzedaż 10% z pełnym reinwestem dała +7,9% i więcej BTC.
- Runner (część nigdy niesprzedawana) przesuwa wynik między „trzymaj” a „sprzedawaj”. Drabinka wielkości
  zakupów 10/25/50% nic nie poprawiła.

### 3.3 Stop loss i take profit

Zakupy jako osobne transakcje ze stopem (1% albo ATR) i TP na sygnałach sprzedaży dają dodatnią wartość
oczekiwaną: profit factor ~1,5–1,7 przy około połowie obsunięcia. To osobny system, nie akumulacja.

### 3.4 Lewar 2x, 20% na zakup, core 50%

Pełna tabela jest w `docs/momentum-accumulation-leverage-rules.txt`. Najważniejsze liczby od 1000 USD, bez
kosztów i bez likwidacji:

- 2023–24: +1289% przy obsunięciu −57%, wobec trzymania +465% / −33%;
- 2025–26: −43% przy obsunięciu −95%;
- margines spadł do 3,3%, więc na giełdzie przyszłaby likwidacja.

### 3.5 Wielkość transakcji i najmniejsze konto

Wersję na sucho (ten sam kod co na prodzie) przepuściłem przez historię 2022-10…2026-11.

| | Wykonane | Pominięte | Najmniejsza | Mediana | Największa |
| --- | --- | --- | --- | --- | --- |
| Kupno | 54 | 189 (limit 2x pełny) | 0,33% kapitału (końcówka do 2x) | 20% kapitału | 20% kapitału |
| Sprzedaż | 29 | 191 (nic ponad core) | 0,73% kapitału | 9,8% kapitału | 83% kapitału |

Wszystkie reguły są procentowe, więc kwoty skalują się liniowo z kapitałem startowym:

| Start | Zakupy < 10 USD | Sprzedaże < 10 USD |
| --- | --- | --- |
| 100 USD | 6 z 54 | 3 z 29 |
| 200 USD | 2 z 54 | 0 |
| 300 USD | 1 z 54 | 0 |
| 400 USD i więcej | 0 | 0 |

Bot i tak potrzebuje reguły „zlecenie < 10 USD → pomiń”, bo końcówka do limitu może wyjść dowolnie mała.

### 3.6 Core puchnie: okna 2–3 lat

Core = 50% **wszystkich kiedykolwiek kupionych BTC**, liczone w BTC, nigdy nie sprzedawane. Każdy zakup dokłada
połowę swoich BTC na stałe. Ponieważ zakupy idą na lewarze, core jest częściowo na pożyczce, a tę pożyczkę
spłacają tylko sprzedaże ponad core, których prawie nie ma.

Wartość core po każdej transakcji, jako % kapitału:
- najmniej 10% (pierwsze zakupy);
- mediana **173%**;
- najwięcej 220%;
- na koniec 2023, 2024 i 2025: 189%, 186%, 184%.

W hossie lewar spada, więc limit 2x znów pozwala kupować i strategia za każdym razem wraca do ~2x. W bessie limit
blokuje zakupy, ale nic nie sprzedaje, więc lewar rośnie sam razem ze spadkiem ceny.

Start 500 USD co kwartał. Kapitał liczony codziennie, likwidacja przy marginesie 1,25%. Funding to szacunek
(0,01% na 8 h od całej pozycji) i **nie** jest odejmowany od kapitału:

| Start | Lata | Kapitał na końcu | Trzymanie BTC | Największy spadek konta | Najwyższy lewar | Core / kapitał | Funding |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 2022-10 | 2 | 4 165 | 1 630 | 57% | 2,5x | 201% | −834 |
| 2023-01 | 2 | 6 944 | 2 825 | 57% | 2,5x | 193% | −942 |
| 2023-04 | 2 | 3 476 | 1 449 | 57% | 2,7x | 237% | −860 |
| 2023-07 | 2 | 4 907 | 1 759 | 57% | 2,7x | 188% | −917 |
| 2023-10 | 2 | 3 825 | 2 116 | 57% | 2,7x | 196% | −808 |
| 2024-01 | 2 | 1 155 | 1 035 | 64% | 2,9x | 276% | −519 |
| 2024-04 | 2 | 363 | 478 | 94% | 9,0x | 548% | −449 |
| 2024-07 | 2 | 88 | 467 | 97% | 20,8x | 2083% | −518 |
| 2024-10 | 2 | 520 | 660 | 97% | 19,6x | 298% | −318 |
| 2022-10 | 3 | 12 373 | 2 938 | 57% | 2,7x | 196% | −2 817 |
| 2023-01 | 3 | 5 568 | 2 648 | 64% | 2,9x | 276% | −2 775 |
| 2023-04 | 3 | 1 439 | 1 198 | 94% | 9,0x | 550% | −2 055 |
| 2023-07 | 3 | 260 | 961 | 97% | 21,5x | 2153% | −1 859 |
| 2023-10 | 3 | 1 825 | 1 550 | 97% | 21,5x | 301% | −1 382 |

**Wniosek:** okna, które kończą się w hossie, wyraźnie biją trzymanie BTC. Okna, w które wpada spadek 2025–26,
tracą 94–97% i zwykle kończą gorzej niż trzymanie. W oknie od 2024-07 sam funding (518 USD) jest większy niż
końcowe 88 USD. Obecna reguła to lewarowane „kup i trzymaj”, które nigdy nie zmniejsza lewara. Wynik zależy
od tego, w jakiej fazie rynku kończy się okno.

### 3.7 Start przy 50k z założonym dnem 20–25k

Założenie: BTC kosztuje 50k, a my zakładamy, że wytrzymamy spadek do 20–25k, czyli o połowę. Spadek trwa
3–4 miesiące (w tabelach 4; przy 3 wyniki różnią się o kilka procent).

Model jest uproszczony:
- start 500 USD;
- sygnał kupna co 2,5% spadku;
- funding 11% rocznie od całej pozycji, margines 1,25%;
- bez sprzedaży po drodze, bez prowizji i poślizgu;
- na koniec cena wraca do 50k albo do 100k.

Porównane sposoby dokupowania:
- **obecny:** 20% kapitału na zakup, limit 2x w chwili zakupu;
- **bez lewara:** 20% na zakup, maksymalnie 1x;
- **budżet do dna −50% (albo −70%):** każdy zakup jest tak duży, żeby cała pozycja przy cenie dna straciła łącznie
  najwyżej 50% (70%) kapitału, wliczając funding. Dolar wydany przy 50k traci do dna 50%, a przy 30k już tylko
  17%, więc niżej zakupy same robią się kilka razy większe. Tak wygląda „agresywniej, bo jesteśmy nisko”, ale
  policzone, a nie na oko;
- **budżet do dna z limitem 3x (2x):** to samo, ale żaden zakup nie podnosi lewara powyżej 3x (2x) w chwili zakupu.

> **Uwaga (poprawka 2026-12-12):** budżet do dna **bez limitu lewara** jest zawyżony. Wielkość zakupu rośnie jak
> cena / (cena − dno), więc sygnał tuż nad dnem kupuje więcej niż cały kapitał. Przy dnie 25k jeden zakup 694 USD
> przy 25 240 (1% nad dnem) podbił lewar z 3,6x do 6,5x i to on dał większość „6,6× więcej BTC”. W części 3.8
> jeden zakup 5 779 USD przy 20 053 dał lewar 16x. Taki wynik zależy od tego, czy sygnał trafi tuż nad dnem, czyli
> od szczęścia. Wiarygodne są wiersze z limitem; wiersze bez limitu zostają dla porównania.

**Gdy dno wypada dokładnie na 25k:**

| Wariant | Kupione BTC | Średnia cena | Kapitał na dnie | Lewar na dnie | Likwidacja przy | Powrót do 50k | Powrót do 100k |
| --- | --- | --- | --- | --- | --- | --- | --- |
| Obecny 20% / 2x | 0,0198 | 44 938 | 85 | 5,8x | 20 941 | 580 | 1 568 |
| Bez lewara | 0,0105 | 47 469 | 252 | 1,0x | ~1 000 | 514 | 1 039 |
| **Budżet do dna −50%, limit 3x** | **0,0346** | **31 413** | **266** | 3,3x | 17 543 | **1 132** | **2 864** |
| Budżet do dna −50%, limit 2x | 0,0249 | 33 407 | 280 | 2,2x | 13 924 | 902 | 2 145 |
| Budżet do dna −50%, bez limitu (zawyżone) | 0,0662 | 28 508 | 254 | 6,5x | 21 427 | 1 911 | 5 223 |
| Budżet do dna −70%, bez limitu (zawyżone) | 0,0927 | 28 508 | 156 | 14,8x | 23 611 | 2 475 | 7 112 |
| Zwykłe trzymanie BTC (spot) | 0,0100 | 50 000 | 250 | 1x | brak | 500 | 1 000 |

**Gdy rynek nie trzyma się założenia** (kapitał w USD):

| Wariant | Dno 20k* | Zawraca przy 35k (wynik przy 50k / 100k) | Przebija do 15k | 3 miesiące czekania na dnie 25k |
| --- | --- | --- | --- | --- |
| Obecny 20% / 2x | **likwidacja przy 20,6k** | 578 / 1 556 | **likwidacja przy 20,6k** | 72, lewar 6,9x |
| Bez lewara | 200 | 513 / 1 036 | 149 | 245 |
| **Budżet do dna −50%, limit 3x** | 260, lewar 3,2x | 583 / 1 040 | **likwidacja przy 17,7k** | 242, lewar 3,6x |
| Budżet do dna −50%, limit 2x | 270, lewar 2,1x | 583 / 1 040 | 25, lewar 15x | 263, lewar 2,4x |
| Budżet do dna −50%, bez limitu | 253, lewar 7,5x | 583 / 1 040 | **likwidacja przy 21,7k** | 209, lewar 7,9x |
| Budżet do dna −70%, bez limitu | 155, lewar 17x | 616 / 1 256 | **likwidacja przy 23,4k** | 93, lewar 25x |
| Zwykłe trzymanie BTC | 200 | 500 / 1 000 | 150 | 250 |

\* W kolumnie „Dno 20k” warianty z budżetem mają ustawione dno 20k zamiast 25k.

**Czy długość spadku coś zmienia?** Prawie nic. Budżet do dna −50% z limitem 3x, dno 25k, start 500 USD:

| Spadek 50k → 25k trwa | Kupione BTC | Kapitał na dnie | Powrót do 50k | Powrót do 100k |
| --- | --- | --- | --- | --- |
| 2 miesiące | 0,0350 | 270 | 1 144 | 2 892 |
| 3 miesiące | 0,0348 | 268 | 1 138 | 2 878 |
| 4 miesiące | 0,0346 | 266 | 1 132 | 2 864 |

Długość spadku zmienia tylko funding zapłacony po drodze, a przy lewarze do 3x to kilkanaście USD. Wielkość pozycji
wyznaczają dno, budżet straty, limit lewara i dopłata, nie czas. Czas liczy się dopiero przy czekaniu na dnie
(ok. 3% kapitału miesięcznie przy 3x) i w wariancie bez limitu (2 056 zamiast 1 911 przy 50k), który i tak odrzucamy.
W prawdziwej strategii krótszy spadek oznacza też mniej sygnałów (ok. 5 zakupów miesięcznie), więc ten sam budżet
rozkłada się na mniej, ale większych zakupów.

#### Czy to znaczy, że bijemy zwykłe trzymanie BTC na spocie?

**W tym jednym scenariuszu tak, i to wyraźnie.** Warto jednak wiedzieć, skąd się to bierze i ile kosztuje.

**Rachunek: dlaczego wygrywamy.** Kapitał przy cenie P to zawsze:

    kapitał(P) = wpłata + BTC × (P − średnia cena zakupu) − funding   (tu funding ≈ 12 USD za cały spadek)

Strata przy cenie dna D wynosi więc **BTC × (średnia − D)**: każdy BTC kosztuje tyle straty, o ile jest kupiony
powyżej dna. To jest jedyna liczba, która się liczy.

| | Trzymanie (spot) | Budżet do dna −50%, limit 3x |
| --- | --- | --- |
| Średnia cena zakupu | 50 000 | 31 413 |
| Strata na dnie 25k za każdy BTC | 50 000 − 25 000 = **25 000** | 31 413 − 25 000 = **6 413** |
| Dopuszczalna strata (połowa z 500 USD) | 250 | 250 |
| Ile BTC „mieści się” w tej stracie | 250 / 25 000 = **0,0100** | 250 / 6 413 ≈ 0,039 → **0,0346** po fundingu i limicie 3x |
| Kapitał na dnie 25k | 500 − 250 = **250** | 500 − 0,0346 × 6 413 − 12 ≈ **266** |
| Kapitał po powrocie do 50k | 500 + 0,0100 × 0 = **500** | 500 + 0,0346 × 18 587 − 12 ≈ **1 132** |
| Kapitał przy 100k | 500 + 0,0100 × 50 000 = **1 000** | 500 + 0,0346 × 68 587 − 12 ≈ **2 864** |

Trzymanie zużywa cały „budżet bólu” na BTC kupione po 50k, gdzie każdy BTC kosztuje 25 000 straty do dna.
Budżet do dna wydaje ten sam ból głównie na BTC kupione po 26–32k, gdzie BTC kosztuje kilka tysięcy straty.
Za tę samą stratę na dnie dostaje ok. 3,5× więcej BTC, a każdy z nich zarabia na odbiciu. Lewar jest tu tylko
narzędziem: pozwala kupić te BTC nisko, mimo że kapitału jest 500 USD.

Ten sam rachunek pokazuje słabość: poniżej dna każdy dodatkowy 1 000 USD spadku kosztuje budżet 0,0346 × 1 000
≈ 35 USD, a trzymanie tylko 10 USD. Stąd likwidacja przy 17,5k, a trzymanie przeżywa wszystko.

- **Na dnie boli tak samo.** Budżet −50% z limitem 3x ma na dnie 266 USD, a trzymanie 250 USD: oba tracą mniej
  więcej połowę. Budżet ma jednak 3,5× więcej BTC (0,0346 zamiast 0,0100). Po powrocie do 50k ma 1 132 USD
  zamiast 500 (×2,3), a przy 100k 2 864 zamiast 1 000 (×2,9). Likwidacja wypada przy 17,5k, 30% pod dnem.
- **Ta przewaga nie pochodzi z sygnałów.** Sygnały dają 1–2% (część 3.1). Cała reszta pochodzi z dwóch rzeczy:
  1. zakupy są skupione nisko, ze średnią ceną 31,4k zamiast 50k;
  2. lewar ok. 3x na dnie.
- **To zakład na trzy rzeczy naraz:** że dno 20–25k się utrzyma, że przyjdzie szybko (3–4 miesiące) i że
  potem będzie odbicie. Każde z tych założeń ma swój koszt:
  - przebicie do 15k to **likwidacja (−100%)** przy limicie 3x (przy 2x zostaje 25 USD), a trzymanie traci wtedy
    70% i przeżywa;
  - czekanie na dnie kosztuje sam funding: ok. 3% kapitału miesięcznie przy 3x, ok. 15% przy 6–8x;
  - jeśli dno będzie płytsze (35k), nic złego się nie dzieje, ale też nic nie zyskujemy: wynik jak przy trzymaniu.
- **To nie jest spot, tylko perpy z lewarem.** Porównanie ze spotem jest uczciwe co do kapitału i straty na dnie,
  ale nie co do rodzaju ryzyka: spot nie ma likwidacji ani fundingu.
- **Uczciwie porównując:** sam lewar 2x kupiony od razu przy 50k jest zlikwidowany przy 25k. Cała wygrana
  pochodzi z kupowania niżej, czyli z założenia o dnie.

**Wniosek:** budżet do dna ma sens **tylko razem z twardym stopem na dnie**, np. zamknięcie dnia poniżej 24k
zamyka pozycję. Wtedy największa strata jest znana z góry (ok. połowy kapitału, tyle co trzymanie na dnie),
a nie wynosi 100% przez likwidację. Z tym stopem to kontrolowany zakład z mniej więcej symetrycznym ryzykiem
wobec trzymania i 2–3 razy większym zyskiem, jeśli dno się utrzyma. **Limit lewara przy zakupie (3x) jest
obowiązkowy**, inaczej o wyniku decyduje jeden przypadkowy zakup tuż nad dnem.

### 3.8 Likwidacja przy 30k, dopłata 500 USD przy 35k, potem likwidacja przy 20k

Pomysł: od 50k do 35k budować pozycję tak, żeby likwidacja wypadała przy 30k. Gdy cena dojdzie do 35k, dopłacić
drugie 500 USD i kupować dalej w dół, pilnując likwidacji przy 20k.

Model jak w 3.7:
- 50k → 20k w 3,5 miesiąca, sygnał co 2,5%, funding 11% rocznie;
- reguły bota liczą tylko pieniądze, które już są na koncie (o dopłacie nie wiedzą wcześniej);
- do zakupów przy budżecie / likwidacji bot liczy poziomy do dna, które sam zakłada, a nie do prawdziwego dna.

**Jak działa dopłata.** Przy cross margin dopłata nie zmienia pozycji, tylko zmniejsza część kupioną za pożyczone
pieniądze. Cena likwidacji = pożyczka / (BTC × (1 − 1,25%)).

| Przy 35k | Kapitał | Pożyczka | Lewar | Likwidacja |
| --- | --- | --- | --- | --- |
| przed dopłatą (0,0456 BTC, średnio 40 375) | 245 | 1 352 | 6,5x | 30 004 |
| po dopłacie 500 USD | 745 | 852 | 2,1x | **18 911** |

- **Dopłata 500 USD nie przenosi likwidacji na 0.** Przenosi ją na ok. 19k. Brak likwidacji wymagałby dopłaty
  całej pożyczki, czyli 1 352 USD; wtedy konto jest jak spot 1x.
- **Lewaru się tu nie ustawia, on wynika z pozycji i kapitału.** Dopłata obniża go z 6,5x do 2,1x. Na Hyperliquid
  ustawienie lewara przy cross margin to tylko górna granica przy otwieraniu; ryzyko mierzy się ceną likwidacji.
- **Po dopłacie bot prawie nie ma już czym kupować przy likwidacji 20k.** Między 18,9k a 20k zostaje mało miejsca,
  więc do 25k dokupuje tylko ok. 0,0017 BTC (~60 USD). Dopłata idzie głównie na utrzymanie przy życiu pozycji
  kupionej średnio po 40k.
- **Likwidacja ustawiona dokładnie na dnie nie chroni przed tym dnem.** Przy dnie 20k następuje likwidacja przy 20k.
  Żeby przeżyć 20k, cel musi leżeć niżej, np. 18k.

**Ten sam 1 000 USD (500 teraz, 500 przy 35k) przy różnych dnach** (kapitał na dnie, w nawiasie przy 50k / 100k):

| Wariant | Dno 30k | Dno 25k | Dno 20k | Dno 15k |
| --- | --- | --- | --- | --- |
| Likw. 30k → dopłata → bot nie kupuje | 508 (1 421 / 3 703) | 273 (1 414 / 3 696) | 37, lewar 25x | likwidacja 19,1k |
| Likw. 30k → dopłata → likw. 20k | 507 (1 431 / 3 740) | 267 (1 451 / 3 819) | likwidacja 20,0k | likwidacja 19,6k |
| Bez dopłaty (likw. 30k) | likwidacja | likwidacja | likwidacja | likwidacja |
| **Budżet do dna 20k −50%, limit 3x + dopłata** | 925 (1 238 / 2 021) | **817** (1 681 / 3 408) | **531** (3 080 / 7 328), likw. 13,9k | 93, lewar 13,7x |
| Budżet do dna 20k −50%, limit 2x + dopłata | 925 (1 238 / 2 021) | 817 (1 681 / 3 408) | 561 (2 409 / 5 489), likw. 11,0k | 243, lewar 3,8x |
| Budżet do dna 20k −50%, bez limitu (zawyżone) | 925 (1 238 / 2 021) | 817 (1 681 / 3 408) | 495 (12 498 / 32 502), lewar 16x | likwidacja 18,6k |
| Budżet do dna 25k −50%, bez limitu (zawyżone) | 857 (1 609 / 3 489) | 497 (6 633 / 18 905), lewar 12x | likwidacja 22,8k | likwidacja 22,8k |
| Hold spot (500 przy 50k + 500 przy 35k) | 729 (1 214 / 2 429) | 607 (1 214 / 2 429) | 486 (1 214 / 2 429) | 364 (1 214 / 2 429) |

**Wniosek:** plan „likwidacja 30k, potem dopłata” zużywa ryzyko przy średniej cenie 40k, czyli w najgorszym miejscu,
jeśli dno ma być przy 20–25k. Za te same pieniądze budżet do dna 20k −50% z limitem 3x:
- przy dnie 25k ma 817 USD zamiast 267, lewar 1,06x, likwidację przy 1,4k (do 25k prawie nie używa lewara);
- przy dnie 20k ma 0,085 BTC (3,5× więcej niż hold), 531 USD, lewar 3,2x i likwidację przy 13,9k, 30% pod dnem;
  po powrocie do 50k: 3 080 USD wobec 1 214 przy trzymaniu;
- przy przebiciu do 15k jeszcze żyje (93 USD, lewar 13,7x), ale tylko formalnie: potrzebny stop pod dnem.

**Maksymalny lewar** w tym wariancie to 3x w chwili zakupu. Po ostatnim zakupie lewar rośnie już tylko przez spadek
ceny: przy 15k 13,7x. Z limitem 2x: 0,062 BTC przy dnie 20k, likwidacja przy 11k, przy 15k zostaje 243 USD (3,8x).
Bez limitu lewar dochodził do 16x przez jeden zakup 5 779 USD przy 20 053; to zawyżało poprzednie liczby.

Na Hyperliquid lewar w ustawieniach konta musi być wyższy niż limit bota (np. 5x przy limicie 3x), bo od niego
zależy depozyt przy otwieraniu. Limit 3x pilnuje bot, nie giełda.

### 3.9 Parametry: strata na dnie × limit lewara, przetrwanie

Siatka (`scripts/accumulation/parameter_grid.py`, model jak w 3.7–3.8, spadek 3,5 miesiąca). „Pod dnem” to odległość
ceny likwidacji poniżej założonego dna, czyli **zapas na pomyłkę co do dna**.

**A. 500 USD, założone dno 25k** (kapitał w USD; hold: 250 na dnie, 500 przy 50k, 200 przy 20k, 150 przy 15k):

| Strata na dnie | Limit | BTC | Średnia | Na dnie | Likwidacja (pod dnem) | 50k | 100k | Dno 20k | Dno 15k |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| **−50%** | **2x** | 0,0245 | 33 780 | 277 | **13 847 (45%)** | 889 | 2 113 | 151 | 24 |
| **−50%** | **3x** | 0,0340 | 31 734 | 263 | **17 482 (30%)** | 1 112 | 2 810 | 87 | likw. |
| −50% | 4x | 0,0422 | 30 561 | 257 | 19 149 (23%) | 1 311 | 3 419 | 39 | likw. |
| −50% | 5x | 0,0527 | 29 486 | 255 | 20 424 (18%) | 1 572 | 4 207 | likw. | likw. |
| −70% | 2x | 0,0226 | 36 643 | 227 | 15 131 (39%) | 792 | 1 922 | 111 | likw. |
| −70% | 3x | 0,0311 | 34 440 | 196 | 18 927 (24%) | 973 | 2 526 | 35 | likw. |
| −90% | 2x | 0,0217 | 38 647 | 194 | 16 259 (35%) | 735 | 1 818 | 82 | likw. |
| −90% | 3x | 0,0291 | 36 643 | 149 | 20 109 (20%) | 876 | 2 329 | likw. | likw. |

**B. 500 + 500 USD przy 35k, założone dno 20k** (hold: 486 na dnie, 1 214 przy 50k, 389 przy 16k, 291 przy 12k):

| Strata na dnie | Limit | BTC | Średnia | Na dnie | Likwidacja (pod dnem) | 50k | 100k | Dno 16k | Dno 12k |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| **−50%** | **2x** | 0,0616 | 26 874 | 561 | **11 026 (45%)** | 2 409 | 5 489 | 307 | 52 |
| **−50%** | **3x** | 0,0850 | 25 320 | 531 | **13 920 (30%)** | 3 080 | 7 328 | 181 | likw. |
| −50% | 4x | 0,1119 | 24 176 | 515 | 15 591 (22%) | 3 872 | 9 466 | 54 | likw. |
| −50% | 5x | 0,1304 | 23 591 | 514 | 16 263 (19%) | 4 426 | 10 946 | likw. | likw. |
| −70% | 2x | 0,0565 | 29 176 | 463 | 11 948 (40%) | 2 158 | 4 982 | 230 | likw. |
| −70% | 3x | 0,0784 | 27 375 | 401 | 15 071 (25%) | 2 752 | 6 671 | 78 | likw. |
| −90% | 2x | 0,0542 | 30 834 | 392 | 12 944 (35%) | 2 019 | 4 731 | 168 | likw. |
| −90% | 3x | 0,0722 | 29 210 | 311 | 15 888 (21%) | 2 477 | 6 088 | likw. | likw. |

Gdy cena zawraca wcześniej (35k w A, 30k w B), wszystkie warianty kończą przy 50k na poziomie 586–655 (A)
albo 1 238–1 429 (B), czyli trochę lepiej niż hold: nic nie tracimy, ale też niewiele zyskujemy.

**Wnioski:**
- **Większa dopuszczalna strata nie daje większej pozycji, tylko gorszą.** Przy −70% i −90% zakupy są większe od
  początku, czyli przy wysokich cenach: średnia rośnie (w A przy 2x: 33,8k → 38,6k), limit lewara wypełnia się
  wcześniej i nisko nie ma już za co kupować. Mniej BTC, mniej kapitału na dnie, likwidacja bliżej dna.
  **−50% jest najlepsze w każdym wierszu.**
- **Dno nie powinno być likwidacją.** Dno to poziom, który chcemy przeżyć. Likwidacja na dnie oznacza, że
  trafienie w dno zeruje konto. Potrzebny jest zapas pod dnem, bo dna nikt nie zna co do tysiąca.
- **O wielkości pozycji i przetrwaniu decyduje limit lewara:**

  | Limit | BTC w A / w B (hold: 0,0100 / 0,0243) | Likwidacja pod dnem | Przeżywa dno niższe o |
  | --- | --- | --- | --- |
  | 2x | 0,025 / 0,062 (2,5×) | 45% | ok. 40% |
  | 3x | 0,034 / 0,085 (3,5×) | 30% | ok. 20–25% |
  | 4x | 0,042 / 0,112 (4,5×) | 22% | ok. 15–20%, ledwo |
  | 5x | 0,053 / 0,130 (5,3×) | 18% | nie przeżywa 20% niżej |

#### Ściąga parametrów

| Parametr | Co robi | Zalecane | Uwagi |
| --- | --- | --- | --- |
| Założone dno | Poziom, który konto ma przeżyć; zakupy rosną, im bliżej niego | 25k (A) albo 20k (B) | To założenie, nie wiedza; najważniejszy parametr |
| Strata na dnie | Ile kapitału może zabrać spadek do dna | **−50%** | Więcej = zakupy wyżej, mniej BTC, gorzej |
| Limit lewara przy zakupie | Górna granica pozycji / kapitał w chwili zakupu | **2x** (spokojnie) albo **3x** | Decyduje o pozycji i o likwidacji pod dnem |
| Lewar w ustawieniach HL | Depozyt przy otwieraniu | wyższy niż limit bota, np. 5x | Ryzyko pilnuje bot, nie giełda |
| Dopłata | Obniża pożyczkę i cenę likwidacji, daje paliwo na zakupy niżej | 500 USD przy 35k (B) | Bot nie zakłada jej z góry |
| Stop pod dnem | Zamyka pozycję przed likwidacją, strata znana z góry | np. zamknięcie dnia 5–10% pod dnem | Bez niego przebicie dna = −100% |
| Minimalne zlecenie | Limit Hyperliquid | 10 USD | Mniejsze zakupy pomijać |

#### Rekomendacja (2026-12-12)

Plan B: 500 USD teraz, 500 USD dopłaty przy 35k, założone dno 20k, strata na dnie −50%, stop pod dnem.
- **Limit 3x**, jeśli wierzysz w dno 20k: 0,085 BTC (3,5× hold), likwidacja przy 13,9k, przy 16k zostaje 181 USD.
- **Limit 2x**, jeśli chcesz przeżyć nawet 12k: 0,062 BTC (2,5× hold), likwidacja przy 11k, przy 12k zostaje 52 USD.

To dalej model, nie backtest na historii. Przed prawdziwymi pieniędzmi ta reguła wielkości zakupu powinna przejść
przez wersję na sucho (część 6).

### 3.10 Wybrany plan: B z limitem 3x (2026-12-12)

Decyzja: wierzymy w dno 20k i zakładamy, że go nie dotkniemy, ale liczymy też zejście do 12k.
Parametry:
- 500 USD teraz, 500 USD dopłaty przy 35k;
- założone dno 20k;
- strata na dnie −50%;
- limit lewara przy zakupie 3x.

Skrypt: `scripts/accumulation/plan_b_3x.py`. Kapitał w USD, „→50k” to powrót ceny do 50k po danym dnie:

| Dno | BTC | Średnia | Lewar na dnie | Likwidacja | Na dnie | → 50k | → 100k | Hold: dno / 50k / 100k |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 35k | 0,0052 | 40 688 | 0,2x | brak | 970 | 1 047 | 1 305 | 850 / 1 214 / 2 429 |
| 30k | 0,0157 | 34 599 | 0,5x | brak | 925 | 1 238 | 2 021 | 729 / 1 214 / 2 429 |
| 25k | 0,0345 | 30 097 | 1,1x | 1 351 | 817 | 1 681 | 3 408 | 607 / 1 214 / 2 429 |
| **22k** | 0,0649 | 26 641 | 2,1x | 11 555 | 688 | **2 506** | **5 752** | 534 / 1 214 / 2 429 |
| **20k** | 0,0850 | 25 320 | 3,2x | 13 920 | 531 | **3 080** | **7 328** | 486 / 1 214 / 2 429 |
| 18k | 0,0850 | 25 320 | 4,3x | 13 984 | 356 | 3 075 | 7 322 | 437 / 1 214 / 2 429 |
| 16k | 0,0850 | 25 320 | 7,5x | 14 041 | 181 | 3 070 | 7 318 | 389 / 1 214 / 2 429 |
| 14k | likwidacja przy ~14,1k | | | | 0 | 0 | 0 | 340 / 1 214 / 2 429 |
| 12k | likwidacja przy ~14,1k | | | | 0 | 0 | 0 | 291 / 1 214 / 2 429 |

**Stop pod dnem.** Stop chroni przed 14k i 12k, ale jeśli cena zejdzie tylko na chwilę pod stop i wróci, stop
zamyka pozycję tuż przed odbiciem:

| Stop | Zostaje po stopie | Dno 18k, potem 50k | Dno 16k, potem 50k | Dno 12k |
| --- | --- | --- | --- | --- |
| 19k | 444 | 444 (stop) | 444 (stop) | 444 |
| 18k | 356 | 356 (stop) | 356 (stop) | 356 |
| 17k | 269 | 3 075 | 269 (stop) | 269 |
| 16k | 181 | 3 075 | 181 (stop) | 181 |
| 15k | 93 | 3 075 | 3 070 | 93 |

**Podsumowanie planu:**
- **Dno 25–35k:** wynik nie gorszy niż hold, a przy 25k już lepszy. Bot kupuje mało, lewar do 1,1x, likwidacji
  praktycznie brak.
- **Dno 20–22k (scenariusz, w który wierzymy):** 2–3,5× wynik holda po powrocie do 50k (2 506–3 080 zamiast 1 214)
  i 2,4–3× przy 100k. Lewar na dnie 2–3x, likwidacja 30–40% niżej.
- **Dno 16–18k:** pozycja żyje (lewar 4–7,5x), a po powrocie do 50k wynik jest taki sam jak przy dnie 20k,
  jeśli stop jej nie zamknie.
- **Dno 14k i niżej:** bez stopu likwidacja, czyli 0 USD; hold ma wtedy 291–340. Ze stopem zostaje 93–444,
  zależnie od poziomu stopu.
- **Wybór stopu to wybór między ochroną a przetrwaniem „knota”.** Stop 18k zostawia 356 USD (−64% z 1 000), ale
  wyrzuca przy zejściu do 16–18k. Stop 16k zostawia 181 USD i przeżywa 17k. Stop 15k przeżywa nawet 16k, ale
  zostawia tylko 93 USD. Rozsądny środek: **16–17k**, czyli 15–20% pod dnem, na zamknięciu świecy D1, a nie na
  samym knocie.

Model jest uproszczony: sygnał co 2,5%, stop wypełniony dokładnie na swoim poziomie (bez poślizgu), funding 11%
rocznie. Przed prawdziwymi pieniędzmi plan ma przejść przez wersję na sucho.

#### 2x czy 3x?

Ten sam plan, różny tylko limit lewara. W każdej komórce: kapitał na dnie / po powrocie do 50k.

| Dno | 2x | 3x | Hold |
| --- | --- | --- | --- |
| 25k | 817 / 1 681 | 817 / 1 681 | 607 / 1 214 |
| 22k | 688 / 2 438 | 688 / 2 506 | 534 / 1 214 |
| 20k | 561 / 2 409 | 531 / 3 080 | 486 / 1 214 |
| 18k | 434 / 2 405 | 356 / 3 075 | 437 / 1 214 |
| 16k | 307 / 2 402 | 181 / 3 070 | 389 / 1 214 |
| 14k | 180 / 2 397 | **likwidacja** | 340 / 1 214 |
| 12k | 52 / 2 393 | **likwidacja** | 291 / 1 214 |
| Likwidacja | ~11,0k | ~13,9k | brak |

- Do ok. 22k oba limity dają to samo, bo limit 2x jeszcze nie ogranicza zakupów. 3x dokłada pozycję dopiero
  w ostatnich ~10% nad dnem.
- 3x zyskuje (+28% przy 50k) tylko wtedy, gdy cena naprawdę dojdzie do 20–21k. Przy dnie 22k różnica to +3%.
- 2x przeżywa bez stopu nawet 12k i po powrocie do 50k ma prawie ten sam wynik (2 393). 3x ginie przy 14,1k.
- Przy 2x stop może leżeć nisko (np. 12k) albo w ogóle zbędny przed 11k, więc znika problem wyrzucenia przez knot.
- Kompromis 2,5x: likwidacja ~12,9k; przy dnie 20k 2 775 po powrocie do 50k (+15% wobec 2x); przy 14k zostaje 82 USD,
  przy 12k likwidacja.
- Rachunek zakładu 3x wobec 2x: przy dnie ~20k zysk +671 USD (przy 50k); przy zejściu do 12–14k strata pozycji wartej
  po odbiciu ~2 400 USD. 3x opłaca się, jeśli szansa zejścia poniżej ~14k (po dojściu do 20k) jest mniejsza niż ok. 1 do 4.
- Zalecenie (2026-12-12): **2x** na start; 2,5–3x dopiero po wersji na sucho.

### 3.11 Dołek w strefie 30–40k, 20k tylko jako przetrwanie (2026-12-12)

Doprecyzowanie: BTC ~50k, ostatni dołek 41k. Dołka spodziewamy się gdzieś w strefie 30–40k (bez strzelania w
konkretny poziom); 20–22k to poziom, którego nie zakładamy — ma być bezpiecznym zapasem, nie celem zakupów.

Budżet do dna z części 3.7–3.10 zakładał dno 20k, więc wydawał większość pieniędzy przy 20–25k. Teraz dwa
osobne parametry (`scripts/accumulation/zone_plan.py`):
- **dno przetrwania 20k:** przy 20k konto może stracić najwyżej X% wpłat; każdy zakup jest wyceniany tym, ile
  straciłby do 20k, więc likwidacja zawsze leży niżej;
- **koniec strefy zakupów (cel):** poziomy liczone do 30k (albo 32,5k / 35k), nie do 20k, więc budżet idzie
  na 50k → 30k;
- opcjonalnie **baza (core):** % kapitału od razu przy pierwszym sygnale.

500 USD przy 50k, +500 przy 35k, limit 2x, kapitał przy 60k / 100k po danym dnie, [cena likwidacji]:

| Wariant | Dno 40k | Dno 35k | Dno 30k | Dno 25k | Dno 20k | Dno 17k |
| --- | --- | --- | --- | --- | --- | --- |
| dotychczasowy (dno 20k, −50%) | 541 / 649 | 1 088 / 1 277 | 1 341 / 1 894 | 1 954 / 3 251 | 3 038 / 5 513 [11,0k] | 3 033 / 5 507 [11,1k] |
| strefa → 30k, przetrwanie −50% | 573 / 761 | 1 153 / 1 484 | 1 871 / 3 230 | 1 865 / 3 224 | 1 859 / 3 219 [5,3k] | 1 856 / 3 216 [5,4k] |
| **strefa → 30k, przetrwanie −70%** | 602 / 866 | 1 215 / 1 677 | **2 219 / 4 122** | 2 222 / 4 139 | 2 214 / 4 131 [14,0k] | 2 209 / 4 126 [14,1k] |
| **ten sam, baza 20%** | 603 / 901 | 1 196 / 1 657 | 2 160 / 4 006 | 2 153 / 3 998 | 2 145 / 3 991 [13,7k] | 2 141 / 3 986 [13,8k] |
| strefa → 30k, przetrwanie −80% | 616 / 918 | 1 245 / 1 774 | 2 292 / 4 333 | 2 284 / 4 324 | 2 276 / 4 316 [15,6k] | 2 271 / 4 311 [15,7k] |
| strefa → 32,5k, przetrwanie −70% | 619 / 929 | 1 251 / 1 792 | 2 042 / 3 780 | 2 035 / 3 773 | 2 028 / 3 765 [13,5k] | 2 024 / 3 761 [13,6k] |
| strefa → 35k, przetrwanie −70% | 642 / 1 011 | 1 296 / 1 935 | 1 931 / 3 563 | 1 924 / 3 557 | 1 917 / 3 550 [13,2k] | 1 914 / 3 546 [13,3k] |
| hold spot (500 przy 50k + 500 przy 35k) | 600 / 1 000 | 1 457 / 2 429 | 1 457 / 2 429 | 1 457 / 2 429 | 1 457 / 2 429 | 1 457 / 2 429 |

Paczki w wariancie „strefa → 30k, przetrwanie −70%, baza 20%” (zakup na każdym poziomie 2,5%):

| Cena | Paczka | % kapitału | Lewar po | Likwidacja |
| --- | --- | --- | --- | --- |
| 50 000 (1. sygnał) | 123 USD (baza 100 + paczka 23) | 25% | 0,25x | brak |
| 48 750 → 35 000 | 23–31 USD za poziom | 5–7,5% | do 1x | brak |
| 35 000 | dopłata +500 USD | | 0,44x | brak |
| 34 100 → 30 000 | 175–193 USD za poziom | 20–25% | do 1,8x | 13 300 |
| poniżej 30 000 | 0 — budżet wydany, czekamy | | rośnie sam do 3x przy 20k | ~13 700 |

**Co oznaczają liczby w tabeli:** każda komórka to **kapitał konta** (BTC po danej cenie + gotówka, minus pożyczka)
po powrocie ceny do 60k / 100k — nie kwota zakupów. Przy dołku 40k dopłata przy 35k nie następuje, więc wpłacone jest
500 USD, przy 35k i niżej 1 000 USD. Rozbicie dla wariantu „strefa → 30k, −70%, baza 20%”:

| Dołek | Wpłacone | Wydane na BTC | Kupione BTC | Średnia cena | Gotówka | Przy 60k: BTC + gotówka = kapitał | Hold: BTC, przy 60k |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 40k | 500 | 342 | 0,0074 | 45 940 | 156 | 447 + 156 = 603 | 0,0100 → 600 |
| 35k | 1 000 | 493 | 0,0115 | 42 736 | 504 | 692 + 504 = 1 196 | 0,0243 → 1 457 |
| 30k | 1 000 | 1 599 | 0,0461 | 34 656 | −607 (pożyczka) | 2 768 − 607 = 2 160 | 0,0243 → 1 457 |

Przy dołku 35k dopłata przychodzi na samym dole i zostaje w gotówce, więc plan ma o połowę mniej BTC niż trzymanie.
Przy dołku 30k plan wydaje więcej, niż wpłacono (pożyczka ~600 USD), i ma prawie dwa razy więcej BTC.

**Wnioski:**
- Przy dołku **30k i niżej** wariant −70% daje ok. 1,5× wynik trzymania przy 60k i 1,6–1,7× przy 100k, a przeżywa
  nawet 17k (likwidacja ~14k). Dotychczasowy plan (dno 20k) przy dołku 30k wypada gorzej: 1 341 / 1 894.
- Przy dołku **35–40k** każdy wariant jest na poziomie trzymania albo gorzej (przy 35k: ok. 1 200–1 300 zamiast
  1 457 przy 60k). Trzymanie wydaje całe 1 000 USD od razu; plan trzyma rezerwę na 30k. Tego nie da się mieć
  jednocześnie: im wcześniej kończy się strefa (35k), tym lepiej przy płytkim dołku i gorzej przy 30k.
- **−70% na przetrwaniu** to rozsądny środek: −50% kupuje za mało, −80% zyskuje niewiele (+3–5%), a likwidacja
  podchodzi do 15,6k.
- **Baza 20%** prawie nic nie zmienia w wyniku (±3–4%), ale daje pozycję od pierwszego sygnału, gdyby cena od razu
  odbiła.
- Limit 2x przy zakupie praktycznie nie ogranicza (najwyżej 1,8x); ryzyko pilnuje dno przetrwania. Pod 30k lewar
  rośnie już tylko przez spadek ceny: 3x przy 20k.

### 3.12 Filtry, iteracja 1: bias wt1 wyższego interwału i odstępy (2026-12-12)

Checkpoint przed testem: tag `accumulation-checkpoint-2026-12-12` (commit `ecee525`) — reguły z części 5.

Baza: obecna reguła H4 > M15 > M5 −60/−50, odstęp 1%. Na nią (`AccumulationFilterBacktest`):
- **bias** = wt1 ostatniej zamkniętej świecy wyższego interwału (H8, H12, D1, D2, D3, W1; H6 nie ma w aplikacji)
  poniżej progu („wyższy interwał też nisko”) albo powyżej („kupuj dołki w trendzie wzrostowym”), progi ±25 / 0;
- **odstęp** między zakupami w cyklu: stały 0 / 1 / 2 / 3 / 5% albo k × ATR(14) z D1 (k = 0,5 … 2).

Dane: **Binance BTCUSDT M5 od 2017**. Lata **2018–2022 to nowe dane** — nic na nich nie wybierano. Miara jak w
siatce: przewaga nad DCA minus mediana 1000 losowych zestawów z tą samą liczbą zakupów w miesiącu, w pp.
Pełna tabela: `output/btc_accumulation_filters.csv`.

| Wariant | 2018–19 | 2020–21 | 2022 | 2023–24 | 2025–26 | Nowe dane (śr.) | Zakupy vs baza |
| --- | --- | --- | --- | --- | --- | --- | --- |
| **baza (−60/−50, 1%)** | +4,49 | +2,63 | +2,72 | +5,40 | +1,98 | **+3,28** | 100% |
| bias D1 < +25 (lekki) | +5,39 | +2,09 | +4,13 | +5,38 | +1,90 | +3,87 | ~85% |
| bias H12 < −25 | +6,12 | +4,06 | +3,57 | +5,67 | +1,74 | **+4,58** | ~80% |
| bias D1 < −25 | +6,87 | +3,67 | +3,79 | +4,79 | +1,90 | **+4,77** | ~60% |
| bias D2 < 0 | +6,31 | +2,97 | +4,12 | +4,52 | +1,10 | +4,47 | ~70% |
| bias D3 < −25 | +5,73 | +4,75 | +2,53 | +1,20 | +2,88 | +4,33 | ~45% |
| bias W1 < +25 | +4,37 | +3,58 | +2,72 | +1,28 | +1,02 | +3,55 | ~65% |
| bias D1 > 0 (trend) | +0,38 | +1,86 | +0,76 | +0,80 | +0,17 | +1,00 | ~30% |
| odstęp 0% (tylko 1 na okno) | +4,90 | +4,20 | +3,27 | +2,84 | +1,87 | +4,13 | ~145% |
| odstęp 3% | +4,79 | +3,32 | +2,12 | +3,28 | +2,31 | +3,41 | ~75% |
| odstęp 0,5 × ATR D1 | +5,35 | +3,10 | +2,66 | +4,07 | +2,44 | +3,70 | ~85% |
| odstęp 1 × ATR D1 | +4,66 | +3,32 | +1,85 | +3,21 | +2,13 | +3,28 | ~65% |

**Wnioski:**
- **Baza trzyma się na nowych danych:** +3,3 pp nad losowymi w 2018–2022 (dodatnia w każdym okresie). To pierwsze
  potwierdzenie reguły poza danymi, na których ją wybrano.
- **Bias „w trendzie” (wyższy interwał wysoko) psuje regułę:** zostaje 10–40% zakupów i przewaga znika. Dołki
  w silnym wzroście to nie są dobre momenty akumulacji.
- **Bias „wyższy interwał też nisko” pomaga na nowych danych:** H12 < −25 i D1 < −25 dają +1,3–1,5 pp (ok. +40%
  przewagi), sąsiednie progi i interwały idą w tę samą stronę (płaskowyż, nie szpilka). **Ale w 2023–26 nie
  pomagają** (D1 < −25: 4,79 i 1,90 wobec 5,40 i 1,98) — efekt może zależeć od rynku (2018–22 miały głębokie krachy).
- **Lekki filtr D1 < +25** wycina tylko ~15% zakupów (te przy wysokim D1) i daje mało: +0,6 pp na nowych danych,
  bez zmian w 2023–26. Odpowiada intuicji „±25 na D1 to już duży filtr” — dopiero −25 coś zmienia.
- **Odstępy prawie nic nie zmieniają.** Stałe 2–3% ≈ baza; ATR nie jest lepsze od stałego %. 0,5 × ATR minimalnie
  lepsze w 4 z 5 okresów (+0,4 pp). Brak odstępu (tylko 1 zakup na okno M15) wygrywa w 2018–22, ale wyraźnie
  przegrywa w 2023–24 — niestabilne. **1% zostaje.**
- Ocena dotyczy samego momentu zakupu (budżet miesięczny vs DCA). Wpływ na plan ze strefą i budżetem do dna
  (mniej alertów = większe paczki) jeszcze nie przeliczony. Okres 2018–22 jest teraz „zużyty” przez ten wybór.

**Kandydat do dalszego sprawdzenia:** bias H12 albo D1 wt1 < −25 (opcjonalny filtr), na planie ze strefą i na
pełnym cyklu. **Kolejna iteracja** (TODO.txt): stochastic jako bias, bandy (Bollinger / Keltner) na różnych
interwałach, dokumentacja masterminda (bias albo całe przeliczenia, odstępy).

### 3.13 Filtry D1 / H12 < −25 na planie ze strefą — prawdziwe alerty, okna 18 miesięcy (2026-12-12)

`AccumulationZoneFilterBacktest`: prawdziwe alerty kupna (baza albo z biasem) i sprzedaży (D1 > M15 > M5) z Binance
przepuszczone przez księgę wersji na sucho (plan z części 3.11: baza 20%, strata przy przetrwaniu −70%, limit 2x,
sprzedaż spłaca pożyczkę, funding). Poziomy względem ceny startu okna: koniec strefy −40%, przetrwanie −60%,
dopłata 500 USD przy −30% (jak 50k → 30k / 20k / 35k). Okna co kwartał od 2018-04, po 18 miesięcy (29 okien,
nakładają się). Porównanie: kapitał planu / trzymanie (500 USD na starcie + 500 tam, gdzie przyszła dopłata).

| Wariant | Kapitał / hold: średnio | mediana | najgorzej | BTC vs baza | Lepszy od bazy | Likwidacje |
| --- | --- | --- | --- | --- | --- | --- |
| **baza** | **0,839** | 0,851 | 0,290 | 1,000 | — | 0 |
| D1 < −25 | 0,793 | 0,823 | 0,225 | 0,895 | 4 z 29 | 0 |
| H12 < −25 | 0,839 | 0,863 | 0,260 | 0,965 | 12 z 29 | 0 |

**Wnioski o filtrach:** na planie ze strefą **filtr nie pomaga**. D1 < −25 daje o ~10% mniej BTC i wygrywa z bazą
tylko w 4 z 29 okien; H12 < −25 wychodzi na zero. Lepszy moment zakupu z części 3.12 (+1,3–1,5 pp przy budżecie
miesięcznym) nie przenosi się na ten plan: mniej alertów oznacza, że część spadku przechodzi bez zakupu, a plan nie
dokupuje powyżej ostatniego zakupu, więc po odbiciu tych poziomów już nie odrabia. **Zostaje baza bez filtra.**

**Ważniejszy wniosek o samym planie:** w przesuwanych oknach 2018–2026 plan ma średnio **84% wyniku trzymania**.
- Wygrywa (1,10–1,34× hold) w oknach, w które wpadł głęboki spadek: start 2018, 2019-07 … 2020-01, 2021-07 — wtedy
  budżet zostaje wydany nisko.
- Przegrywa wyraźnie (0,3–0,6× hold) w oknach samej hossy: 2019-01, 2020-04 … 2020-10, 2023 — plan kupuje 1–3
  razy i siedzi w gotówce, bo czeka na spadek, który nie przychodzi.
- Okno 2021-04 (start 58,7k, spadek do ~17,6k = −70%, czyli **pod poziomem przetrwania −60%**): kapitał 237 USD
  wobec 414 przy trzymaniu, do likwidacji zostało **2%**. Przebicie założonego poziomu przetrwania jest realne.

To zgodne z budową planu (część 3.11): to zakład na głęboki spadek. Startujemy przy ~47–50k po spadku z 126k, więc
okno nie zaczyna się „w środku hossy”, ale jeśli rynek od razu odbije, plan przegra z trzymaniem — tak jak w tych
oknach. Okna nakładają się i są na Binance, a dopłata i likwidacja liczone na świecach dziennych — to przybliżenie.

### 3.14 Wielkość bazy: 0 / 20 / 30 / 50 / 100% w tych samych 29 oknach (2026-12-12)

Ten sam test co 3.13 (prawdziwe alerty Binance bez filtra, księga wersji na sucho, okna 18 miesięcy), różna tylko
baza kupowana przy pierwszym alercie. Kapitał planu / trzymanie:

| Baza | Średnio | Mediana | Najgorsze okno | Najlepsze okno | Najbliżej likwidacji |
| --- | --- | --- | --- | --- | --- |
| 0% | 0,824 | 0,842 | 0,186 | **1,376** | 1% |
| **20% (obecnie)** | 0,839 | 0,851 | 0,290 | 1,341 | 2% |
| **30%** | 0,845 | **0,857** | 0,317 | 1,323 | 3% |
| **50%** | 0,849 | 0,847 | 0,372 | 1,280 | 5% |
| 100% | 0,873 | 0,874 | **0,514** | 1,216 | 11% |

Przykładowe okna (kapitał / hold):

| Okno | Co się działo | 0% | 20% | 30% | 50% | 100% |
| --- | --- | --- | --- | --- | --- | --- |
| 2020-01 | krach covid, potem hossa | 1,38 | 1,34 | 1,32 | 1,27 | 1,14 |
| 2022-04 | bessa 2022 | 1,01 | 0,99 | 0,98 | 0,81 | 0,77 |
| 2020-04 | sama hossa | 0,19 | 0,32 | 0,38 | 0,51 | 0,81 |
| 2023-10 | sama hossa | 0,37 | 0,47 | 0,52 | 0,61 | 0,85 |
| 2021-04 | spadek −70%, pod przetrwaniem | 0,57 | 0,57 | 0,57 | 0,57 | 0,58 |

**Wnioski:**
- Większa baza = wynik bliżej trzymania i mniejszy rozrzut: mniej traci w hossie (najgorsze okno 0,29 → 0,37 przy
  50%), mniej zyskuje przy głębokim spadku (najlepsze 1,34 → 1,28). Średnio różnice są małe (0,84 → 0,85).
- **Żadna baza nie bije trzymania średnio** w tych oknach — nawet 100% (0,87), bo pierwszy alert przychodzi zwykle
  później i wyżej niż start okna, a reszta budżetu dalej czeka na spadek.
- Większa baza oddala likwidację (budżet do dna jest liczony z bazą), w najgorszym oknie 2% → 5% przy 50%.
- **30%** to najlepsza mediana przy niemal tej samej szansie na duży zysk przy spadku; **50%** to wyraźnie mniejsza
  strata w hossie kosztem ~3–5 pkt w głębokim spadku (i −18 pkt w bessie 2022-04).

### 3.15 Wszystkie interwały, nasze i masterminda, na ostatniej hossie (2026-12-12)

`AccumulationTimeframeGridBacktest`: reguła zakupu (kontekst > okno > wejście) na trójkach z interwałów
wejście M5 / M10 / M15, okno M10 / M15 / M20 / M30 / H1, kontekst H1 / H2 / H3 / H4 / H8 / H12 / D1 (81 trójek),
progi kontekstu −50 / −60 / −70 i okna −40 / −50 / −60 (9 par, 729 wariantów). CRYPTO:BTCUSD 2022-07 → 2025-10
(cała ostatnia hossa); M10 / M20 / H3 składane z M5 tylko w kodzie badań (zgodne z eksportami TradingView).
Miara: pp nad losowymi, **średnia z 9 par progów** (płaskowyż, nie najlepszy pojedynczy próg). Pełne wyniki:
`output/btc_accumulation_timeframes.csv`, `output/btc_accumulation_timeframes_summary.txt`.

| Trójka | Hossa 22-07…25-10 | 22-07…23 | 24…25-10 | Zakupy / mies. | Binance 2018–19 | 2020–21 | 2022-01…06 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| **H8 > M10 > M5** | **+4,59** (1.) | +4,40 | +4,98 | 3,1 | **+5,38** | **+5,14** | +3,02 |
| H8 > M15 > M5 | +4,05 | +3,86 | +4,51 | 2,8 | +4,87 | +4,98 | +1,61 |
| H4 > M20 > M10 | +4,04 | +3,90 | +4,33 | 4,3 | +4,29 | +3,47 | +1,68 |
| H4 > M15 > M10 | +3,98 | +3,78 | +4,41 | 4,8 | +4,37 | +3,69 | +1,92 |
| H12 > M10 > M5 | +3,94 | +3,85 | +4,28 | 1,9 | +6,54 | +4,54 | +6,25 |
| **H4 > M15 > M5 (obecna)** | **+3,92** (6.) | +3,72 | +4,38 | 4,8 | +4,00 | +3,53 | +1,88 |
| H4 > M10 > M5 | +3,87 | +3,72 | +4,24 | 5,4 | +4,34 | +3,92 | +3,27 |
| H3 > M20 > M5 | +3,63 | +3,44 | +4,18 | 4,7 | +3,60 | +2,96 | +1,65 |
| D1 > M15 > M5 | +2,33 | +2,24 | +2,57 | 1,0 | +6,60 | +3,08 | +5,83 |
| H1 > M10 > M5 | +1,74 | +1,75 | +1,67 | 10,7 | +1,53 | +2,03 | +1,72 |

**Wnioski:**
- **Reguła działa na prawie każdej trójce:** 81 z 81 trójek dodatnich, w ogromnej większości we wszystkich 9 parach
  progów i w obu połowach hossy. To cecha samej reguły, nie jednego ustawienia.
- **Najlepszy kontekst: H4–H8**, H3 trochę słabszy, H12 i D1 świetne w bessach 2018–22, ale z rzadkimi zakupami
  i słabsze w hossie (zależne od rynku), **H1 i H2 najsłabsze**.
- **Okno: M10–M20 najlepsze**, M30 słabsze, H1 jako okno wyraźnie słabe.
- **Wejście: M5 i M10 podobnie**, M15 trochę słabiej. Teza masterminda o szumie M5 w tej regule się nie potwierdza
  (inna strategia), ale jego **M10 jako okno** wypada lepiej niż nasze M15.
- **Kandydat: H8 > M10 > M5** — 1. na hossie (+4,59 vs +3,92 obecnej), na Binance 2018–22 lepszy od obecnej we
  wszystkich trzech okresach (+1,1…+1,6 pp), 3 zakupy w miesiącu zamiast 4,8. Ostrożniej: **H4 > M10 > M5**
  (tylko okno M10 zamiast M15) — na hossie równy obecnej, na Binance lepszy we wszystkich okresach.
- Zastrzeżenia: hossa 2022–25 pokrywa się z okresami, na których wybierano obecną regułę; 81 trójek to dużo prób,
  więc samo 1. miejsce coś mówi dopiero razem z Binance. **Przed zmianą trzeba sprawdzić kandydata na planie ze
  strefą** (jak 3.13: filtry z mniejszą liczbą alertów tam nie pomagały). M10 nie ma w aplikacji — na żywo trzeba
  by go składać z M5 w samej wersji na sucho albo dodać interwał (migracja CHECK-ów na prodzie).

### 3.16 Interwały sprzedaży dopasowane do nowych zakupów (2026-12-12)

Ta sama siatka co w 3.15, strona sprzedaży (lustro): wejście M5 / M10 / M15, okno M10 … H1, kontekst H4 / H8 / H12 /
D1 / D2 / D3, progi kontekstu +30 / +40 / +50 i okna +30 / +40 / +50. Miara: pp nad losowymi przy sprzedaży
(ile drożej niż sprzedaż równomierna), średnio z 9 par. `-Dexec.args=sell`, wyniki
`output/btc_accumulation_timeframes_sell*.{csv,txt}`.

| Trójka sprzedaży | Hossa 22-07…25-10 | 22-07…23 | 24…25-10 | Sprzedaże / mies. | Binance 2018–19 | 2020–21 | 2022 I–VI |
| --- | --- | --- | --- | --- | --- | --- | --- |
| **H12 > M15 > M5** | **+3,74** (1.) | +3,25 | +3,87 | 6,4 | +8,38 | +5,05 | +3,35 |
| **H12 > M10 > M5** | +3,72 | +3,38 | +3,83 | 6,6 | **+8,78** | +4,95 | +3,35 |
| H12 > M20 > M10 | +3,73 | +3,12 | +3,89 | 5,9 | +8,69 | +4,51 | +3,20 |
| D1 > M10 > M5 | +3,27 | +3,34 | +3,26 | 4,7 | +7,62 | +5,01 | **+4,24** |
| **D1 > M15 > M5 (obecna)** | +3,24 (11.) | +3,17 | +3,26 | 4,6 | +7,18 | +5,01 | +4,06 |
| H8 > M10 > M5 | +2,87 | +3,22 | +2,78 | 8,8 | +6,18 | +4,80 | +1,82 |

**Wnioski:** sprzedaż lubi wolniejszy kontekst niż zakup — **H12** jest najlepszy na hossie i w 2018–19, D1 równy
w 2020–21 i lepszy w I poł. 2022; okno M10–M20 (jak przy zakupie). Para do nowych zakupów: **H12 > M10 > M5**
(próg ok. +40…+50), ostrożniej **D1 > M10 > M5** (tylko okno M10 zamiast M15, najbardziej równy we wszystkich
okresach). W planie ze strefą sprzedaż tylko spłaca pożyczkę, więc jej jakość waży mniej niż przy zakupach.

### 3.17 Dynamiczne dostrajanie parametrów (walk-forward), jak u masterminda i z oknem kroczącym (2026-12-12)

`AccumulationWalkForwardBacktest`: 729 wariantów zakupu z 3.15 policzonych raz; przed każdym miesiącem (1 / 3 / 6
miesięcy wstecz — jak mastermind) albo przed każdym dniem (okno 14 / 30 / 60 / 90 / 180 dni wstecz) wybierany
jest wariant, który w oknie kupował najtaniej względem średniej ceny (min. 2 zakupy), i grane są tylko jego zakupy
z następnego miesiąca / dnia. **Wybór wyłącznie z danych sprzed** — to prawdziwy walk-forward. A: najlepszy
wariant; B: najlepsza trójka (średnia ze wszystkich jej progów), grana na środkowych progach −60/−50.
Sklejone zakupy ocenione jak każdy stały wariant (pp nad losowymi), CRYPTO:BTCUSD hossa 2022-07 → 2025-10.
Pełna tabela: `output/btc_accumulation_walkforward.txt`.

| Strategia | Hossa | 22-07…23 | 24…25-10 | Zakupy / mies. | Zmiany wyboru / mies. | Różnych wyborów |
| --- | --- | --- | --- | --- | --- | --- |
| stały H8 > M10 > M5 −50/−50 (wybrany na tych danych) | **+5,32** | +5,01 | +5,90 | 4,5 | 0 | 1 |
| **stały H4 > M15 > M5 −60/−50 (obecny)** | **+4,68** | +4,63 | +4,33 | 4,7 | 0 | 1 |
| co miesiąc, 1 mies. wstecz (mastermind), A | +3,99 | +4,36 | +2,99 | 3,4 | 1,0 | 38 |
| co miesiąc, 1 mies. wstecz, B | +3,74 | +3,30 | +4,73 | 3,6 | 1,0 | 30 |
| co miesiąc, 3 mies. wstecz, B | +2,87 | +2,75 | +3,27 | 2,1 | 0,8 | 24 |
| co dzień, 14 dni wstecz, A | +1,26 | +1,01 | +2,02 | 5,7 | 9,5 | 241 |
| co dzień, 30 dni wstecz, B | +3,19 | +3,11 | +3,63 | 3,4 | 6,1 | 71 |
| co dzień, 60 dni wstecz, A | +3,72 | +4,02 | +3,04 | 2,2 | 3,7 | 110 |
| co dzień, 180 dni wstecz, B | +3,03 | +2,95 | +3,17 | 1,6 | 1,9 | 33 |

**Wnioski:**
- **Każde dynamiczne dostrajanie przegrywa ze stałym ustawieniem**, także z obecnym H4 > M15 > M5 (+4,68), które
  było wybrane na innych latach. Najlepsze dynamiczne (miesięczne jak u masterminda) +3,99; okno kroczące 30 dni
  +2,7…+3,2; krótkie okno 14 dni najgorsze (+1,3).
- Przyczyna: przy akumulacji jeden wariant daje 3–5 zakupów w miesiącu — za mało, żeby z jednego miesiąca ocenić,
  który jest lepszy. Wybór goni szum: 30–240 różnych wariantów, zmiana co kilka dni, skłonność do wariantów z
  pojedynczymi skrajnymi zakupami (mniej zakupów w miesiącu). „Tani w poprzednim miesiącu” nie przechodzi na kolejny.
- To zgodne z tym, co pisze sam mastermind („proste, surowe rozwiązania działają lepiej”) i z różnicą skali:
  jego mean reversion ma 50–200 transakcji miesięcznie, więc tam miesiąc danych wystarcza; u nas nie. **Dla
  akumulacji: stały, stabilny wariant (płaskowyż), sprawdzany co jakiś czas na nowych danych — bez dostrajania
  w locie.** Dynamiczne dostrajanie zostaje do projektu masterminda (`docs/mastermind-intraday-research.md`).
- Uczciwie: H8 > M10 > M5 był wybrany na tych samych danych (in-sample), więc jego +5,32 to górna granica;
  porównanie z obecnym (+4,68) jest bezstronne. Na Binance 2018–22 walk-forward nie był jeszcze liczony.

### 3.18 Nowa para interwałów na planie ze strefą — 29 okien, baza 30% (2026-12-12)

Jak 3.13–3.14 (prawdziwe alerty Binance przez księgę wersji na sucho, okna 18 miesięcy, poziomy względem ceny
startu, baza 30%), różne tylko pary zakup / sprzedaż. `-Dexec.args=pairs`.

| Para (zakup / sprzedaż) | Kapitał / hold: średnio | mediana | najgorzej | najlepiej | BTC vs obecna | Lepsza od obecnej | Najbliżej likwidacji |
| --- | --- | --- | --- | --- | --- | --- | --- |
| **obecna** H4>M15>M5 −60/−50 / D1>M15>M5 +40/+40 | 0,845 | 0,857 | 0,317 | 1,323 | 1,000 | — | 3% |
| **nowa** H8>M10>M5 −50/−50 / H12>M10>M5 +50/+40 | 0,847 | 0,860 | 0,315 | 1,348 | 0,981 | 12 z 29 | **16%** |
| tylko nowy zakup / D1>M15>M5 | 0,846 | 0,849 | 0,315 | 1,397 | 0,972 | 14 z 29 | 3% |
| ostrożna H4>M10>M5 / D1>M10>M5 | 0,832 | 0,774 | 0,318 | 1,406 | 0,971 | 9 z 29 | 5% |

**Wnioski:** na planie ze strefą nowa para **wychodzi na remis** z obecną (0,847 vs 0,845, BTC −2%, lepsza w 12
z 29 okien). Lepszy moment zakupu z 3.15 (+0,7 pp nad losowymi) się nie przenosi — tak jak filtry w 3.13: wielkość
zakupów wyznaczają poziomy ceny, nie dokładna świeca. Jedyna wyraźna różnica: w oknie krachu 2021-04 nowa para
była dalej od likwidacji (16% vs 3%, kapitał 0,65 vs 0,57 holdu) — pojedyncze okno, za mało na wniosek.
**Decyzja: wersja na sucho zostaje na obecnej parze** (bez składania M10 w aplikacji); nowa para zostaje jako
wariant do obserwacji (`output/btc_best_h8_m10_m5_sell_h12_m10_m5.pine`).

### 3.19 Ile alertów dają obie pary (2026-12-12)

CRYPTO:BTCUSD, sygnały reguły (przed decyzją księgi, czyli także te, które plan pominie):

| | Obecna H4>M15>M5 / D1>M15>M5 | Nowa H8>M10>M5 / H12>M10>M5 |
| --- | --- | --- |
| Hossa VII 2022 – X 2025: zakupy / strefy zakupu | 4,7 / 3,1 na mies. (14% stref bez zakupu) | 4,5 / 2,2 na mies. (3%) |
| Hossa: sprzedaże / strefy sprzedaży | 4,7 / 1,3 na mies. | 5,3 / 1,8 na mies. |
| XI 2025 – XII 2026 (spadek): zakupy / strefy | 5,6 / 3,5 na mies. | 8,2 / 2,8 na mies. |
| XI 2025 – XII 2026: sprzedaże / strefy | 3,0 / 1,0 na mies. | 2,8 / 1,2 na mies. |
| Wiadomości w Telegramie (sygnały + otwarcie i zamknięcie stref) | ok. 18 na mies. | ok. 18–19 na mies. |

Transakcji jest mniej niż sygnałów: plan pomija zakupy powyżej ostatniego zakupu i poniżej 10 USD, a sprzedaż
wykonuje tylko przy pożyczce do spłaty.

### 3.20 Risk management: dokładki w mocnym spadku i „limit zagrań od ostatniego TP” (2026-12-12)

**Dokładki obecnego planu w mocnym spadku** (księga wersji na sucho, baza 30%, alert co 3–4% spadku, 4 dni między
alertami; 500 USD + 500 przy 35k):

| Cena | Zakup | % kapitału | BTC razem | Śr. cena | Lewar | Likwidacja |
| --- | --- | --- | --- | --- | --- | --- |
| 47 000 | 174 USD (baza 150) | 34,9% | 0,0037 | 47 000 | 0,35x | brak |
| 45 500 → 36 500 | 32 → 55 USD | 6,5% → 12,6% | 0,0106 | 42 610 | 0,89x | brak |
| 35 000 | dopłata +500, zakup 228 USD | 24,8% | 0,0171 | 39 711 | 0,65x | brak |
| 33 800 → 30 000 | 197 → 255 USD | 22% → 33% | 0,0468 | 34 610 | 1,80x | 13 535 |
| 28 500 / 26 000 | 0 (budżet wykorzystany / limit 2x) | — | 0,0468 | 34 610 | 2,07x przy 26k | ~13 600 |

**Pomysł użytkownika — limit zagrań od ostatniego TP** (`-Dexec.args=waves`): po każdej sprzedaży nowa fala może
kupić najwyżej N razy (każdy zakup = równa część gotówki na pozostałe zagrania, **bez lewara**), potem czeka;
najbliższy alert sprzedaży zamyka falę — całość albo 50% **wszystkich posiadanych BTC** (raz na falę; druga
połowa zostaje i przechodzi do następnej fali, więc to nie jest stały core), zawsze albo tylko z zyskiem. Każdy
zakup = gotówka / pozostałe zagrania, więc przy N=3 cała gotówka fali idzie w trzech zakupach. Te same alerty (H4>M15>M5 / D1>M15>M5), okna i wpłaty co plan ze strefą. Kapitał / hold:

| Wariant | Średnio | Mediana | Najgorzej | Najlepiej | Lepszy od planu | Najgorsze obsunięcie | Fale ze stratą |
| --- | --- | --- | --- | --- | --- | --- | --- |
| plan ze strefą (baza 30%, lewar do 2x) | 0,845 | **0,857** | 0,317 | 1,323 | — | **95%** | — |
| N=3, zamknij całość zawsze | 0,782 | 0,704 | 0,251 | 1,437 | 15 z 29 | 69% | 18% |
| N=5, zamknij całość zawsze | 0,753 | 0,655 | 0,174 | 1,425 | 13 z 29 | 68% | 17% |
| N=8, zamknij całość zawsze | 0,735 | 0,606 | 0,139 | 1,628 | 13 z 29 | 67% | 15% |
| **N=3, sprzedaj 50% zawsze** | **0,856** | 0,805 | **0,483** | 1,409 | **17 z 29** | **70%** | 28% |
| N=3, sprzedaj 50% tylko z zyskiem | 0,836 | 0,793 | 0,474 | 1,225 | 20 z 29 | 72% | 0% |
| N=5, sprzedaj 50% zawsze | 0,804 | 0,714 | 0,333 | 1,415 | 16 z 29 | 69% | 29% |

Wybrane okna (kapitał / hold): krach i hossa 2019-10: plan 1,31, N=3 50% 0,48, N=3 całość 0,25; bessa 2021-04
(spadek −70%): plan 0,57 (2% od likwidacji), N=3 50% 1,15, N=3 całość 1,26; bessa 2022-04: plan 0,98, N=3 50% 1,41.

**Wnioski:**
- **Limit zagrań to prawdziwe zarządzanie ryzykiem:** najgorsze obsunięcie 67–72% zamiast 95%, bez lewara i bez
  likwidacji; w bessach (2021–22) 1,1–1,6× hold, gdzie plan ze strefą ledwo przeżył.
- **Koszt: hossa.** Zamknięcie całości na pierwszym TP wyrzuca z rynku na resztę wzrostu (2019–20: 0,15–0,3 holdu
  wobec 1,3 planu). Dlatego pełne zamykanie przegrywa średnio (0,74–0,78).
- **Najlepszy kompromis: N=3 i sprzedaż 50% raz na falę** (druga połowa przechodzi dalej): średnio 0,856 (≥ plan), najgorsze
  okno 0,48 zamiast 0,32, obsunięcie 70% zamiast 95%, lepszy od planu w 17 z 29 okien. Mniejsze N jest lepsze
  (pieniądze pracują wcześniej); „tylko z zyskiem” zmniejsza straty fal, ale nie poprawia wyniku.
- To zestaw inny niż plan ze strefą (spot zamiast lewara, sprzedaż w każdej fali), więc do decyzji, czy zastąpić
  nim plan w wersji na sucho, czy prowadzić obok. Wersja na sucho na razie bez zmian.

### 3.21 Fale zakotwiczone w pierwszym sygnale: all in przy −30%, przetrwanie −50%, mocna redukcja na TP (2026-12-12)

Pomysł użytkownika (`-Dexec.args=anchored`): po sprzedaży czekamy na sygnał kupna; **pierwszy sygnał wyznacza
poziomy** — do −30% od niego cały kapitał fali rozkładany na poziomy co 2,5% (przy −30% all in, niżej bez
zakupów), konto ma przeżyć −50%. Pierwszy alert sprzedaży po zakupach mocno redukuje pozycję (50 / 75 / 100%
wszystkich BTC) i kończy falę. Spot bez lewara albo lewar do 2x (budżet do dna z przetrwaniem −50%, przy nim
zostaje 20% kapitału fali). Te same okna, alerty i wpłaty. Dla porównania też płytsze „all in”. Kapitał / hold:

| Wariant | Średnio | Mediana | Najgorzej | Najlepiej | Lepszy od planu | Najgorsze obsunięcie |
| --- | --- | --- | --- | --- | --- | --- |
| plan ze strefą (baza 30%) | 0,845 | 0,857 | 0,317 | 1,323 | — | 95% |
| N=3, sprzedaj 50% (3.20) | **0,856** | 0,805 | **0,483** | 1,409 | 17 z 29 | 70% |
| kotwica, spot, all in −30%, TP −50% | 0,705 | 0,625 | 0,175 | 1,427 | 8 z 29 | 62% |
| kotwica, spot, all in −30%, TP −100% | 0,693 | 0,634 | 0,128 | 1,516 | 8 z 29 | **58%** |
| kotwica, lewar 2x, all in −30%, TP −100% | 0,619 | 0,605 | 0,132 | 1,212 | 11 z 29 | 97% |
| kotwica, spot, all in −20%, TP −50% | 0,731 | 0,643 | 0,208 | 1,309 | 12 z 29 | 66% |
| kotwica, spot, all in −10%, TP −50% | 0,762 | 0,685 | 0,289 | 1,228 | 14 z 29 | 69% |

**Wnioski:** zakotwiczone fale przegrywają z obu poprzednimi wariantami. Większość fal między dwoma TP to spadki
dużo płytsze niż 30%, więc budżet rozłożony do −30% jest w chwili TP wydany tylko w małej części — pieniądze
czekają, a mocna redukcja na TP wyrzuca z rynku na resztę wzrostu (2019–20: 0,13–0,3 holdu). Płytsze „all in”
pomaga (−10%: 0,76), ale nie dogania N=3 + 50% (0,86). Plusy: najniższe obsunięcie (58% przy spocie i pełnej
redukcji) i bardzo dobre bessy (2021-04: 1,4–1,5 holdu). Lewar tu szkodzi (97% obsunięcia, 0,62). **Najlepszy
z badanych wariantów zarządzania ryzykiem zostaje N=3 + sprzedaż 50% (3.20).**

### 3.22 Najlepsze progi miesiąc po miesiącu: czy układają się w linię? (2026-12-12)

Pytanie użytkownika: zaczynając od najlepszej pary (zakup H8>M10>M5 −50/−50, sprzedaż H12>M10>M5 +50/+40), w każdym
miesiącu hossy 2022-07 → 2025-10 znaleźć najlepsze progi w pobliżu (±15 co 5, 49 kombinacji na stronę) i sprawdzić,
czy te miesięczne optima tworzą schemat (`AccumulationMonthlyOptimaBacktest`). Ocena miesiąca: punkty nad medianą
300 losowych zestawów sygnałów z tego miesiąca. Środek płaskowyżu = średnia progów 10 najlepszych kombinacji.

| Próg | Obecny | Średnie optimum | Rozrzut | Podobieństwo do poprz. miesiąca | Ze zwrotem poprz. mies. | Ze zwrotem bieżącego mies. |
| --- | --- | --- | --- | --- | --- | --- |
| zakup, kontekst H8 | −50 | −47,1 | 8,3 | 0,07 | −0,22 | 0,34 |
| zakup, okno M10 | −50 | −48,4 | 5,0 | −0,01 | −0,09 | 0,25 |
| sprzedaż, kontekst H12 | +50 | +50,3 | 8,9 | 0,20 | 0,05 | **0,47** |
| sprzedaż, okno M10 | +40 | +39,8 | 4,5 | 0,15 | −0,26 | 0,07 |

**Wnioski:** miesięczne optima **nie układają się w linię** — skaczą po całej siatce, a z poprzednim miesiącem łączy
je 0,0–0,2 (przy ~37 miesiącach przypadek sięga ±0,32). Ze zmiennością i zwrotem poprzedniego miesiąca też nic
pewnego. Średnia z optimów trafia za to niemal dokładnie w obecne progi — to potwierdza, że stałe ustawienie siedzi
w środku chmury, a nie na jej brzegu. Obecne progi są w górnej ćwiartce w 12 z 34 miesięcy przy zakupie i 9 z 37 przy
sprzedaży: w pojedynczym miesiącu prawie zawsze jest coś lepszego, ale co innego za każdym razem. Jedyny wyraźny
związek: w mocnych miesiącach lepiej sprzedawać wyżej (0,47), ale tego nie wiadomo przed miesiącem. W miesiącu jest
1–12 sygnałów, więc pojedyncze optimum to głównie szum — ten sam powód, dla którego przegrało dostrajanie z 3.17.
Wykres: artefakt „Miesięczne optima parametrów”; Pine z sygnałami optimów po fakcie
`output/btc_monthly_optima_h8_m10_m5_sell_h12_m10_m5.pine` (do nałożenia na stałe progi).

### 3.23 Trzeci wariant na interwałach masterminda: ile alertów miesięcznie (2026-12-12)

Ta sama reguła wt1 (kontekst > okno > wejście, sprzedaż lustrzanie) na jego interwałach „dziennych setupów” M10–H1:
kontekst H1/M30/M20, okno M10…M30, wejście M5 lub M10, progi −50…−20 (sprzedaż te same z +), odstęp 1% lub bez
(`AccumulationMastermindTimeframesBacktest`, `output/btc_accumulation_mastermind_timeframes.csv`). Hossa 2022-07 →
2025-10; jakość jak zawsze — nad medianą 300 losowych zestawów, pakiet dopasowany do liczby sygnałów wariantu.
Alerty = zakupy + sprzedaże na miesiąc (on liczy transakcje; jego 50–200).

| Wariant | Alerty / mies. | 2026 / mies. | Zakup nad los. | Sprzedaż nad los. |
| --- | --- | --- | --- | --- |
| obecna najlepsza H8>M10>M5 / H12>M10>M5 | 9,8 | 10,9 | **+4,53** | **+3,47** |
| na sucho H4>M15>M5 / D1>M15>M5 | 9,4 | 8,6 | +4,24 | +3,07 |
| H1>M10>M5 −50/−50, odstęp 1% | 35 | 37 | +1,82 | +1,26 |
| **H1>M10>M5 −50/−50, bez odstępu** | **53** | 60 | **+1,91** | +1,30 |
| H1>M15>M5 −40/−40, bez odstępu | 70 | 77 | +1,45 | +1,07 |
| H1>M10>M5 −40/−40, bez odstępu | 86 | 94 | +1,48 | +1,03 |
| M30>M15>M5 −50/−50, 1% | 63 | 63 | +1,24 | +0,78 |
| M20>M10>M5 −50/−50, 1% | 97 | 97 | +0,88 | +0,72 |
| H1>M10>M5 −30/−30, bez odstępu | 118 | 125 | +1,18 | +0,73 |
| M30>M10>M5 −30/−30, bez odstępu | 173 | 179 | +0,74 | +0,54 |
| M20>M10>M5 −20/−20, bez odstępu | 275 | 281 | +0,52 | +0,36 |

**Wnioski:** jego zakres 50–200 łatwo osiągnąć — wystarczy kontekst H1 i progi −50…−30 bez odstępu, albo M30/M20
jako kontekst. Każdy wariant jest nadal lepszy od losowego, ale przewaga na sygnał spada 2–8× wobec swingowej pary,
i to tym mocniej, im więcej alertów (płytsze progi, niższy kontekst). Najlepszy w jego zakresie: **H1 > M10 > M5
−50/−50 bez odstępu, ~53 alerty/mies., +1,9 / +1,3 pp** — kontekst H1 wygrywa z M30 i M20 przy każdej liczbie alertów,
zgodnie z jego „M10–H1 = dzienne setupy”. Liczby w 2026 (spadki) są takie same jak w hossie, więc to częstotliwość
samego wskaźnika, nie fazy rynku. Zastrzeżenie: „nad losowymi” mierzy cenę zakupu względem DCA, a nie wynik transakcji
z TP/SL jak u niego — do porównania z jego +20–40% miesięcznie trzeba by policzyć te alerty jako transakcje
(wejście, wyjście na sygnale przeciwnym / TP, SL w %), to osobny krok projektu masterminda.

### 3.24 Najlepsze parametry z kontekstem (biasem) H1 (2026-12-12)

Siatka na kontekście H1 (`AccumulationH1BiasGridBacktest`, `output/btc_accumulation_h1_bias_grid.csv`): okno
M10/M15/M20/M30, wejście M5 (i M10 pod M20/M30), progi kontekstu i okna −30…−70 co 10, odstęp 0/1%, zakup i sprzedaż —
600 wariantów. Wybór na 2023–24 (IS), sprawdzenie na 2025-01 → 2026-11 (OOS), jak w pierwszej siatce; ranking po
płaskowyżu (średnia wariantu i sąsiadów ±10), pakiet dopasowany do liczby sygnałów.

- **Wszystkie 600 wariantów jest nad losowymi także na OOS** (25/25 w każdej rodzinie). Rodziny okna/wejścia różnią się
  mało (zakup OOS +0,9…+1,3, sprzedaż +1,4…+1,7) — liczy się głównie próg kontekstu.
- **Głębszy próg kontekstu H1 = mniej alertów i lepszy IS**, ale przy zakupie OOS już nie rośnie:

| Próg kontekstu H1 | Zakupy/mies. | Zakup IS | Zakup OOS | Sprzedaże/mies. | Sprzedaż IS | Sprzedaż OOS |
| --- | --- | --- | --- | --- | --- | --- |
| −30 / +30 | 24 | +1,20 | +0,94 | 31 | +0,96 | +1,13 |
| −40 / +40 | 20 | +1,42 | +0,96 | 26 | +1,08 | +1,30 |
| −50 / +50 | 15 | +1,70 | +1,23 | 20 | +1,26 | +1,40 |
| −60 / +60 | 10 | +2,37 | +1,26 | 14 | +1,25 | +1,65 |
| −70 / +70 | 5 | +3,15 | +1,15 | 8 | +1,38 | +2,30 |

- Najlepszy płaskowyż IS zakupu to brzeg siatki, H1>M10>M5 −70/−70 z odstępem 1% (3 alerty/mies., IS +3,2), ale na
  OOS +1,1 — tyle co płytsze. **Wybór zakupu: H1>M10>M5 −50/−50 bez odstępu** (~22/mies., IS +1,81, płaskowyż +1,91,
  OOS +1,46 — najlepszy OOS w swojej częstotliwości i ten sam, który wygrał w 3.23).
- Sprzedaż korzysta z głębokich progów w obu okresach: **H1>M10>M5 +60/+70 z odstępem 1%** (~9/mies., OOS +2,19) albo,
  gdy liczy się częstotliwość, +50/+60 (~17/mies., OOS +1,46). Najlepsze są na brzegu siatki (+70), ale dalej to już
  2–4 alerty miesięcznie, czyli powrót do swingu.
- Razem ~30–40 alertów/mies. Do jego 50–200 trzeba zejść z progami (np. zakup −40/−50 bez odstępu, ~31/mies.,
  OOS +1,06; sprzedaż +40/+40, ~30/mies., OOS +1,20) — każdy alert jest wtedy słabszy.
- Dla porządku: swingowe H4>M15>M5 na tych samych okresach miało OOS +2,04 przy ~5 zakupach/mies. Kontekst H1 daje
  więcej alertów, ale każdy jest słabszy; to materiał dla projektu masterminda (transakcje z TP/SL), nie zamiennik
  akumulacji.

### 3.25 Zakup ×2 po dywergencji byczej na H4 (2026-12-13, branch `accumulation-h4-divergence`)

Pomysł z TODO: gdy drugi dołek H4 potwierdzi dywergencję byczą, kupować dwa razy więcej. Reguła wersji na sucho
(H4>M15>M5 −60/−50, sprzedaż D1>M15>M5 +40/+40); każdy zakup w ciągu K świec H4 po potwierdzeniu dywergencji ma
paczkę ×2 (`AccumulationLedger.buy(price, at, packetMultiplier)`, tylko do badań). Dywergencja jak na produ
(`WavetrendDivergenceDetector`: wt1, piwoty 5/1, drugi dołek niżej cenowo i wyżej na wt1, 2–100 świec), potwierdzona
na zamknięciu świecy po dołku — liczą się tylko zakupy po nim. Filtry: dowolna / 2. dołek < −60 / oba < −60 /
oba < −50; K = 1, 2, 3, 6, 12. Binance 2017 → 2026-11 (`AccumulationDivergenceBacktest`,
`output/btc_accumulation_divergence.csv` i `.txt`). Kontrola: podwojenie tylu samo losowych zakupów (sygnały 1000
losowań w każdym okresie, pieniądze 200).

- **Mało zakupów do podwojenia**: 117 dywergencji byczych H4 w 8,5 roku (32 z 2. dołkiem < −60), a po potwierdzeniu
  przypada tylko 5–79 z 500 zakupów. Reguła kupuje przed dołkiem (w spadający nóż), a cykl kończy się 3 świece H4 po
  nim, więc po potwierdzeniu zostaje niewiele okazji.
- **Sygnały: bez przewagi, raczej gorzej.** Podwojenie zmienia przewagę nad DCA o 0…−0,8 pp; w 2023–24 gorzej niż
  99% losowych podwojeń. Po potwierdzeniu cena już odbiła, więc te zakupy są droższe niż te z samego dołka.
- **Pieniądze (plan ze strefą, 29 okien): bez zmian** — kapitał/hold 0,841–0,848 wobec 0,845, lepszy w 2–8 z 29 okien.
- **Wniosek: nie wdrażać.** Dywergencja potwierdza się za późno, żeby zwiększać zakupy. Możliwy następny krok:
  dywergencja „w trakcie” — cena już poniżej poprzedniego dołka, a wt1 H4 wyżej niż przy nim (znane bez czekania na
  potwierdzenie), wtedy zakupy ×2.

Pine: `output/btc_accumulation_h4_divergence.pine` (`AccumulationDivergencePineExport`) — zakupy i sprzedaże wersji
na sucho, pomarańczowy romb „×2” nad świecą przy podwojonych zakupach (2. dołek < −60, 12 świec), fioletowe „D” przy
każdej dywergencji byczej H4 (CRYPTO:BTCUSD od 2022-04: 271 zakupów, 21 podwojonych, 61 dywergencji).

### 3.26 Szybki czy wolny spadek: jak akumuluje plan ze strefą (2026-12-13)

Plan zakłada spadek ~50k → dno 20–25k w 3–4 miesiące. Paczki zależą jednak od poziomów ceny, nie od czasu — krótszy
spadek zmienia tylko liczbę sygnałów po drodze. Sprawdzone na prawdziwych spadkach BTC 2018–2026 (Binance), każdy od
szczytu z poziomami względem niego (strefa −40%, przetrwanie −60%, +500 przy −30%, baza 30%, 2x), obie strategie
(`AccumulationCrashSpeedBacktest`, `output/btc_accumulation_crash_speed.txt`). Średnia = cena zakupów (bez sprzedaży).

| Spadek | Dni, głębokość | Zakupy H4 / H8 | Śr. zakupu vs szczyt (H4 / H8) | Lewar na dnie | Kapitał / hold 90 dni po dnie (H4 / H8) |
| --- | --- | --- | --- | --- | --- |
| II–III 2020 (covid) | 27, −54% | 12 / 9 | −34% / −34% | 2,6x | 1,26 / 1,19 |
| XI–XII 2018 | 38, −51% | 11 / 14 | −33% / −33% | 2,4x | 1,23 / 1,22 |
| XI 2022 (FTX) | 16, −26% | 8 / 8 | −15% / −18% | 0,8x | 1,11 / 1,13 |
| XI 2021–I 2022 | 75, −48% | 13 / 15 | −32% / −30% | 2,0x | 1,14 / 1,10 |
| I–IV 2025 | 77, −28% | 11 / 11 | −16% / −19% | 1,0x | 1,14 / 1,17 |
| IV–VI 2022 (Luna) | 81, −60% | 15 / 23 | −32% / −34% | **3,4x** | **0,83 / 0,93** |
| IV–VII 2021 | 98, −53% | 11 / 22 | −33% / −36% | 2,6x | 1,31 / 1,17 |
| III–VIII 2024 | 145, −26% | 11 / 12 | −23% / −24% | 0,7x | 0,99 / 0,99 |
| X 2025–XI 2026 | 267, −53% | 17 / 24 | −38% / −41% | 2,5x / 2,1x | 1,02 / 1,10 |

**Wnioski:** szybkość spadku nie szkodzi — w spadkach 1-miesięcznych przychodzi tyle samo sygnałów (9–14), plan
wydaje cały budżet (do limitu 2x) i średnia wychodzi ~−33% od szczytu, tak jak w spadkach 3-miesięcznych; 90 dni po
dnie to 1,2–1,3 holdu. O wyniku decyduje **głębokość**: gdy dno sięga przetrwania (Luna −60%), lewar na dnie rośnie
do 3,4x (limit 2x działa tylko przy zakupie) i plan przegrywa z holdem. Płytkie spadki (−26…−28%) kończą się bez
pożyczki, z wynikiem 1,0–1,15. H4 i H8 wypadają podobnie; H8 robi więcej zakupów i lepiej zniósł 2022 i 2025–26.

### 3.27 TAO: siatka interwałów i wysokości chmur (2026-12-13)

Dane: CRYPTO:TAOBUSD M5 z TradingView (eksporty użytkownika, sklejone do `data/tao_m5.csv`, git-ignored), ciągłe od
2023-09-04 (wcześniej dziury), wrzesień–październik 2023 na rozgrzewkę. Wyniki od 2023-11: całość XI 2023 – XI 2026,
wybór XI 2023 – IV 2025, sprawdzenie V 2025 – XI 2026. Ta sama miara co dla BTC (nad medianą 1000 losowych zestawów).
`AccumulationTimeframeGridBacktest` z `-Dexec.args="tao"` / `"tao sell"`, szerokie progi `"tao wide <trójki>"`;
`output/tao_accumulation_timeframes*.txt|csv`.

- **Zakup: kontekst H8 / H12**, np. H12>M10>M5, H8>M20>M10, H12>M15>M5, H8>M15>M5 (średnio 9 progów +7,5…+7,8 pp,
  wszystkie 9/9 na plusie w obu okresach). H8>M10>M5 +7,46; para z BTC H4>M15>M5 +6,30 (36. miejsce).
- **Wysokość chmury przy zakupie: kontekst −60 to płaskowyż** we wszystkich trójkach H8/H12 (okno −30…−60 prawie bez
  różnicy); −70 słabiej, −80 źle. Dla kontekstu H4 optimum przesuwa się na −70. Najlepiej na sprawdzeniu:
  H8>M10>M5 −60 (+6,5…+6,7 pp) i H8>M20>M10 −60 (+6,6…+7,2).
- **Sprzedaż: kontekst D1 / D2** (średnio +13,0…+13,5 pp, 9/9). Wysokość: **D2 najlepiej nisko, +20…+40**
  (D2>M10>M5 +16…+17 pp, sprawdzenie +14…+15); **D1 przy +40…+50** (+13,8…+14,5, sprawdzenie +10…+12). Sprzedaż z BTC
  D1>M15>M5 +40/+40: +14,0, sprawdzenie +11,1.
- **Przewagi 2–3× większe niż na BTC** — TAO jest dużo zmienniejsze, więc moment ma większą wagę. Pieniądze (plan ze
  strefą z poziomami dla TAO) — jeszcze nie liczone.

Wybór: **zakup H8>M10>M5 −60/−50, sprzedaż D2>M10>M5 +30/+40** (środek płaskowyżów; D2 prod buduje z D1). Pine:
`output/tao_best_buy_h8_m10_m5_60_50_sell_d2_m10_m5_30_40.pine`, drugi wariant
`output/tao_alt_buy_h12_m10_m5_60_50_sell_d1_m10_m5_40_40.pine`, para z BTC dla porównania
`output/tao_btc_dry_run_pair_buy_h4_m15_m5_sell_d1_m15_m5.pine` (`AccumulationPairPineExport`).

### 3.28 Plan pieniężny dla TAO: 1000 USD przy 150, strefa do 125 / 100, przetrwanie 100 / 70 (2026-12-13)

`TaoPlanBacktest`, `output/tao_plan.txt`. Budżet do dna, baza 30%, bez dopłat; para z 3.27 (zakup H8>M10>M5 −60/−50,
sprzedaż D2>M10>M5 +30/+40). **TAO na Hyperliquid ma maks. 5x, więc depozyt podtrzymania to 10%** (BTC 40x, 1,25%) —
likwidacja przychodzi dużo bliżej. Historia: okna 12-miesięczne co miesiąc XI 2023 – XII 2025 (26), poziomy względem
ceny startu okna; w 17–25 z 26 okien cena schodziła poniżej przetrwania (TAO spadało w roku o 40–77%).

| Plan | Kapitał / hold średnio (mediana) | Lepszy od holdu | Likwidacje | Najgorsze okno |
| --- | --- | --- | --- | --- |
| 2x: strefa 125, przetrwanie 100 | 0,35 (0,00) | 5 / 26 | **19** | 0 |
| 2x: strefa 125, przetrwanie 70 | 0,72 (0,81) | 8 / 26 | 8 | 0 |
| 2x: strefa 100, przetrwanie 70 | 0,79 (0,84) | 9 / 26 | 10 | 0 |
| 2x: strefa = przetrwanie 100 | 0,50 (0,00) | 6 / 26 | 16 | 0 |
| spot: strefa 125, przetrwanie 70 | 0,98 (0,98) | 10 / 26 | 0 | 0,25 |
| **spot: strefa 100, przetrwanie 70** | **1,02 (1,02)** | **18 / 26** | 0 | 0,24 |
| spot: strefa = przetrwanie 100 | 0,99 (0,98) | 10 / 26 | 0 | 0,25 |

Drabinka (prosty spadek od 150): 2x ze strefą do 125 i przetrwaniem 100 jest zlikwidowane przy ~72 (−52%), ze
strefą 100 / przetrwaniem 70 przy ~51 (−66%); TAO historycznie spadało głębiej. Spot nie ma likwidacji: strefa 100
rozkłada 1000 USD do 100 (średnio ~134,5), strefa 125 wydaje wszystko do 125 (średnio ~141).

**Wnioski:** dla TAO **lewar 2x odpada** — przy 10% depozytu podtrzymania i rocznych spadkach 40–77% likwiduje w
8–19 z 26 okien. **Spot ze strefą do 100** (przetrwanie 70 wpływa tylko na tempo) bije hold średnio o 2% i w 18 z 26
okien. Uwaga: w spocie nie ma pożyczki, więc sprzedaż „spłaca pożyczkę” nic nie robi — plan to sama akumulacja; żeby
sprzedaże D2 coś dawały, trzeba innego trybu sprzedaży (np. 50% raz na falę, 3.20).

### 3.29 HODL + nakładka z lewarem (2026-12-13)

`OverlayBacktest` (`-Dexec.args=tp` dla wariantów z TP), `output/overlay*.txt`. Cały kapitał (1000 USD) kupiony w dniu
startu i nigdy niesprzedany — rdzeń = HODL; na każdym sygnale zakupu dokładka pożyczką (paczka 10% / 25% kapitału) do
limitu 1,25x / 1,5x / 2x; spłata pożyczki na alercie sprzedaży (to, co dokładki kupiły taniej, zostaje jako dodatkowe
sztuki), opcjonalnie SL 20% i TP +5 / +10 / +20% od średniej ceny dokładek. Finansowanie 10,95% rocznie od pożyczki,
likwidacja przy depozycie podtrzymania (BTC 1,25%, TAO 10%). Przejście godzina po godzinie; SL i TP tylko na godzinach
po ostatnim zakupie (pierwsza wersja liczyła na D1 i zawyżała TP na TAO — odrzucona). BTC: Binance, 29 okien
18-miesięcznych, obie pary; TAO: 26 okien 12-miesięcznych, para z 3.27. Kapitał / HODL = sztuki / HODL.

| Rynek | Najlepsze bez TP | Najlepsze z TP | Lewar 2x bez SL |
| --- | --- | --- | --- |
| BTC, para H4 | 1,25x, paczka 25%, SL 20%: **1,015** (16/29) | 1,25x, SL 20%, TP +20%: **1,017** (17/29) | 0,66–0,72, 6–14 likwidacji |
| BTC, para H8 | 1,5x, paczka 25%: **1,017** (17/29) | 1,25x, SL 20%, TP +20%: **1,013** (19/29) | 0,80–0,92, do 6 likwidacji |
| TAO | 1,25x, paczka 10%: 0,873 (1/26) — **każdy wariant bez TP przegrywa** | 1,25x, TP +5…+10%: **1,06** (15/26); 1,5x, TP +10%: **1,18** (14/26), ale do likwidacji 9%, najgorsze okno 0,63 | 0,00–0,03, 25–26 likwidacji |

**Wnioski:**
- **BTC: nakładka nie pokonuje HODL w sposób, który odróżnia się od szumu** — najlepsze warianty 1,01–1,02, mediany ~1,02–1,05,
  najgorsze okna 0,7–0,8. Zysk z tańszych dokładek zjada finansowanie i dokupowanie w spadkach, które trwają dalej.
- **TAO: dokładka trzymana do alertu D2 przegrywa** (pożyczka wisi przez długie spadki), **ale szybki TP (+5…+10%) zarabia**:
  TAO odbija po dołkach, więc dokładka „kupuje dołek, oddaje odbicie” i zostawia sztuki. 1,25x: +6% wobec HODL bez likwidacji
  (najbliżej 44%); 1,5x: +14…+18%, ale z ryzykiem (do likwidacji 9%). SL 20% na TAO szkodzi (wybija przed odbiciem).
- Ostrożnie: TAO to 3 lata danych i nakładające się okna, a TP wybrany na tych samych danych — do sprawdzenia na żywo
  (wersja na sucho) przed pieniędzmi. 2x bez SL odpada na obu rynkach.

**Na sucho od 2026-12 (trzecia wersja, `accumulation.overlay-tao`):** TAO, rdzeń 1000 USD kupiony po pierwszej cenie
na żywo, do 1,25x, paczka 25%, TP +5%, bez SL. Wybrane TP +5% zamiast +10%: średnio tyle samo (1,058 / 1,060), lepsze
najgorsze okno (0,845 / 0,800) i więcej zdarzeń do obserwacji (≈ 14 / 10 dokładek w roku). Na żywo TP sprawdzany na
szczycie każdej M5 po ostatnim zakupie (w backtestcie H1) — odrobinę częściej. Porównanie z HODL wprost w wiadomościach
(„konto/HODL”) i w tabeli (`core_btc_after` = sztuki HODL).

### 3.30 BTC H8: spadki od pierwszego zakupu i rdzeń 1x + dokładki do 2x w latach 2022–2025 (2026-12-14)

`OverlayBullDrawdownBacktest`, `output/overlay_bull_drawdown.txt`. Dane jak w siatce: CRYPTO:BTCUSD M5, symulacja od
2022-06-15. Para H8: kupno H8>M10>M5 −50/−50, sprzedaż H12>M10>M5 +50/+40. Pytanie brzmiało: czy w hossie cena
spadła kiedyś o 50% od pierwszego alertu?

**Epizod pożyczki** to odcinek od pierwszego zakupu po sprzedaży do następnej sprzedaży, czyli czas, przez który
wisi pożyczka nakładki. Największe spadki od pierwszego zakupu do najniższego dołka H1 przed sprzedażą:

| Okres | Największy spadek | Epizod |
| --- | --- | --- |
| bessa 2022 (od 15.06 do dołka) | 20,9% | 18.08 → 13.09.2022, 23,4k → 18,5k |
| hossa 11.2022 → 10.2025 | **21,7%** | 01.08 → 24.08.2024, 62,7k → 49,1k (krach 5.08) |
| po szczycie, 10–12.2025 | 24,4% | 03.11.2025 → 03.01.2026, 106,6k → 80,6k |

**W tych latach nie było spadku o 50%, nawet o 25%.** Najniższy dołek leżał zawsze 0,5–2,7% pod najtańszym zakupem
epizodu, więc sygnały łapały okolice dna.

**Nakładka:** cały kapitał kupiony w dniu startu, dokładki pożyczką na alertach, bez SL. Start pierwszego dnia
każdego miesiąca od 2022-07 do 2025-06, czyli 36 startów; funding 10,95% rocznie.

| Wariant | Kapitał / HODL do szczytu 6.10.2025 | Do końca 2025 | Likwidacje | Najbliżej likwidacji |
| --- | --- | --- | --- | --- |
| do 1,25x, paczka 25% | 1,14 (36 z 36) | 1,08 (32 z 36) | 0 | 73% |
| do 1,5x, paczka 25% | 1,33 (36 z 36) | 1,20 (34 z 36), najgorzej 0,99 | 0 | 56% |
| **do 2x, paczka 25%** | **1,67 (36 z 36)**, najgorzej 1,16 | **1,40 (32 z 36)**, najgorzej 0,97 | **0** | **36%** |
| do 2x, paczka 10% | 1,37 | 1,22 | 0 | 42% |

TP +5/+10/+20% w niczym nie poprawia wariantu 2x z paczką 25% na BTC. W najgorszym momencie od likwidacji dzieliło
jeszcze 36% spadku.

**Zastrzeżenie: to jedna hossa.** Na Binance 2018–2026 (część 3.29: 29 okien, w tym bessa 2018, COVID 03.2020 i
krach 05.2021 o −55%) ten sam wariant 2x bez SL dał 0,80–0,92 wobec HODL i do 6 likwidacji. Wariant 2x działa, dopóki
nie trafi się spadek rzędu 40–50% od cen dokładek. W latach 2022–2025 taki spadek nie wystąpił, ale przed 2022 tak.

### 3.31 Ręczny backtest 13.06–1.11.2022: jak sprzedawać (2026-12-14)

`scripts/accumulation/manual_2022_exits.py`. Właściciel ręcznie zaznaczył poziomy kupna i sprzedaży z tego okresu.
Skrypt odtwarza je z różnymi regułami wyjścia:

- około 20 zakupów i 20 sprzedaży, daty ±dzień, kwoty sprzedaży często szacowane;
- wejście: drabinka 10% / 25% / 50% kapitału, czwarty zakup za resztę, reset po sprzedaży;
- kapitał 1000 USD, lewar 1x, bez opłat, wycena po zamknięciach CRYPTO:BTCUSD.

Okres był boczny: BTC od 22,5k do 20,5k, z dołkiem 17,6k i szczytem 25k.

| Reguła wyjścia | Kapitał 1.11 | Wobec HODL od 13.06 | Wobec HODL od 18k |
| --- | --- | --- | --- |
| wszystko sprzedawalne, 25–100% na alert | 1329–1351 | 1,46–1,48 | 1,17–1,19 |
| notatki właściciela (kwoty sprzedaży odczytane) | 1332 | 1,46 | 1,17 |
| core 20 / 30 / 50 / 70% kapitału, 100% nadwyżki | 1332 / 1315 / 1278 / 1231 | 1,46 / 1,44 / 1,40 / 1,35 | 1,17 / 1,16 / 1,12 / 1,08 |
| sprzedaż maks. 25–75% dokładek | 1133–1211 | 1,24–1,33 | 1,00–1,06 |
| HODL od 13.06 (22 458) | 912 | — | — |

**Kolejność reguł wynika z rynku bocznego: im więcej się sprzedaje na alertach, tym lepiej.** Prawie cała przewaga
nad HODL od 13.06 pochodzi z wejścia 85% kapitału przy 18k. Wobec HODL kupionego po tej samej cenie zostaje +0…+19%.

W trendzie wzrostowym kolejność się odwraca: tam wygrywa trzymanie BTC (3.30). Alert 14.08 przy 24,5k, który
właściciel pominął, dawał +1% przy sprzedaży 25–50% na alert.

**Zysk do skarbca.** Wariant: część zrealizowanego zysku (cena sprzedaży minus średni koszt) idzie na spot
kupowany przy następnym alercie kupna i nigdy nie sprzedawany. W tym kwartale kosztuje to 1–3 pp: 50% zysku daje −1,7 pp
przy „wszystko, 50% na alert” i −1,3 pp przy „core 30%”. Pozwala za to w okresie bocznym zebrać około 0,006 BTC na
każde 1000 USD, czyli około 13% sztuk HODL. Zakup przy następnym alercie kupna wypada o około 0,5 pp lepiej niż od razu
po cenie sprzedaży.

Wybrany kompromis: core 30%, nadwyżka sprzedawana na alertach, 50% zysku do skarbca.
- W tym kwartale wynik to +30,2%, o 3,5 pp mniej niż najlepszy wariant.
- W hossie strategia nie zostaje bez BTC.
- Rdzeń rośnie z każdym zyskiem.

### 3.32 Ręczny backtest I kw. 2023 (trend) i trzy modele konta (2026-12-14)

Skrypt: `scripts/accumulation/manual_quarters.py`.

**Dane:**
- Poziomy, które właściciel zaznaczył ręcznie od 29.12.2022 (pierwszy sygnał kupna, 16,5k) do 31.03.2023 (28,5k).
- Dla porównania alerty bota H8 z tych samych dat.
- Kwartał 2022 z części 3.31.

Kwot sprzedaży właściciel nie podał, dlatego reguły wyjścia liczone są w siatce. HODL to zakup przy pierwszym
sygnale.

**Trzy modele konta:**

| Model | Jak działa |
| --- | --- |
| drabinka 1x | Zakupy 10 / 25 / 50% / reszta, core i sprzedaż jak w 3.31. |
| drabinka + lewar | To samo, ale gdy gotówka się skończy, każdy następny alert kupna dokłada 30% kapitału pożyczką, do 2x. Sprzedaż najpierw spłaca pożyczkę. |
| HODL + nakładka | Cały kapitał w BTC przy pierwszym sygnale. Każdy następny zakup to paczka 30% pożyczką. Sprzedaż spłaca tylko pożyczkę (jak w 3.29). |

**Kapitał / HODL** (pierwsze dwie kolumny to poziomy zaznaczone przez właściciela):

| Model | 2022, boczny | I kw. 2023, trend | I kw. 2023, alerty bota |
| --- | --- | --- | --- |
| HODL od pierwszego sygnału | +13,8% | +72,6% | +72,4% |
| drabinka 1x, core 0–30% | 1,13–1,18 | **0,65–0,72** | 0,74–0,76 |
| drabinka + 30% na alert do 2x | 1,15–1,19 | 0,67–0,81 | 0,88–0,91 |
| HODL + nakładka do 1,25x / 1,5x / 2x | 1,10 / 1,20 / 1,29 | **1,02 / 1,04 / 1,08** | 1,05 / 1,12 / 1,22 |

**Wnioski:**
- **W trendzie drabinka 1x przegrywa z HODL o 30%.** W styczniu cena wzrosła o 40%, a na koncie było tylko 10% w BTC:
  po pierwszym zakupie przyszły same alerty sprzedaży. Core 30% pomaga niewiele, bo jest podłogą przy sprzedaży,
  a nie zakupem.
- **Lewar po wyczerpaniu drabinki poprawia wynik:**
  - kwartał 2022: +1,5–2,3 pp;
  - I kw. 2023, poziomy właściciela: +15 pp (dwie paczki przy 20k i 19,6k w panice SVB);
  - I kw. 2023, alerty bota: +24–27 pp.

  Mimo to w trendzie zostaje poniżej HODL.
- **HODL + nakładka to jedyny model, który pobił HODL w obu kwartałach.** W kwartale bocznym 2022 wersja do 2x pobiła
  też najlepszą drabinkę (+46,9% wobec +33,8%).
- Koszt tego modelu: w bessie traci tyle co HODL, bo nie ma gotówki w odwodzie. Sygnał kupna w bessie może też
  przyjść daleko nad dnem.
- Drabinka chroni kapitał w dolarach, a nakładka służy celowi „pokonać HODL”.

### 3.33 Ciasny SL pod ostatnim dołkiem: jak często sygnał daje +1R przed SL (2026-12-14)

**Przemyślenia właściciela po testach H8 (wersja na sucho i ręczne kwartały 3.31–3.32).** W konsoli wygrywamy ze spotem,
ale w mocnym trendzie przegrywamy z trzymaniem, bo za szybko zamykamy. Pomysł: grać ciaśniej, z SL pod ostatnim dołkiem.
Do zmierzenia: na ilu sygnałach kupna pozycja **nie łapie SL, tylko najpierw dochodzi do +1R**. Okres to hossa
10.2022–11.2025.

`AccumulationStopRBacktest`, wyniki w `output/btc_stop_1r_summary.txt` i `output/btc_stop_1r_grid.csv`, Pine:
`output/btc_stop_1r.pine` (lista kombinacji w ustawieniach).

**Jak liczone:**
- sygnały kupna z reguły zakupu (część 1) na 81 trójkach z siatki 3.15;
- wysokości chmur: kontekst −40…−80, okno −30…−70, czyli 25 par;
- dane CRYPTO:BTCUSD, sygnały od 1.10.2022 do 30.11.2025;
- każdy sygnał to osobna transakcja, bez puli i bez wielkości pozycji;
- SL 0,1% pod dołkiem znanym przy zamknięciu sygnału. Warianty:
  - **dołek fali wejścia**: najniższy dołek M5 od ostatniego przecięcia w dół na interwale wejścia, czyli dołek, od
    którego sygnał właśnie się odbił;
  - **dołek fali okna**: to samo na interwale okna. W praktyce prawie zawsze ten sam dołek i te same wyniki;
  - **min. 1% / min. 2%**: dołek fali wejścia, ale SL co najmniej 1% / 2% pod wejściem;
- przebieg sprawdzany na M5 po sygnale. Świeca, która dotyka i SL, i celu, liczy się jako SL. 2R i 3R oznaczają
  dojście przed pierwotnym SL, bez przesuwania na BE;
- **kontrola losowa**: long w losowym momencie tego samego okresu z tym samym SL w %;
- **kontrola na nowych danych**: Binance BTCUSDT w hossie 10.2020–11.2021;
- E 1R to średni wynik w R przy TP na +1R, z opłatami 0,1% za wejście i wyjście.

**Losowy long trafia +1R przed SL w około 50% przypadków** przy każdym SL od 0,15% do 1,4% (49–51%). Dopiero przy SL
4–11% w pierwszej połowie hossy jest to 54–58%, co wynika z samego trendu.

**Wyniki.** „Nad los.” to punkty procentowe ponad losowy long z tym samym SL.

| Kombinacja | SL | Trans. | +1R przed SL | Nad los. | 2R / 3R | SL mediana | E 1R | Binance 2020–21: 1R (nad los.) |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| **H3>M30>M5 −50/−60** | fala M5, min. 2% | 198 | 56,1% | +4,9 | 40% / 36% | 2,00% | +0,07 | **69,8% (+16,7)**, 63 tr. |
| **H4>M30>M15 −60/−40** | fala M15, min. 1% | 160 | 58,1% | +7,2 | 38% / 31% | 1,00% | +0,07 | 54,8% (+2,2), 42 tr. |
| **H1>M20>M5 −70/−70** | fala M5 | 113 | 60,2% | +9,7 | 43% / 32% | 0,48% | −0,05 | 55,0% (+3,2), 40 tr. |
| H1>M30>M5 −70/−50 | fala M5, min. 2% | 225 | 56,9% | +5,7 | 37% / 31% | 2,00% | +0,09 | 50,6% (−2,5) |
| H2>M15>M10 −80/−50 | fala M10 | 64 | 64,1% | +13,4 | 45% / 30% | 0,81% | +0,10 | 47,1% (−5,2), 17 tr. |
| H2>M15>M5 −80/−60 | fala M5, min. 1% | 53 | 64,2% | +13,3 | 36% / 28% | 1,00% | +0,19 | 36,4% (−15,6), 11 tr. |
| H8>M10>M5 −50/−50 (na sucho) | fala M5 | 177 | **40,7%** | **−9,6** | 29% / 23% | 0,44% | −0,47 | 43,8% (−6,4) |
| H8>M10>M5 −50/−50 (na sucho) | fala M5, min. 2% | 177 | 51,4% | +0,3 | 38% / 28% | 2,00% | −0,02 | 52,5% (−0,6) |
| H4>M15>M5 −60/−50 (na sucho) | fala M5 | 184 | 51,6% | +1,3 | 34% / 27% | 0,48% | −0,23 | 41,3% (−9,7) |

**Wnioski:**

- **SL pod ostatnim dołkiem jest bardzo ciasny.** Mediana to 0,4–0,8% pod wejściem, bo sygnał przychodzi zaraz po
  dołku M5/M10. Opłata 0,1% zjada wtedy 12–25% R i E przy TP 1R wychodzi ≤ 0 prawie wszędzie.
- **Średnio sygnały dają prawie tyle co los.** Średnia trójki po 25 wysokościach chmur to 50–53% na +1R, czyli 0…+2 pp
  nad losowym longiem, przy każdym rodzaju SL. Najlepsze pojedyncze warianty mają 56–64%, ale to wybór z 8100
  wariantów. Na Binance 2020–21 większość z nich spada do poziomu losu albo niżej.
- **Na Binance przewagę utrzymały trzy kombinacje (pogrubione w tabeli):**
  - **H3>M30>M5 −50/−60 z SL min. 2%**: +17 pp nad losem, 3R w 35–36% przypadków;
  - H4>M30>M15 −60/−40 z SL min. 1%;
  - H1>M20>M5 −70/−70 z ciasnym SL (tylko +2…+3 pp).

  To kandydaci do ręcznego przeglądu, a nie gotowy system.
- **Sygnały akumulacji H8 z ciasnym SL wypadają gorzej niż los** (−10 pp, na Binance −6 pp). Sygnał łapie początek
  zjazdu: cena zwykle zbiera świeży dołek, zanim zawróci. Dla drabinki to zaleta, bo uśrednia w dół, ale ciasny stop
  wybija ją systematycznie. Z SL min. 2% wynik to 51%, czyli poziom losu. **Tych sygnałów nie należy grać z ciasnym SL.**
- **Odpowiedź na tezę „za szybko zamykamy”:**
  - ciasny SL nie daje przewagi na wejściu: na tych sygnałach przewaga leży w cenie (1–2% lepiej niż losowo, 3.1),
    a to mniej niż szum przy stopie 0,5%;
  - problemem w trendzie jest **wyjście**, nie wejście. Jedyny model, który pobił HODL w obu kwartałach, to HODL +
    nakładka (3.32);
  - następny pomiar powinien dotyczyć wyjścia: trailing SL pod kolejnymi dołkami H1/H4, bez TP na alertach sprzedaży,
    porównany z HODL od tego samego sygnału.

## 4. Co wiemy, a czego nie

**Wiemy:**
- sygnały wybierają lepsze momenty niż losowe zakupy, ale przewaga jest mała;
- lewar i definicja core decydują o wyniku dużo bardziej niż sygnały;
- obecna reguła core 50% kupionego BTC z lewarem 2x nie przeżyłaby bessy na prawdziwej giełdzie.

**Nie wiemy:**
- jak wypadłby budżet do dna na prawdziwej historii z prawdziwymi sygnałami (części 3.7 to model, nie backtest);
- jak zachowują się sygnały przed 2022 (brak danych M5);
- ile realnie kosztuje funding na Hyperliquid w różnych fazach rynku (przyjęte 11% rocznie to stawka bazowa).

## 5. Wersja na sucho na prodzie: zasady (od 2026-12-12)

Plan z części 3.11: zakupy w strefie 50k → 30k, 20k tylko jako poziom przetrwania, na żywych sygnałach i wirtualnym
koncie. **Żadnych zleceń** — tylko Telegram. Ustawienia w `config/AccumulationDryRunProperties`, na prodzie w
`application-prod.yml`. (Pierwsza wersja z tego dnia liczyła dno 20k jako cel zakupów — części 3.7–3.10.)

**Konto i parametry**

| Parametr | Wartość |
| --- | --- |
| Kapitał startowy | 500 USD |
| Dopłata | +500 USD, gdy świeca M5 pierwszy raz zamknie się ≤ 35 000 (wirtualnie; wiadomość 💰 „przelej teraz”) |
| Baza (core) | 30% kapitału od razu przy pierwszym zakupie, ponad jego paczkę (do 2026-12-12 20%; część 3.14) |
| Strefa zakupów | do 30 000: budżet rozłożony na poziomy od ostatniego zakupu do 30k |
| Poziom przetrwania | 20 000: przy nim strata maks. 70% wpłat, likwidacja zawsze niżej (w modelu ~13,7k); na nim i niżej bez zakupów |
| Limit lewara | 2x w chwili zakupu (spadek ceny może go podnieść dalej) |
| Poziomy | co 2,5% ceny |
| Funding | 11% rocznie od całej pozycji, naliczany co 5 min; rezerwa 30 dni wyjęta z budżetu |
| Minimalne zlecenie | 10 USD |
| Stop | brak; ostrzeżenie ⚠️, gdy do likwidacji zostaje < 20% |
| Sprzedaż | spłata pożyczki (patrz niżej) |

**Kiedy kupuje.** Na sygnale kupna (strefa H4 < −60, okno M15 < −50, dołek M5; część 1). Bez sygnału nic nie kupuje,
nawet gdy cena spada.

**Ile kupuje.** Budżet = kapitał, który zostałby przy 20k, ponad 30% wpłat. Każdy poziom 2,5% między ostatnim
zakupem a końcem strefy (30k) dostaje równą część budżetu; sygnał płaci za wszystkie poziomy, które cena przeszła od
ostatniego zakupu, więc liczy się spadek, a nie liczba sygnałów. Dolar kupiony niżej traci do 20k mniej, więc za ten
sam budżet kupuje więcej — paczki rosną w drodze w dół. Pierwszy zakup dokłada bazę 30%. Potem przycięcie do limitu
2x; poniżej 10 USD zakup jest pomijany, a jego poziomy przechodzą na następny sygnał. Nie kupuje wyżej niż ostatni
zakup ani przy 20k i niżej; pod 30k wydaje tylko to, co z budżetu zostało.

**Wzór paczki** (kod: `AccumulationLedger.buy`):

```
baza    = 30% × kapitał                     (tylko pierwszy zakup, liczona przed paczką)
budżet  = (gotówka + BTC × 20 000) − 30% × wszystkie wpłaty − funding pozycji za 30 dni
           czyli: ile kapitału zostałoby przy 20k, ponad 30% wpłat
poziomy = ile kroków po 2,5% dzieli dwie ceny  (ln(do / od) / ln(0,975))
udział  = poziomy(ostatni zakup → cena teraz) / poziomy(ostatni zakup → 30 000)    (maks. 1; pod 30k = 1)
paczka  = budżet × udział × cena / (cena − 20 000)
potem:   paczka ≤ 2 × kapitał − pozycja        (limit 2x, inaczej „przycięte”)
         baza + paczka < 10 USD → pomiń, poziomy czekają na następny sygnał
% w wiadomości = (baza + paczka) / kapitał
```

Przy pierwszym zakupie „ostatni zakup” to cena o jeden poziom wyżej, więc pierwszy sygnał płaci za jeden poziom.
Czynnik `cena / (cena − 20 000)` rośnie w dół: przy 50k 1,7, przy 40k 2, przy 32k 2,7.

Dwa przeliczenia (500 USD):
- **Pierwszy sygnał przy 50 000:** baza = 150 USD. Budżet po bazie = 350 + 0,003 × 20 000 − 150 ≈ 259 USD. Od
  51,3k do 30k jest ok. 21,2 poziomu, udział 4,7%. Paczka = 259 × 0,047 × 50 000 / 30 000 ≈ 20 USD. Razem
  **≈ 170 USD = 34% kapitału** (w tym baza 150).
- **Następny sygnał dopiero przy 45 000:** cena przeszła 4,2 poziomu z 20,2 do 30k, udział 21%. Budżet ≈ 246 USD.
  Paczka ≈ 246 × 0,21 × 45 000 / 25 000 ≈ **91 USD ≈ 19% kapitału**. Mniej sygnałów oznacza większe paczki; suma
  zależy od spadku ceny, nie od liczby sygnałów.

Przykład na ścieżce 50k → 20k (zakup na każdym poziomie, `zone_plan.py`):

| Cena | Paczka | % kapitału | Lewar po | Likwidacja |
| --- | --- | --- | --- | --- |
| 50 000 (1. sygnał) | 170 USD (baza 150 + paczka 20) | 34% | 0,34x | brak |
| 48 750 → 35 078 | 21–27 USD za poziom | 4–7% | do 1x | brak |
| 35 000 | dopłata +500 USD | | 0,45x | brak |
| 34 125 → 30 067 | 170–189 USD za poziom | 20–25% | do 1,8x | 13 200 |
| poniżej 30 000 | 0 — budżet wydany | | sam rośnie do 3x przy 20k | ~13 600 |

Razem 0,0454 BTC za średnio ok. 34 900 USD; przy 20k zostaje ok. 300 USD z 1 000 wpłaconych. (Z bazą 20%:
0,0461 BTC; wynik przy dołku 30k i powrocie do 60k / 100k: 2 131 / 3 948 zamiast 2 160 / 4 006, przy dołku 40k:
604 / 919 zamiast 603 / 901.)

**Kiedy i ile sprzedaje.** Na sygnale sprzedaży (strefa D1 > +40, okno M15 > +40, szczyt M5) sprzedaje **tylko tyle
BTC, ile spłaca całą pożyczkę**. Lewar wraca do 1x, likwidacji już nie ma, funding spada, a każdy BTC kupiony za
własne pieniądze zostaje. Bez pożyczki sygnał sprzedaży niczego nie robi („brak pożyczki do spłaty”). Po sprzedaży
poziomy liczą się od ceny sprzedaży, więc kolejny spadek znów kupuje.

Dlaczego tak (decyzja 2026-12-12): lewar służy tylko do kupienia nisko; na odbiciu bot przestaje płacić za pożyczkę
i nie może już zostać zlikwidowany w drugiej fali spadku. Koszt: mniej BTC na dalszy wzrost. Przykład dla tego planu
przy dołku 30k (0,0461 BTC, pożyczka ok. 607 USD): spłata przy 40k sprzedaje ok. 0,015 BTC i zostawia 0,031 BTC —
przy 60k ok. 1 850 USD zamiast 2 160, ale gdyby z 40k cena wróciła do 20k, ok. 620 USD zamiast ok. 300. Tryb `HOLD`
(bez sprzedaży) jest w konfiguracji.

**Na każdej zamkniętej świecy M5** (przed sygnałami): funding za 5 minut, sprawdzenie likwidacji po dołku świecy
(margines 1,25%; 💥 zeruje konto i blokuje dalsze zakupy), dopłata, gdy cena doszła do poziomu, ostrzeżenie ⚠️ przy
< 20% do likwidacji (kolejne dopiero, gdy odległość wróci powyżej 25%).

**Wiadomości:** 🧪 KUP / SPRZEDAJ (paczka, % kapitału, odległość do dna, przycięcie, stan konta z lewarem i ceną
likwidacji), pominięte sygnały z powodem, 🟦 / 🟧 / ⬜ strefy, 💰 dopłata, ⚠️ blisko likwidacji, 💥 likwidacja.

**Gdzie co jest:** stan konta w `accumulation-floor-budget.json` (stary `accumulation-dry-run.json` z reguły 20% /
core jest nieużywany, można go usunąć); historia sygnałów w tabeli `accumulation_dry_run_trade` (kolumna
`core_btc_after` = 0, `exposure_after` = lewar). Tylko BTC; nie wycisza się w UI; wyłącza
`ACCUMULATION_DRYRUN_ENABLED=false`. Wdrożenie: `sql/accumulation_dry_run_trade_schema.sql` (i
`sql/price_alert_schema.sql`, jeśli tabeli `price_alert` nie ma) **przed** nową jarką.

**Różnice wobec modelu:** sygnały zamiast poziomu co 2,5%; rezerwa fundingu na 30 dni zamiast do dna; bez poślizgu
i prowizji. Na ścieżce modelu księga daje to samo w granicach 3% (`AccumulationLedgerTest`).

## 6. Otwarte decyzje i następne kroki

1. **Definicja core przed prawdziwymi pieniędzmi.** Do porównania w tych samych oknach 2–3 lat, z fundingiem
   odejmowanym od kapitału:
   - core tylko z własnych pieniędzy: wartość core ≤ kapitał, sprzedaże najpierw spłacają pożyczkę;
   - hamulec lewara: powyżej 3x sprzedaje też z core, aż wróci do 2x;
   - bez lewara (1x), core 50%.
2. **Budżet do dna jako reguła wielkości zakupu** (dno 25k, budżet −50%, stop poniżej 24k): najpierw w wersji
   na sucho, z wiadomościami pokazującymi kwotę, % kapitału, poziom likwidacji i odległość od stopu.
3. Minimum 10 USD na zlecenie w wersji na sucho (pominięcie z powodem), żeby zachowywała się jak przyszły bot.
4. Pozostałe pomysły w `TODO.txt`:
   - dywergencja na H4 jako sygnał do mocniejszego kupna;
   - odstęp zakupów przez ATR;
   - prop trading;
   - plan bota na subkoncie Hyperliquid.

## 7. Jak odtworzyć

Wszystkie poniższe skrypty potrzebują `data/btc_m5.csv` (CRYPTO:BTCUSD M5, plik poza gitem).

| Co | Polecenie |
| --- | --- |
| Siatka parametrów zakupu / sprzedaży (3.1, 3.2) | `./mvnw -q compile exec:java -Dexec.mainClass=pl.tradeengine.backtest.AccumulationGridBacktest` |
| Sprzedaż, procent składany, runner (3.2) | `… -Dexec.mainClass=pl.tradeengine.backtest.ProfitTakingBacktest` |
| SL i TP (3.3) | `… -Dexec.mainClass=pl.tradeengine.backtest.StopTradeBacktest` |
| Lewar 2x i core (3.4) | `… -Dexec.mainClass=pl.tradeengine.backtest.LeveragedAccumulationBacktest` |
| Wielkość transakcji, minimalne konto, core / kapitał (3.5, 3.6) — **stara reguła 20% / core** | `git checkout 9c66987`, potem `… -Dexec.mainClass=pl.tradeengine.backtest.AccumulationDryRunReplay` |
| Okna 2–3 lat (3.6) — **stara reguła** | `git checkout 9c66987`, potem `… -Dexec.mainClass=pl.tradeengine.backtest.AccumulationDryRunWindows` |
| Start przy 50k z założonym dnem (3.7) | `python3 scripts/accumulation/floor_scenarios.py 4` (argument: miesiące spadku) |
| Strata na dnie × limit lewara (3.9) | `cd scripts/accumulation && python3 parameter_grid.py` |
| Interwały sprzedaży (3.16) | to samo z `-Dexec.args=sell` (Binance: `"sell binance H12>M10>M5,D1>M15>M5"`) |
| Ciasny SL pod dołkiem, +1R przed SL, Pine kombinacji (3.33) | `MAVEN_OPTS=-Xmx8g ./mvnw -q compile exec:java -Dexec.mainClass=pl.tradeengine.backtest.AccumulationStopRBacktest` (~30 min; potrzebuje też `data/binance/btcusdt_m5.csv`) |
| HODL + nakładka (3.29) | `… -Dexec.mainClass=pl.tradeengine.backtest.OverlayBacktest` (oraz `-Dexec.args=tp`) |
| TAO: plan pieniężny (3.28) | `… -Dexec.mainClass=pl.tradeengine.backtest.TaoPlanBacktest` |
| TAO: siatka i wysokości chmur (3.27) | `… -Dexec.mainClass=pl.tradeengine.backtest.AccumulationTimeframeGridBacktest -Dexec.args="tao"` (oraz `tao sell`, `tao wide …`) |
| Szybkość spadku (3.26) | `… -Dexec.mainClass=pl.tradeengine.backtest.AccumulationCrashSpeedBacktest` |
| Zakup ×2 po dywergencji H4 (3.25) | `… -Dexec.mainClass=pl.tradeengine.backtest.AccumulationDivergenceBacktest`, Pine: `AccumulationDivergencePineExport` |
| Siatka z kontekstem H1 (3.24) | `… -Dexec.mainClass=pl.tradeengine.backtest.AccumulationH1BiasGridBacktest` |
| Alerty na interwałach masterminda (3.23) | `… -Dexec.mainClass=pl.tradeengine.backtest.AccumulationMastermindTimeframesBacktest` |
| Miesięczne optima progów (3.22) | `… -Dexec.mainClass=pl.tradeengine.backtest.AccumulationMonthlyOptimaBacktest`, potem `AccumulationMonthlyOptimaPineExport` |
| Fale zakotwiczone w 1. sygnale (3.21) | `… -Dexec.mainClass=pl.tradeengine.backtest.AccumulationZoneFilterBacktest -Dexec.args=anchored` |
| Limit zagrań od ostatniego TP (3.20) | `… -Dexec.mainClass=pl.tradeengine.backtest.AccumulationZoneFilterBacktest -Dexec.args=waves` |
| Pary interwałów na planie ze strefą (3.18) | `MAVEN_OPTS=-Xmx8g ./mvnw -q compile exec:java -Dexec.mainClass=pl.tradeengine.backtest.AccumulationZoneFilterBacktest -Dexec.args=pairs`; Pine pary: `… -Dexec.mainClass=pl.tradeengine.backtest.AccumulationBestPineExport` |
| Dynamiczne dostrajanie, walk-forward (3.17) | `MAVEN_OPTS=-Xmx8g ./mvnw -q compile exec:java -Dexec.mainClass=pl.tradeengine.backtest.AccumulationWalkForwardBacktest [-Dexec.args=binance]` |
| Wszystkie interwały na hossie (3.15) | `MAVEN_OPTS=-Xmx8g ./mvnw -q compile exec:java -Dexec.mainClass=pl.tradeengine.backtest.AccumulationTimeframeGridBacktest` (~15 min); kontrola na Binance: `-Dexec.args="binance H8>M10>M5,H4>M15>M5"` |
| Filtry na planie ze strefą, okna 18 mies. (3.13) | `MAVEN_OPTS=-Xmx8g ./mvnw -q compile exec:java -Dexec.mainClass=pl.tradeengine.backtest.AccumulationZoneFilterBacktest` |
| Wielkość bazy w tych samych oknach (3.14) | to samo z `-Dexec.args=base` |
| Filtry: bias wt1 i odstępy (3.12) | `MAVEN_OPTS=-Xmx8g ./mvnw -q compile exec:java -Dexec.mainClass=pl.tradeengine.backtest.AccumulationFilterBacktest` (~5 min, dane `data/binance/btcusdt_m5.csv`) |
| Strefa 30–40k, przetrwanie 20k (3.11) | `cd scripts/accumulation && python3 zone_plan.py` |
| Wybrany plan B, limit 3x, stopy (3.10) | `cd scripts/accumulation && python3 plan_b_3x.py` |
| Likwidacja 30k, dopłata przy 35k (3.8) | `python3 scripts/accumulation/topup_scenarios.py` (argument: miesiące spadku 50k → 20k, domyślnie 3,5) |

Okresy siatki ustawia się przez `-Daccumulation.periods=NAZWA=RRRR-MM:RRRR-MM,...`.
