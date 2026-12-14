# Akumulacja momentum: zasady gry (stan na 2026-12-14)

Liczby, z których wynikają te zasady, są w `docs/momentum-accumulation-research.md`, części 3.29–3.31.

Plik `momentum-accumulation-leverage-rules.txt` (2026-12-11) opisuje starszy wariant: lewar 2x, core 50% z każdego
zakupu, zakup za 20% kapitału. **Nie jest już aktualny.**

## A. Kto co robi

- **Bot podaje alerty**, a na sucho prowadzi wirtualne konta i porównuje je z HODL. Na sucho działają trzy przebiegi:
  BTC H4, BTC H8 i TAO.
- **Decyzje podejmuje właściciel, ręcznie.**
  - Kupno idzie według drabinki z części C.
  - Sprzedaż na razie zależy od bieżącej oceny rynku (część D), dopóki nie da się jej zapisać jako reguły.
  - Każdą decyzję zapisuje się w dzienniku (część H).

## B. Sygnały

Wszystkie sygnały liczone są na wt1 WaveTrend (9, 12, 3), tylko na zamkniętych świecach. Sprzedaż to lustro zakupu.

| Rynek | Kupno | Sprzedaż | Status |
| --- | --- | --- | --- |
| **BTC, para H8 (podstawowa)** | H8 > M10 > M5, wt1 < −50 / −50 | H12 > M10 > M5, wt1 > +50 / +40 | na sucho od 12.2026 |
| BTC, para H4 | H4 > M15 > M5, −60 / −50 | D1 > M15 > M5, +40 / +40 | na sucho od 12.12.2026 |
| TAO | H8 > M10 > M5, −60 / −50 | D2 > M10 > M5, +30 / +40 | na sucho od 12.2026 |

Mechanika jednego sygnału, na przykładzie kupna H8:

1. **Cykl** zaczyna się, gdy zamyka się świeca H8 z wt1 < −50 w fali w dół (wt1 < wt2). Kończy się 3 świece H8 po
   dołku H8.
2. **Okno** otwiera zamknięta świeca M10 z wt1 < −50 w fali w dół. Trwa do dołka tej fali.
3. **Zakup** to pierwszy dołek M5 w oknie (wt1 przecina wt2 w górę), po cenie zamknięcia tej świecy.
4. W jednym oknie jest jeden zakup. Każdy kolejny zakup w tym samym cyklu musi być co najmniej 1% niżej od poprzedniego.

## C. Kupno: drabinka

1. **Seria zakupów** to kolejne alerty kupna bez sprzedaży pomiędzy.
2. Wielkość zakupu w serii, liczona od bieżącego kapitału handlowego (gotówka + BTC handlowe po bieżącej cenie; core
   się do niego wlicza, skarbiec nie):
   - pierwszy zakup: **10%**;
   - drugi: **25%**;
   - trzeci: **50%**;
   - czwarty: **cała reszta gotówki**.
3. **Każda sprzedaż zeruje drabinkę.** Następny alert kupna znów kupuje za 10%.
4. Jeśli nie ma gotówki, alert przepada.
5. Przy alercie kupna najpierw kupuje się spot do skarbca za odłożony zysk (część E), a dopiero potem idzie drabinka.

## D. Core i sprzedaż

6. **Core to 30% kapitału handlowego trzymane w BTC.** Nigdy się go nie sprzedaje. Działa jak podłoga: po każdej
   sprzedaży wartość BTC musi wynosić co najmniej 30% kapitału.
7. **Do sprzedaży jest tylko BTC ponad core.**
8. **Ile sprzedać na jednym alercie sprzedaży: od 50% do 100% tej nadwyżki.** Na razie decyduje właściciel:
   - alert razem z poziomem kluczowym oznacza większą sprzedaż;
   - sprzedaż bez alertu powinna być mała, 5–10%.
9. **Hamulec, opcjonalny:** w jednej serii sprzedaży nie sprzedaje się więcej niż 80% pozycji z chwili pierwszego
   alertu tej serii. Hamulec działa razem z core, a nie zamiast niego. Sam hamulec nie wystarcza: po kilku seriach
   z małymi zakupami pozycja kurczy się wtedy do zera (część I).

## E. Zysk do skarbca

10. **Zysk** z jednej sprzedaży to (cena sprzedaży − średni koszt BTC handlowego) × sprzedane BTC. Średni koszt to
    średnia ważona zakupów; sprzedaż go nie zmienia.
11. **50% zysku odkłada się na bok.** Przy najbliższym alercie kupna kupuje się za to spot, który trafia do
    **skarbca**.
12. Skarbca **nigdy się nie sprzedaje** i nie wlicza do kapitału, od którego liczy się drabinkę ani core.

## F. Lewar

13. **Na teraz: 1x, bez pożyczki.**
14. **Do decyzji: BTC z rdzeniem 1x i dokładkami do 2x** (część 3.30 badań). Dokładka to paczka 25% kapitału, bez SL.
    - Lata 2022–2025: 36 startów, 0 likwidacji, w najgorszym momencie do likwidacji brakowało 36% spadku.
    - Lata 2018–2021: do 6 likwidacji na 29 okien (COVID, maj 2021).
    - Przy obecnych ~47k BTC jest po spadku ze 126k, czyli w bessie. Nie włączać tego bez osobnej decyzji.
15. **TAO (na sucho): HODL plus nakładka do 1,25x**, paczka 25%, TP +5% od średniej ceny dokładek, bez SL.
16. **Na sucho, BTC H4 i H8 mają osobny plan wielkości, „budżet do dna”:**
    - 500 + 500 USD przy 35k;
    - strefa zakupów do 30k;
    - podłoga przetrwania 20k;
    - limit 2x.

    To inny model niż drabinka z części C. Na razie służy tylko do porównania.

## G. Jak mierzymy

17. Wynik porównuje się z HODL kupionym w dniu startu, w USD i w sztukach BTC (konto/HODL). Wynik liczony jest co
    miesiąc.
18. **Punkt kontrolny: BTC pierwszy raz dotyka 97k.** Wtedy powstaje raport: konta na sucho i ręczne decyzje wobec
    twardego HODL.
19. Wynik ręcznego backtestu od 13.06 do 1.11.2022, przy kapitale startowym 1000 USD:

    | Reguła | Wynik |
    | --- | --- |
    | HODL od 13.06 | −8,8% |
    | core 30%, cała nadwyżka na alert, 50% zysku do skarbca | +30,2% |
    | najlepsza reguła (sprzedawać wszystko) | +33,8% |

    Okres był boczny, więc wygrywało sprzedawanie dużo. W hossie kolejność się odwraca.

## H. Dziennik decyzji

Dziennik ma pozwolić z czasem zapisać sprzedaż jako regułę. Przy każdym zakupie i każdej sprzedaży zapisuje się:

- datę i godzinę;
- cenę;
- alert: który (H8 / H4 / brak);
- wielkość jako % kapitału albo % pozycji;
- powód: poziom kluczowy, struktura, kolejny poziom w serii albo „na czuja”;
- pewność w skali 1–3.

Po 2–3 kwartałach z dziennika szuka się reguły, na przykład: większa sprzedaż przy alercie razem z poziomem
kluczowym, mała bez alertu, sprzedaż rozłożona na kilka poziomów w jeden dzień. Taką regułę da się wtedy przetestować
w backteście.

## I. Dlaczego core jako % kapitału, a nie „maks. X% od alertu”

Na danych z 2022 oba sposoby dają prawie to samo:

| Sposób | Wynik | Odpowiednik |
| --- | --- | --- |
| maks. 80% pozycji na serię | +33,3% | core 20% (+33,2%) |
| maks. 70% pozycji na serię | +31,7% | core 30% (+31,5%) |

Core jako % kapitału ma trzy przewagi:

- nie maleje, gdy zakupy w serii były małe;
- nie zależy od tego, kiedy zaczęła się seria sprzedaży;
- da się go sprawdzić jednym spojrzeniem na konto.

„Maks. X% od alertu” zostawia za każdym razem 20–30% pozycji z chwili tego alertu. Po serii, w której kupiło się tylko
za 10%, zostaje więc 2–3% kapitału. Po kilku takich seriach core praktycznie znika.

## J. Otwarte

- Zapisać sprzedaż jako regułę (z dziennika, część H).
- Kolejny kwartał ręcznego backtestu: właściciel dostarczy poziomy.
- Puścić te reguły wyjścia na alertach bota H8 z lat 2022–2025 (bessa, okres boczny i hossa w jednym przebiegu).
- Podjąć decyzję o dokładkach do 2x na BTC.
- Zrobić raport przy BTC 97k.
