# Deploy na prod (Windows) — flow docelowy

Stan na 2026-12-22. Etapy 1–3 są w kodzie, etap 4 (deploy bez dotykania maszyny) jest zaplanowany — oznaczony niżej.

## W skrócie

```
Mac:     zmiana (+ migracja SQL, jeśli trzeba) → PR → CI zielone → merge → git tag vRRRR.MM.DD → push taga
GitHub:  release.yml: testy → tradeengine.jar + sha256 + atestacja → GitHub Release
Prod:    deploy.ps1: pobierz → sprawdź → stop usługi → podmień jarkę → start → Flyway migruje → health + wersja
         ├─ OK      → ✅ na Telegramie
         └─ nie OK  → poprzednia jarka z powrotem → ❌ na Telegramie
```

Etap 4: na prodzie nikt nie uruchamia `deploy.ps1` — robi to Harmonogram zadań co kilka minut, więc **push taga
= wdrożenie**.

## Zwykła zmiana, krok po kroku

1. **Kod.** Jeśli zmienia schemat bazy (nowa tabela, kolumna, wartość enuma w starych tabelach), w tym samym PR
   nowy plik `src/main/resources/db/migration/V<n>__opis.sql`. Bez psql, bez kolejności „SQL przed jarką”.
   - Nowa kolumna w tabeli z danymi: `DEFAULT` albo `NULL` — inaczej migracja padnie na danych z produ.
   - Zmergowanej migracji nigdy się nie zmienia; poprawka = kolejny `V<n+1>`.
2. **PR.** CI (`ci.yml`) buduje i puszcza wszystkie testy, w tym migracje na prawdziwym Postgresie. Czerwone = nie
   mergować. Zmiany w `deploy/windows/**` dodatkowo testuje `deploy-test.yml` na Windowsie.
3. **Merge do mastera.**
4. **Tag** — data, drugi tego samego dnia z `.2`:
   ```
   git checkout master && git pull
   git tag v2026.12.22 && git push origin v2026.12.22
   ```
   Release **nie tworzy się ręcznie w przeglądarce** — robi go workflow (ręczny release bez jarki blokuje workflow).
5. **Release.** `release.yml` sprawdza, że tag jest na masterze, buduje z testami, publikuje `tradeengine.jar`,
   `tradeengine.jar.sha256` i atestację. ~1,5 min.
6. **Prod.**
   - dziś (etap 3): w PowerShellu jako administrator `C:\…\app\deploy.ps1` (katalog aplikacji, patrz niżej);
   - etap 4: nic — zadanie w Harmonogramie samo wykryje release w ciągu kilku minut.
7. **Telegram:** ✅ wdrożony / ❌ nieudany, wróciłem do X / 🛑 nie działa — interwencja.

## Co robi `deploy.ps1`

| Krok | Co | Gdy się nie uda |
| --- | --- | --- |
| 1 | Najnowszy release z GitHuba (albo `-Version`) | kod 3, nic nie ruszone |
| 2 | Jeśli ta wersja już działa — koniec | kod 0 (tak będzie wyglądać 99% przebiegów z Harmonogramu) |
| 3 | Pobranie jarki i sumy, SHA-256 musi się zgadzać, `build.version` w jarce = wersja releasu | kod 3, nic nie ruszone, ⚠️ na Telegramie |
| 4 | Atestacja (`gh attestation verify`), jeśli jest `gh` z logowaniem; `-RequireAttestation` robi z tego warunek | ostrzeżenie albo kod 3 |
| 5 | Stop usługi (Ctrl+C → łagodne zamknięcie Springa, 60 s, potem kill) | — |
| 6 | `tradeengine.jar` → `tradeengine.jar.bak`, nowa jarka na jego miejsce | — |
| 7 | Start usługi; Flyway wykonuje nowe migracje, Hibernate waliduje | — |
| 8 | Czekanie (do 5 min) na `/actuator/health` = UP i `/actuator/info` = nowa wersja | rollback: `.bak` z powrotem, start, kod 1, ❌ |
| 9 | Rollback też nie wstał (albo nie było poprzedniej jarki) | kod 2, 🛑 — ręcznie |

Inne:
- `.\deploy.ps1 -Rollback` — zamienia `tradeengine.jar` z `.bak` (drugi raz wraca). Po automatycznym rollbacku `.bak`
  znowu wskazuje wersję sprzed nieudanego deployu.
- `.\deploy.ps1 -Version 2026.12.20` — dowolny starszy release (cofnięcie o więcej niż jedną wersję).
- Jeden deploy naraz (mutex) — ręczny i ten z Harmonogramu się nie nałożą.
- Log: `logs\deploy.log`; log aplikacji: `logs\tradeengine-service.out.log` (WinSW, rotacja po 10 MB).
- Rollback nie cofa migracji. Dlatego migracje mają być addytywne — stara jarka działa na nowym schemacie.

## Usługa Windows (WinSW)

- Nazwa `tradeengine`, start automatyczny (opóźniony — po sieci i Postgresie), po awarii restart po 20 s / 60 s /
  5 min (licznik awarii zeruje się po godzinie bez awarii).
- Katalog roboczy = katalog, z którego jarka chodziła dotąd: tam są pliki kont na sucho (`accumulation-*.json`).
  W innym katalogu konta wystartowałyby od zera — dlatego `install.ps1` bez tych plików odmawia.
- Działa na koncie użytkownika (nie SYSTEM), żeby widziała te same zmienne User co konsola. Zmiana zmiennej:
  `Restart-Service tradeengine` (zamiast „zamknij okno terminala i otwórz nowe”).
- Port 8080 jak dotąd (tunel Cloudflare); actuator na `127.0.0.1:8091`, tylko lokalnie.
- Komendy (PowerShell jako administrator): `Get-Service tradeengine`, `Restart-Service tradeengine`,
  `Stop-Service tradeengine`.

## Instalacja — raz, przy maszynie

1. Zatrzymać jarkę w oknie terminala (Ctrl+C). Dwie naraz = dwa boty Telegrama na jednym tokenie (409).
2. Skopiować na maszynę katalog `deploy\windows\` z repo (3 pliki: `install.ps1`, `deploy.ps1`,
   `tradeengine-service.xml.template`).
3. PowerShell jako administrator:
   ```
   Set-ExecutionPolicy -Scope Process Bypass
   .\install.ps1 -AppDir <katalog, z którego chodziła jarka>
   ```
   Sprawdza Javę 25 i wolny port 8080, pobiera WinSW 2.15.0 (suma przypięta w skrypcie), instaluje usługę — pyta
   o konto (`.\<użytkownik>`) i hasło (przy koncie Microsoft: hasło konta Microsoft, nie PIN), na „log on as
   a service” odpowiedzieć `y` — i od razu robi pierwszy deploy najnowszego releasu.
4. Jeśli aplikacja nie wstaje z błędem o nierozwiązanym `${…}` (usługa nie widzi zmiennych User):
   ```
   .\install.ps1 -AppDir <ten sam katalog> -CopyUserVariables
   .\deploy.ps1 -Force
   ```
   Wtedy po każdej zmianie zmiennej User trzeba powtórzyć `-CopyUserVariables` i zrestartować usługę.
5. Pierwszy start z Flywayem: w logu `Migrating schema "public" to version "1"`, w bazie tabela
   `flyway_schema_history` z wierszami `0` (baseline) i `1`.

### Gdy pierwszy deploy się nie uda

Przy pierwszym deployu nie ma do czego wrócić: `tradeengine.jar.bak` powstaje dopiero przy drugim, a dotychczasowej
jarki z Dysku skrypt nie podstawi — nie ma actuatora, więc nie przeszłaby sprawdzenia. Kończy się kodem 2 i 🛑,
a usługa ustawiona na automatyczny start podnosi zepsutą jarkę w kółko. Dlatego **przed instalacją nie kasować
starej jarki ani sposobu, w jaki była uruchamiana**.

1. Zatrzymać usługę i wyłączyć jej automatyczny start (inaczej wróci po restarcie Windowsa albo po awarii i będą
   dwa boty Telegrama oraz zajęty port 8080):
   ```
   Stop-Service tradeengine
   sc.exe config tradeengine start= demand
   ```
2. Uruchomić starą jarkę tak jak dotąd, w tym samym katalogu. Deploy nie rusza plików kont na sucho
   (`accumulation-*.json`). Schemat po V1 tylko się rozszerzył (tabele, kolumny, pełne CHECK-i enumów), więc stara
   jarka przechodzi na nim `validate`; nieudana migracja niczego nie zostawia — Postgres cofa ją w całości.
3. Przyczyna: `logs\deploy.log` i `logs\tradeengine-service.out.log` (ostatnie 40 linii skrypt wypisał już na
   ekran). Najczęściej:
   - nierozwiązane `${…}` — usługa nie widzi zmiennych User, punkt 4 instalacji (`-CopyUserVariables`);
   - błąd Flywaya — wersja Postgresa albo brak prawa `DB_USER` do tworzenia tabel;
     `SELECT * FROM flyway_schema_history` mówi, czy cokolwiek się wykonało.
4. Po naprawie: zatrzymać starą jarkę (Ctrl+C), przywrócić automatyczny start i powtórzyć deploy:
   ```
   sc.exe config tradeengine start= delayed-auto
   .\deploy.ps1
   ```

Po pierwszym udanym deployu ta procedura nie jest już potrzebna: nieudana wersja wraca sama do poprzedniej (kod 1, ❌).

Niesprawdzone przed pierwszą instalacją (wszystko inne przechodzi test na Windowsie w CI): czy usługa na koncie
użytkownika widzi jego zmienne User (stąd punkt 4), wersja Postgresa (Flyway 11.7) i uprawnienia `DB_USER` do
tworzenia tabel.

## Etap 4 — deploy bez dotykania maszyny (zaplanowany)

- **Zadanie w Harmonogramie** co ~5 min uruchamia `deploy.ps1`, na koncie użytkownika z najwyższymi uprawnieniami,
  „bez względu na to, czy użytkownik jest zalogowany”. Bez nowego releasu kończy się w sekundę (krok 2), GitHub API
  bez tokena pozwala na 60 zapytań/h — 12/h wystarcza.
- **Pull, nie push**: maszyna sama pyta GitHuba. Żadnego runnera GitHuba ani otwartego portu na prodzie —
  na publicznym repo PR z forka mógłby wykonać kod na maszynie.
- **Dostęp awaryjny**: Tailscale (RDP/SSH z Maca) albo SSH przez Cloudflare Tunnel — na wypadek awarii poza
  aplikacją (Postgres, dysk, sam skrypt).
- **Zanim tag = prod**: tagi `v*` tylko dla admina (Settings → Rules → Rulesets), przegląd uprawnień
  współpracowników repo, 2FA na koncie GitHub. Opcjonalnie `-RequireAttestation` z zalogowanym `gh`.
