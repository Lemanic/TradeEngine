# Stop loss na parze (long + short) na Hyperliquid

Stan na **2026-12-19**: **etap 0 (tylko alert) zaimplementowany** na branchu `pair-stop-alert`, jeszcze
niewdrożony — zob. [Wdrożenie etapu 0](#wdrożenie-etapu-0). Etapy 1–2 (zlecenia) to dalej plan. Dokument
zbiera ustalenia z rozmowy, żeby dało się wrócić do tematu bez powtarzania analizy. Powiązane: wpis „ETHBTC jako para na Hyperliquid” w
`TODO.txt` (dziennik i wykres zagrań) oraz punkt 4 planu bota („ZLECENIA”), z którym ten plan dzieli
podpisywanie zleceń.

## Cel

Gram ratio dwóch coinów, np. ETH/BTC, w stronę longa: long ETH za 1k $ i short BTC za 1k $, na osobnym
subkoncie HL. Hyperliquid nie ma stopa na parę — TP/SL na giełdzie jest zawsze na jednym coinie i jego
cenie, więc ratio nie da się nim objąć. Stop musi żyć w aplikacji.

**Ustalone: stop podaję kwotą w dolarach, zawsze ze znakiem.** `-10` znaczy: gdy łączny wynik obu nóg
spadnie do **−10 $**, zamknij obie. Przy nogach po 1k $ to ok. 1% ruchu ratio przeciwko pozycji. (Opcjonalnie ta sama
komenda może przyjąć `1%` = procent kapitału subkonta — kilka linijek, decyzja na później.)

**Ustalone: na start jedna para na subkoncie.** Druga para z tym samym coinem (np. ETHBTC i TAOBTC)
dałaby jedną pozycję short BTC pokrywającą dwie pary — HL łączy pozycje w jednym coinie, więc nie da
się z giełdy odczytać, która część shorta należy do której pary, ani zamknąć jednej pary bez ruszania
drugiej. To wymagałoby prowadzenia nóg w aplikacji; za dużo zamieszania na start.

## Jak to działa

```
strumień świec HL (już działa, BTC i ETH są wśród 43 rynków; każda transakcja)
  → PairStopService: wynik pary = Σ szi·(cena − entryPx) po nogach, w $
  → wynik ≤ −10 $ → jedno zlecenie z dwiema pozycjami: zamknij obie nogi
                    (reduce-only, IOC z limitem poślizgu, cloid)
  → sprawdzenie w clearinghouseState subkonta, że nogi są zerowe
       → reszta? ponowienie → dalej reszta? alarm na Telegramie
  → Telegram zawsze: „🛑 Stop pary ETH/BTC: −10,40 $, obie nogi zamknięte”
```

- **Nogi czytane z giełdy**: `clearinghouseState` subkonta (rozmiar `szi`, `entryPx`) odświeżany co
  kilkadziesiąt sekund i po każdym filu. Cena na żywo ze strumienia świec, jak alerty cenowe
  (`CandleCollectionRunner.onUpdate` → `onLiveUpdate`). Dzięki temu stop liczy się na tym, co faktycznie
  jest otwarte — także gdy nogi redukuję osobno (ETH teraz, BTC później).
- **Sterowanie z Telegrama**, wzorem `/alert` — zob. [Komenda `/sl`](#komenda-sl-telegram). Gotowe do użycia:
  obsługa komend i przycisków w `TelegramAlertPublisher`, rozpoznawanie nazw (`MarketNames`),
  przyjmowanie tylko z `app.telegram.chat-id`.
- **Stan stopu w tabeli** (`pair_stop`), żeby przeżył restart, plus historia przesunięć
  (`pair_stop_change`); SQL przed jarką (prod: `validate`).

## Komenda `/sl` (Telegram)

Jedna komenda do wszystkiego. **Tylko pilnuje stopu** na pozycjach otwieranych ręcznie w UI HL — niczego
nie otwiera. Jedna para naraz, więc nie bierze ani coinów, ani numerów — para to po prostu dwie
pozycje otwarte na subkoncie.

**Stop = poziom wyniku pary w $, przy którym zamykamy obie nogi.** Wynik liczony od wejścia
(`Σ szi·(cena − entryPx)`), nie od szczytu. Poziom może być ujemny (stop na stracie) albo dodatni (stop
w zysku, np. BE). Wyzwolenie: **wynik ≤ poziom**. Stopu kroczącego nie ma — zamiast niego stop
przesuwam ręcznie.

| Wpisuję | Co się dzieje |
| --- | --- |
| `/sl -10` | brak stopu → **zakłada** na −10 $; stop jest → **przesuwa** na −10 $ |
| `/sl +0.5`, `/sl 0` | to samo, poziom w zysku / na zerze |
| `/sl be` lub przycisk 🔒 BE | przesuwa na break-even |
| `/sl` | **stan**: wynik, poziom, nogi, ratio, z przyciskami |
| `/sl off` lub przycisk ❌ Anuluj | **usuwa** stop |

**Liczba to zawsze poziom ze znakiem** — `-10`, `+0.5`, `0`. Liczba bez znaku jest odrzucana z
podpowiedzią („podaj znak: `-10` = stop na stracie 10 $, `+0.5` = stop w zysku”), żeby `10` nie
znaczyło raz −10, raz +10. Przecinek i kropka jako separator dziesiętny, jak w `/alert`. Nazwa nie
koliduje z istniejącymi komendami (`/alert`, `/alerts`, `/del` w `PriceAlertCommands`).

### Zakładanie (`/sl -10`, gdy stopu nie ma)

1. Czyta pozycje subkonta. Muszą być **dokładnie dwie, jedna long i jedna short** — to jest para.
   Kierunek bierze z giełdy, więc odwrotna para (short ETH, long BTC) działa tak samo.
2. Odpowiada (potwierdzenie pokazuje, które coiny uznał za parę):

```
🛡 Stop pary ETH/BTC: −10 $
   long ETH 0,29 (1 002 $) · short BTC 0,0104 (998 $)
   wynik teraz: +2,40 $ · do stopu: 12,40 $
   [🔒 BE] [❌ Anuluj]
```

Odmawia, gdy: pozycji jest mniej niż dwie; jest ich więcej („subkonto ma 3 pozycje — stop obsługuje
jedną parę”); obie są w tę samą stronę; coin jest spoza 43 zbieranych rynków (brak cen).

### Przesuwanie (`/sl +0.5`, gdy stop jest)

Scenariusz: stop na −10 $, pozycja się prowadzi, wynik +30 $ → `/sl +0.5` (albo `/sl be`, albo
przycisk 🔒 BE) → stop w zysku. Gdy wynik spadnie do +0,50 $, obie nogi idą do zamknięcia.

```
🔒 Stop ETH/BTC przesunięty: −10 $ → +0,50 $
   wynik teraz: +30,10 $ · do stopu: 29,60 $
```

- Inna wiadomość niż przy zakładaniu (🔒 i „stary → nowy”), żeby było widać, czy stop już był.
- `be` = poziom, przy którym zrealizowany wynik wychodzi ≈ 0 — do ustalenia, czy to 0 $, czy koszt
  zamknięcia obu nóg (prowizje taker, ok. 0,90 $ przy nogach po 1k $).
- Poszerzanie stopu (np. −10 → −20) — do ustalenia: dozwolone z ostrzeżeniem czy zablokowane.
- Każde założenie i przesunięcie trafia do historii (`pair_stop_change`: kiedy, z jakiego poziomu na
  jaki, wynik w tej chwili) — do dziennika zagrań (`scripts/pairs/`).
- Stop w zysku też zamyka po rynku: przy szybkim ruchu BE może wyjść lekko pod zerem (poślizg).

Zakładanie i przesuwanie odmawiają też, gdy poziom ≥ bieżący wynik — zamknęłoby od razu.

### Stan (`/sl`)

```
ETH/BTC  wynik +30,10 $ · stop +0,50 $ · do stopu 29,60 $
   long ETH 0,29 · short BTC 0,0104 · ratio 0,03412
   [🔒 BE] [❌ Anuluj]
```

Przyciski działają jak w `/alerts`: tap zmienia stop i odświeża wiadomość. Bez stopu → „brak aktywnego
stopu” plus pozycje subkonta, jeśli jakieś są.

### Poza komendą

- **Stop zadziałał** → wiadomość 🛑 z wynikiem („zamknij parę” w etapie 0, „obie nogi zamknięte” w
  etapie 2). Stop przestaje być aktywny, ale zostaje w bazie — stary przycisk powie, co się z
  nim stało.
- **Pozycje zamknięte ręcznie** → „pozycje zamknięte ręcznie, stop zakończony”.
- **Dokupienie / redukcja nogi** → stop dalej trzyma swój poziom na tym, co otwarte teraz (po dokupieniu
  ten sam ruch ratio kosztuje więcej, więc stop jest bliżej).
- **Trzecia pozycja na subkoncie przy aktywnym stopie** → ostrzeżenie na Telegramie; stop dalej liczy i
  zamyka tylko swoje dwie nogi.

## Dlaczego stop w $, a nie poziom ratio

Przy równych nogach N: `PnL = N·(ETH/ETH₀ − BTC/BTC₀) = N·(BTC/BTC₀)·(r/r₀ − 1)`.
Wynik zależy nie tylko od ratio — ten sam spadek ratio o 2% kosztuje mniej dolarów, gdy BTC jest 10%
niżej. Ryzyko to dolary, więc wyzwalacz liczy dolary. Poziom ratio z wykresu ETHBTC może być co najwyżej
wygodnym wejściem przeliczanym przy otwarciu (opcjonalnie: aplikacja liczy wielkość nóg
`N = kwota stopu / odległość ratio w %`).

## Pułapki i zabezpieczenia

1. **−10 $ to próg zamykania, nie gwarantowany wynik.** Przy szybkim ruchu wyjdzie −11/−12 $. Jeśli
   zrealizowana strata ma się zmieścić w 10 $, wyzwalać wcześniej (np. −9 $) — do ustalenia.
2. **Prowizje**: taker ok. 0,045% na nogę → zamknięcie dwóch nóg po 1k $ ≈ 0,90 $, otwarcie drugie tyle.
   Do ustalenia, czy wchodzą w 10 $. Funding nie jest w `unrealizedPnl` (rozlicza się w marginie).
3. **Aplikacja leży = nie ma stopu.** Prod to domowy Windows. Opcja: awaryjne stopy na giełdzie na
   każdej nodze daleko (np. przy 3× kwoty stopu); gdy jeden zadziała, aplikacja zamyka drugą nogę.
   Bez aplikacji druga noga zostaje, ale strata ma sufit.
4. **Ślepy stop**: brak ceny ETH lub BTC ze strumienia przez X s → alarm na Telegramie, nie cisza.
5. **Netowanie pozycji na HL**: pozycje na jednym coinie łączą się. Przy jednej parze na osobnym
   subkoncie to nie problem — stąd decyzja „jedna para”. Druga para z tym samym coinem albo inny BTC na
   tym koncie wymagałyby prowadzenia nóg w aplikacji zamiast czytania ich z giełdy.
6. **Klucz**: portfel API (agent) z UI HL — handluje, nie wypłaca. Za subkonto podpisuje z adresem
   subkonta w zleceniu (`vaultAddress`) — **sprawdzić na testnecie**. Klucz i adres subkonta tylko spoza
   repo (zmienne użytkownika na Windowsie), repo jest publiczne. Aplikacja wysyła wyłącznie zlecenia
   reduce-only na coiny zarejestrowanej pary, nigdy większe niż pozycja.
7. **Margin**: w subkoncie cross (nogi się zabezpieczają); izolowany na pozycji likwiduje nogi osobno.

## Etapy i nakład pracy

| Etap | Co | Czas |
| --- | --- | --- |
| **0. Tylko alert** | Odczyt pozycji subkonta, liczenie wyniku na żywo, komenda `/sl` (zakłada, przesuwa, stan, `off`) z przyciskami (🔒 BE, ❌ Anuluj), jedna para naraz, tabele `pair_stop` i `pair_stop_change`, alarm przy braku cen. Przy poziomie stopu wiadomość „zamknij parę” — **bez klucza i bez zleceń**. Od razu sprawdza wyzwalacz na prawdziwych transakcjach. | ok. 2 dni |
| **1. Podpisywanie zleceń** | EIP-712 + msgpack (Java albo osobny proces z oficjalnym SDK w Pythonie), klient `/exchange`, zlecenia za subkonto, testy na testnecie HL. Wspólne z botem (punkt 4 w `TODO.txt`). | 2–3 dni |
| **2. Automatyczne zamykanie** | Obie nogi jednym zleceniem, reduce-only IOC z limitem poślizgu, `cloid` (bez podwójnego wysłania), weryfikacja, ponowienia, alarm. | 1 dzień |
| **Razem wersja z automatycznym SL** | etapy 0–2 | **ok. 5–6 dni** |
| 3. Stopy awaryjne *(opcja)* | Stopy na giełdzie na każdej nodze + zamknięcie drugiej nogi po filu. | ok. 1 dzień |
| 4. Liczenie wielkości nóg *(opcja)* | Z kwoty stopu i poziomu ratio: `N = 10 $ / odległość ratio`. | 0,5 dnia |
| 5. TP na parze *(opcja)* | Zamknięcie przy wyniku ≥ X $. Stopu kroczącego **nie robimy** — zastępuje go ręczne `/sl`. | do wyceny |
| **Razem ze wszystkimi opcjami (bez 5)** | | **ok. 7–8 dni** |

Kolejność: etap 0 jako „wersja na sucho” — kilka zagrań z alertem pokaże, czy stop wyzwala się tam,
gdzie powinien, zanim aplikacja dostanie klucz.

## Otwarte pytania

1. ~~Najpierw tylko alert?~~ **Tak — etap 0 zrobiony 2026-12-19.**
2. Wyzwalać dokładnie przy −10 $, czy wcześniej, żeby zrealizowana strata zmieściła się w 10 $?
   Etap 0: **dokładnie przy poziomie** (sam alert, bez poślizgu). Wrócić przy etapie 2.
3. Prowizje wliczone w 10 $ czy nie? Etap 0: **nie** — wynik to sam ruch cen, bez prowizji i fundingu.
4. Wyzwalacz: etap 0 — **ostatnia transakcja**, bez przeczekiwania knotów. `/sl` pokazuje obok wynik giełdy
   (po cenie mark), więc różnicę widać na żywo.
5. ~~Kilka par naraz?~~ **Rozstrzygnięte 2026-12-19: jedna para** (zob. [Cel](#cel)).
6. Stopy awaryjne na giełdzie (etap 3) — tak czy nie?
7. `be` = 0 $ czy koszt zamknięcia obu nóg? Etap 0: **0 $**.
8. Poszerzanie stopu przez `/sl`: etap 0 — **dozwolone z ostrzeżeniem** w odpowiedzi.

## Wdrożenie etapu 0

Kod: `domain/model/pairstop`, `domain/port/pairstop`, `application/service/pairstop/PairStopService`
(+ `PairStopMessages`), `adapter/inbound/telegram/PairStopCommands`,
`adapter/outbound/hyperliquid/HyperliquidPairPositionSource`, `adapter/outbound/persistence/pairstop`,
`config/PairStopConfig` + `PairStopProperties`. Ceny dostaje w `MarketDataConfig.candleCollectionRunner`
obok alertów cenowych. W prod YAML `pair-stop.enabled: true`.

Kolejność na prodzie:

1. `sql/pair_stop_schema.sql` (tabele `pair_stop`, `pair_stop_change`) **przed** jarką — prod ma
   `validate`, a encje są skanowane także przy wyłączonej funkcji.
2. Zmienna użytkownika `PAIR_STOP_ADDRESS` = adres subkonta z parą (ten sam co `ETHBTC_SUBACCOUNT` w
   `config/pairs.env`). Bez niej start przechodzi, a `/sl` odpowiada, że nie może odczytać pozycji.
3. Jarka z brancha, restart.
4. Sprawdzenie: `/sl` w Telegramie → nogi, wynik, ratio i „giełda: …”. Wynik aplikacji i giełdy powinny
   się różnić o centy (mark vs ostatnia transakcja), nie o dolary.

Ostrzeżenia, które mogą przyjść same: brak ceny nogi > 60 s, brak odczytu pozycji > 5 min, trzecia pozycja
na subkoncie, pozycje zamknięte poza stopem.

## Przed etapem 1 (zlecenia)

Do przygotowania po stronie właściciela, zanim aplikacja dostanie prawo handlu:

1. **Portfel API (agent)** w interfejsie HL: More → API → wygenerować klucz, zatwierdzić podpisem portfela
   głównego. Może handlować, **nie może wypłacać**. Nadać nazwę (np. `tradeengine-pair-stop`) i ważność.
2. **Sprawdzić, czy ten klucz może składać zlecenia za subkonto** (`vaultAddress` = adres subkonta) — na
   testnecie, zanim cokolwiek pójdzie na prawdziwe konto.
3. **Konto na testnecie** (`app.hyperliquid-testnet.xyz`, testowe USDC z faucetu) z tą samą parą — etap 1
   testujemy tam.
4. **Gdzie trzymać klucz prywatny agenta**: zmienna użytkownika na Windowsie `PAIR_STOP_AGENT_KEY`
   (`pair-stop.agent-key` w `application-prod.yml`), nigdy w repo. Osobny klucz na prod i na testnet. Już
   przygotowane: `AgentKey` sprawdza format przy starcie, w logu tylko „ustawiony” albo błąd bez wartości; w etapie 0
   zły klucz nie przerywa startu, w etapie 1 będzie przerywał.

**Testnet (2026-12-19).** Agent `tradeEngine` zatwierdzony do 2027-06-17. Konto testnetowe i subkonto pary na
mainnecie są w trybie **`unifiedAccount`** (`userAbstraction`), więc test odpowiada produkcji. W tym trybie
USDC na spocie jest zabezpieczeniem perpów: nie trzeba go przelewać, a `marginSummary.accountValue` pokazuje
tylko zajęty margin, nie kapitał. Pozycje w `clearinghouseState` mają ten sam kształt (sprawdzone na shorcie
BTC, cross 20x), więc odczyt nóg działa bez zmian. Ceny testnetu są inne niż na mainnecie (BTC ~46 300), więc
test na testnecie potrzebuje cen z testnetu, a nie ze strumienia świec.

**Etap 1 — podpisywanie działa (2026-12-19).** `HyperliquidSigner` (EIP-712 przez web3j, własny msgpack w
`HyperliquidMsgpack`) daje podpisy identyczne z oficjalnym SDK co do bajta (`HyperliquidSignerTest`, wektory z
`src/test/resources/hyperliquid/signing_vectors.py`). `HyperliquidExchange` składa i anuluje zlecenia. Na
testnecie, z konta głównego (subkonta na testnecie nie dało się założyć): zlecenie ALO kupna ETH za pół ceny
przyjęte, widoczne w `openOrders`, anulowane, `openOrders` puste. Numery rynków różnią się między siecią
testową i główną (BTC 3/0, ETH 4/1), więc zawsze czytane z `meta`. Zamykanie też jest gotowe:
`HyperliquidPairCloser` zamyka obie nogi jednym wywołaniem (IOC reduce-only, granica środek ± 1% zaokrąglona na
naszą niekorzyść), sprawdza pozycje i robi jedną drugą próbę. `PairStopService` przy `pair-stop.auto-close`
wysyła alert „Zamykam parę”, zamyka na osobnym wątku i przysyła raport (zamknięta z wynikiem bez prowizji albo
„ZAMKNIJ RĘCZNIE” z tym, co zostało). Na produkcji `auto-close: false` (zmienna `PAIR_STOP_AUTO_CLOSE`, bez nowej jarki).

**Test zamknięcia na testnecie (2026-12-19, 22:52).** Stop −0,50 $ wystrzelił przy −7,56 $: tuż przed nim
dołożony short BTC 0,12646 (ok. 5 900 $) wszedł w płytką księgę testnetu z natychmiastową stratą. Obie nogi
zamknięte jednym wywołaniem za pierwszą próbą w ok. 1 s (ETH 4 fille, BTC 21), pozycje puste, wynik w raporcie
−16,62 $ równy `closedPnl` giełdy co do centa, prowizje 2,84 $. Poprawki po teście: odczyt pozycji co 5 s zamiast
30 s, prowizje w raporcie (z `userFillsByTime` po oid). Zostało: test zamknięcia na testnecie,
ceny z testnetu w samej aplikacji, test na subkoncie (`vaultAddress`) na mainnecie małą parą, potem włączenie.
5. Decyzje z [Otwartych pytań](#otwarte-pytania) 2, 3, 6 — przy automatycznym zamykaniu poślizg i prowizje
   przestają być teorią.
