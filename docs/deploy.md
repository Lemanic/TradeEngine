# Deploy na prod (Windows) — flow docelowy

Stan na 2026-12-22. Wszystkie cztery etapy są w kodzie i przechodzą test na Windowsie w CI; na maszynie prod nic
jeszcze nie jest zainstalowane — patrz [Instalacja](#instalacja--raz-przy-maszynie).

## W skrócie

```
Mac:     zmiana (+ migracja SQL, jeśli trzeba) → PR → CI zielone → merge → git tag vRRRR.MM.DD → push taga
GitHub:  release.yml: testy → tradeengine.jar + sha256 + atestacja → GitHub Release
Prod:    Harmonogram zadań co 5 min: deploy.ps1 -Scheduled → nowy release? → pobierz → sprawdź → stop usługi
         → podmień jarkę → start → Flyway migruje → health + wersja
         ├─ OK      → ✅ na Telegramie
         └─ nie OK  → poprzednia jarka z powrotem → ❌ na Telegramie, ta wersja nie będzie ponawiana
```

Na prodzie nikt nie uruchamia `deploy.ps1` — robi to zadanie w Harmonogramie, więc **push taga = wdrożenie**,
zwykle w ciągu 5 minut od opublikowania releasu.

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
6. **Prod: nic.** Zadanie w Harmonogramie samo wykryje release w ciągu 5 minut. Od razu, bez czekania: w PowerShellu
   jako administrator `.\deploy.ps1` w katalogu aplikacji (przy maszynie albo zdalnie, patrz
   [Dostęp awaryjny](#dostęp-awaryjny-tailscale)).
7. **Telegram:** ✅ wdrożony / ❌ nieudany, wróciłem do X / 🛑 nie działa — interwencja.

## Co robi `deploy.ps1`

| Krok | Co | Gdy się nie uda |
| --- | --- | --- |
| 1 | Najnowszy release z GitHuba (albo `-Version`) | kod 3, nic nie ruszone |
| 2 | Jeśli ta wersja już działa — koniec | kod 0 (tak wygląda 99% przebiegów z Harmonogramu) |
| 3 | Pobranie jarki i sumy, SHA-256 musi się zgadzać, `build.version` w jarce = wersja releasu | kod 3, nic nie ruszone, ⚠️ na Telegramie; zła suma / wersja = wersja nieudana |
| 4 | Atestacja (`gh attestation verify`), jeśli jest `gh` z logowaniem; `-RequireAttestation` robi z tego warunek | ostrzeżenie albo kod 3 |
| 5 | Stop usługi (Ctrl+C → łagodne zamknięcie Springa, 60 s, potem kill) | — |
| 6 | `tradeengine.jar` → `tradeengine.jar.bak`, nowa jarka na jego miejsce | — |
| 7 | Start usługi; Flyway wykonuje nowe migracje, Hibernate waliduje | — |
| 8 | Czekanie (do 5 min) na `/actuator/health` = UP i `/actuator/info` = nowa wersja | rollback: `.bak` z powrotem, start, kod 1, ❌; wersja nieudana |
| 9 | Rollback też nie wstał (albo nie było poprzedniej jarki) | kod 2, 🛑 — ręcznie; wersja nieudana |

Inne:
- `.\deploy.ps1 -Rollback` — zamienia `tradeengine.jar` z `.bak` (drugi raz wraca). Po automatycznym rollbacku `.bak`
  znowu wskazuje wersję sprzed nieudanego deployu. **Wstrzymuje automat** (niżej).
- `.\deploy.ps1 -Version 2026.12.20` — dowolny starszy release (cofnięcie o więcej niż jedną wersję). Też
  wstrzymuje automat.
- Jeden deploy naraz (mutex) — ręczny i ten z Harmonogramu się nie nałożą.
- Log: `logs\deploy.log` (tylko przebiegi, które coś zrobiły); `logs\deploy-last-run.txt` — co zrobił ostatni
  przebieg, także ten z Harmonogramu, który nic nie robił; log aplikacji: `logs\tradeengine-service.out.log`
  (WinSW, rotacja po 10 MB).
- Rollback nie cofa migracji. Dlatego migracje mają być addytywne — stara jarka działa na nowym schemacie.

## Automat (zadanie w Harmonogramie)

Zadanie `tradeengine-deploy` (zakłada je `schedule.ps1`) co 5 minut uruchamia `deploy.ps1 -Scheduled`, na koncie
użytkownika (S4U — bez zapisanego hasła) z najwyższymi uprawnieniami, także gdy nikt nie jest zalogowany.
Maszyna sama pyta GitHuba — **pull, nie push**: żadnego runnera GitHuba ani otwartego portu na prodzie (na publicznym
repo PR z forka mógłby wykonać kod na maszynie). GitHub API bez tokena: 60 zapytań/h, automat robi 12.

Przebieg z Harmonogramu różni się od ręcznego trzema zasadami — bez nich automat byłby gorszy od ręcznego deployu:

| Sytuacja | Automat | Ręcznie |
| --- | --- | --- |
| Wersja się nie udała (rollback, nie wstała, zła suma / `build.version`) | pomija ją, aż pojawi się nowszy release — inaczej co 5 min próba, rollback i ❌ | `.\deploy.ps1 -Version X` próbuje jeszcze raz; udany deploy zdejmuje ją z listy |
| Po `-Rollback`, `-Version` albo `-Hold` | **wstrzymany**: nic nie robi; o nowym releasie powie raz: ⏸ na Telegramie | `.\deploy.ps1 -Resume` wznawia (zrobi to następny przebieg), zwykłe `.\deploy.ps1` też — wdraża najnowszy od razu |
| Usługa zatrzymana albo z ręcznym startem | nie rusza jej | — |

- Błąd sieci przy pobieraniu nie jest „wersją nieudaną” — następny przebieg spróbuje znowu, bez wiadomości.
- Stan automatu: `deploy-state\hold.txt` (od kiedy i dlaczego wstrzymany), `deploy-state\failed-versions.txt`.
- Wyłączenie na dłużej: `.\deploy.ps1 -Hold` (zadanie zostaje) albo `.\schedule.ps1 -Remove` (zadanie znika;
  `.\schedule.ps1` zakłada je z powrotem).
- **Skrypty deployu same się nie aktualizują**: release niesie tylko jarkę. Nowy `deploy.ps1` z repo trzeba
  skopiować do katalogu aplikacji (zdalnie: [Dostęp awaryjny](#dostęp-awaryjny-tailscale)).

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
2. Skopiować na maszynę katalog `deploy\windows\` z repo (4 pliki: `install.ps1`, `deploy.ps1`, `schedule.ps1`,
   `tradeengine-service.xml.template`); bez logowania: github.com/Lemanic/TradeEngine → Code → Download ZIP.
3. PowerShell jako administrator:
   ```
   Set-ExecutionPolicy -Scope Process Bypass
   .\install.ps1 -AppDir <katalog, z którego chodziła jarka>
   ```
   Sprawdza Javę 25 i wolny port 8080, pobiera WinSW 2.15.0 (suma przypięta w skrypcie), instaluje usługę — pyta
   o konto (`.\<użytkownik>`) i hasło (przy koncie Microsoft: hasło konta Microsoft, nie PIN), na „log on as
   a service” odpowiedzieć `y` — i od razu robi pierwszy deploy najnowszego releasu. **Dopiero gdy ten się uda,
   zakłada zadanie w Harmonogramie** (`schedule.ps1`).
4. Jeśli aplikacja nie wstaje z błędem o nierozwiązanym `${…}` (usługa nie widzi zmiennych User):
   ```
   .\install.ps1 -AppDir <ten sam katalog> -CopyUserVariables
   .\deploy.ps1 -Force
   ```
   Wtedy po każdej zmianie zmiennej User trzeba powtórzyć `-CopyUserVariables` i zrestartować usługę. Po udanym
   deployu założyć zadanie: `.\schedule.ps1`.
5. Pierwszy start z Flywayem: w logu `Migrating schema "public" to version "1"`, w bazie tabela
   `flyway_schema_history` z wierszami `0` (baseline) i `1`.
6. Zadanie: `Get-ScheduledTask tradeengine-deploy`; po 5 minutach `logs\deploy-last-run.txt` ma wpis
   `scheduled exit 0: … already deployed`.
7. [Dostęp awaryjny](#dostęp-awaryjny-tailscale) — przy tej samej wizycie, póki jest się przy maszynie.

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
4. Po naprawie: zatrzymać starą jarkę (Ctrl+C), przywrócić automatyczny start, powtórzyć deploy, a po udanym
   założyć zadanie (przy nieudanym pierwszym deployu `install.ps1` go nie zakłada):
   ```
   sc.exe config tradeengine start= delayed-auto
   .\deploy.ps1
   .\schedule.ps1
   ```

Po pierwszym udanym deployu ta procedura nie jest już potrzebna: nieudana wersja wraca sama do poprzedniej (kod 1, ❌).

Niesprawdzone przed pierwszą instalacją (wszystko inne przechodzi test na Windowsie w CI, gdzie usługa i zadanie
działają jako SYSTEM):
- czy usługa na koncie użytkownika widzi jego zmienne User (stąd punkt 4);
- czy zadanie S4U na tym koncie (zwłaszcza połączonym z kontem Microsoft) startuje i widzi zmienne User — jeśli ✅
  z automatu nie przychodzą, a w `logs\deploy.log` jest `No TELEGRAM_BOT_TOKEN`: Harmonogram zadań → zadanie →
  Właściwości → „Uruchom niezależnie od tego, czy użytkownik jest zalogowany” z zapisanym hasłem;
- wersja Postgresa (Flyway 11.7) i uprawnienia `DB_USER` do tworzenia tabel.

## Dostęp awaryjny (Tailscale)

Na awarie poza aplikacją — Postgres, dysk, Windows, sam skrypt — i do `-Rollback` / `-Resume` / kopiowania nowego
`deploy.ps1` bez jechania do maszyny. Tailscale to prywatna sieć między Makiem a maszyną: nic nie jest wystawione
do internetu. (SSH przez istniejący Cloudflare Tunnel też by działał, ale wymaga `cloudflared` na Macu i polityki
Access — więcej elementów do zepsucia.)

Raz, przy maszynie:
1. Tailscale na Windowsie (tailscale.com/download), logowanie kontem z 2FA. W ikonie w zasobniku: **Preferences →
   Run unattended** — działa po restarcie Windowsa, zanim ktokolwiek się zaloguje.
2. Konsola Tailscale (login.tailscale.com) → Machines → ta maszyna → **Disable key expiry** — inaczej po 180 dniach
   dostęp po cichu znika, akurat wtedy, gdy będzie potrzebny.
3. Serwer SSH (działa też na Windows Home, w przeciwieństwie do pulpitu zdalnego), PowerShell jako administrator:
   ```
   Add-WindowsCapability -Online -Name OpenSSH.Server~~~~0.0.1.0
   Set-Service sshd -StartupType Automatic; Start-Service sshd
   Set-NetFirewallRule -Name OpenSSH-Server-In-TCP -RemoteAddress 100.64.0.0/10   # tylko z sieci Tailscale
   ```
4. Klucz z Maca (`~/.ssh/id_ed25519.pub`) do `C:\ProgramData\ssh\administrators_authorized_keys` (konto jest
   administratorem; przy koncie Microsoft hasło przez SSH bywa kłopotliwe — klucz omija ten problem):
   ```
   icacls C:\ProgramData\ssh\administrators_authorized_keys /inheritance:r /grant "Administrators:F" /grant "SYSTEM:F"
   ```

Na Macu: Tailscale tym samym kontem, potem `ssh <użytkownik>@<nazwa maszyny w Tailscale>` — sesja administratora,
`powershell`, `cd <katalog aplikacji>` i dalej jak przy maszynie (`.\deploy.ps1 -Rollback`, `Get-Content
logs\deploy.log -Tail 50`, `Restart-Service tradeengine`).

## Zanim tag = prod (ustawienia GitHuba)

Od etapu 4 każdy, kto może założyć tag `v*` na masterze, wdraża na prod. Zmiany w ustawieniach repo i konta robi
właściciel:
- Settings → Rules → Rulesets: tworzenie tagów `v*` tylko dla admina;
- przegląd współpracowników z prawem zapisu (dziś jeden) — zapis = możliwość założenia taga;
- 2FA na koncie GitHub;
- opcjonalnie ruleset na mastera: merge tylko przy zielonym CI (dziś to umowa, nie blokada);
- opcjonalnie `-RequireAttestation` z zalogowanym `gh` na maszynie — odradzane: token GitHuba na prodzie to
  kolejny sekret, a suma SHA-256 z releasu po HTTPS wystarcza.
