# Audyt funkcjonalny ApplicationSupport — 28 listopada 2026

## Zakres i pochodzenie dowodów

Raport zakresu inicjatywy stabilizacyjnej; obserwacje stagingu z 28 listopada, końcowa weryfikacja CI z 29 listopada 2026. Inwentaryzacja obejmuje 37 istniejących identyfikatorów z `config/regression-features.json`. Link do testu oznacza powiązanie, a nie potwierdzenie wszystkich scenariuszy funkcji. Wyniki automatyczne, obserwacje stagingu i akceptację u dostawcy raportujemy osobno. Brak testu nie jest wynikiem PASS.

Punkt wyjścia: `origin/main` = `1101c14749f88ebda7e0c395b451e80fccb01f64`, po scaleniu PR #165–#171. [CI main](https://github.com/Spodyn/ApplicationSupport/actions/runs/46153518193) ma osiem zakończonych sukcesem zadań; [wdrożenie staging](https://github.com/Spodyn/ApplicationSupport/actions/runs/46154407145) zakończyło się sukcesem dla tego SHA. To dowody GitHub, nie niezależny odczyt rewizji z publicznego runtime. Publiczny odczyt rewizji: NOT TESTED.

Obserwacje wykonano przez połączone rozszerzenie Brave na `https://application-support.duckdns.org`, kontem administratora, bez zmieniania wspólnych polityk, kalendarza, uprawnień, sekretów i resync. Nie uruchomiono dodatkowych dostawców. Dostęp do bieżących ticketów Jira jest BLOCKED: połączony konektor zwraca HTTP 403 (aplikacja nie jest zainstalowana w instancji). Obowiązują aktualne polecenia właściciela i zamrożone dokumenty repozytorium.

## Potwierdzone usterki i luki

| ID | Priorytet | Oczekiwane / zaobserwowane / przyczyna | Stan i dalsza weryfikacja |
| --- | --- | --- | --- |
| AUDIT-SLA-01 | P1 | Po terminie opóźnienie FRT/NRT rośnie również poza godzinami pracy (doprecyzowanie właściciela 28.11). W sobotę badge FRT pozostaje `7 hrs 45 mins 0 secs overdue`. Backend mierzy zaległość w czasie roboczym; frontend dodaje wyłącznie otwarte przedziały. Follow-up działa w czasie rzeczywistym. | FAIL na stagingu. Poprawka i testy w oddzielnej gałęzi `codex/sla-overdue-elapsed`; akceptacja po integracji jeszcze NOT TESTED. |
| AUDIT-SET-01 | P2 | W Channels wybrany klient powinien mieć nazwę. Zamiast `Teams Sandbox` widać UUID, a przy braku mapowania techniczne `__unmapped__`. | FAIL prezentacji na stagingu; wpływ na zapis wymaga osobnego testu. |
| AUDIT-SET-02 | P2 | Formularz Add notification destination powinien wybierać istniejącą integrację albo wymagać jej wyboru. Początkowo pokazuje `int-slack`, mimo rzeczywistych integracji o innych identyfikatorach. | FAIL stanu początkowego. Zapis na stagingu NOT TESTED — nie zmieniano wspólnych reguł powiadomień. |
| AUDIT-I18N-01 | P2 | Przykład SLA powinien używać aktywnego języka. Angielski formularz zawiera polskie `pon.`. | FAIL lokalizacji przykładu; bez wpływu na dowód kalkulacji backendu. |
| AUDIT-CI-01 | P2 | Nowe wymaganie: rozszerzona regresja co noc. Obecny cron `23 3 * * 1` działa raz w tygodniu. | Luka względem nowego wymagania; potrzebna osobna zmiana workflow i test jego kontraktu. |
| AUDIT-DEPLOY-01 | P1 | Każde wdrożenie powinno przejść bezpieczny, uwierzytelniony smoke. `deploy.sh` wykonuje pełny smoke tylko przy pierwszym bootstrapie; później sprawdza HTTPS `/login` i zdrowie kontenerów. | Luka w weryfikacji późniejszych wdrożeń; nie wolno przywracać zależności od początkowego hasła administratora. |

Osobno: ruleset GitHub wymienia sześć kontekstów (`configuration`, `backend`, `integration`, `infrastructure`, `openapi`, `validate`); `web` i `fullstack` są wymagane pośrednio przez fail-closed `validate` oraz niezależny guard. Zalecenie: dopisać oba konteksty bezpośrednio. Nie zmieniono rulesetu ani ochrony gałęzi.

Potwierdzony AUDIT-I18N-02: angielskie szczegóły niemapowanej sprawy pokazują polskie `Nie przypisano`. Trzy testy browser odtworzyły błąd EN oraz zachowały PL i literalną nazwę rzeczywistego klienta. Poprawka w PR #176 tłumaczy wyłącznie tożsamość `unassigned`, bez tłumaczenia nazw klientów.

Podejrzenie do odtworzenia: po mutacji odpowiedzi Slack pojawiło się `Edited` na nieedytowanej w tym audycie wiadomości głównej. Sam odczyt UI nie ustala przyczyny; nie liczymy tego jeszcze jako potwierdzonej usterki.

## Ustawienia — rzeczywiste obserwacje

| Sekcja | Stan live | Zaobserwowane / oczekiwane / brakujące scenariusze |
| --- | --- | --- |
| General | PARTIAL | Nazwa organizacji, język i compact mode są widoczne. Zapis organizacji/compact, walidacja, współbieżność i utrwalenie: NOT TESTED na wspólnym stagingu; wymagają izolowanych fixture. |
| SLA | PARTIAL | FRT 15, NRT 30, follow-up 1440, przypomnienia 15/30, starsze ostrzeżenie 15, ponawianie 120, pause waiting włączone. AUDIT-SLA-01 i AUDIT-I18N-01. Nie zmieniano polityki, by przyspieszyć testy. |
| Business hours | PARTIAL | UTC, pon.–pt. 09:00–17:00, weekend zamknięty; widoczne dni, przerwy i formularz wyjątków. Zapis, odrzucenia, CLOSED/OPEN/OVERRIDE, overnight i DST wymagają izolowanego stosu; nie są live PASS. |
| Out of office | PARTIAL | Wyłączone, polski szablon z placeholderami, send once włączone, widoczny preview następnego otwarcia. Rzeczywista wysyłka OOO/konflikt wersji/no future opening: NOT TESTED. |
| Integrations | PARTIAL | Slack healthy; Teams needs attention. Widoczne discovery, callback, setup, resync, retry attachments. Zachowano konfigurację. Teams `support-test` pokazuje historyczny `TEAMS_HISTORY_BOT_ROUTE_MISSING`; nie uruchamiano importu. |
| Customers | PARTIAL | Klient `Teams Sandbox` widoczny; dostępne Add/Edit/Deactivate. Nie modyfikowano istniejącego klienta ani mapowań. |
| Channels | FAIL | Widoczne rzeczywiste kanały Slack i Teams, monitoring i grouping; AUDIT-SET-01. Wszystkie Last message pokazują None mimo rozmów — wymaga potwierdzenia semantyki i testu. |
| Notifications | FAIL | Brak destinations i deliveries, dostępne formularze i pięć typów zdarzeń; AUDIT-SET-02. Nie wysyłano zewnętrznych alertów. |
| Permissions | PARTIAL | Dziewięć uprawnień, USER przełączniki wyłączone, ADMIN włączone. Nie zmieniano dostępu. Backendowe odmowy i aktualizacja aktywnej sesji wymagają osobnych testów. |

## Inwentarz funkcji i stan akceptacji live

Oczekiwane zachowanie i istniejące pliki testów pozostają w maszynowym inwentarzu oraz `REGRESSION_MATRIX.md`. Poniższe stany dotyczą wyłącznie zakresu rzeczywiście obserwowanego w tym audycie.

| ID | Stan live | Dowód / brakująca weryfikacja |
| --- | --- | --- |
| AUTH | PARTIAL | Istniejąca sesja administratora działa. Nowy login, logout, reset i wygaśnięcie jeszcze NOT TESTED. |
| USERS | PARTIAL | Odczyt katalogu trzech kont, ról, statusu i workload oraz formularza dodawania z dziewięcioma uprawnieniami. CRUD, deaktywacja i zmiany uprawnień aktywnej sesji: NOT TESTED live. |
| CUSTOMERS | PARTIAL | Lista i akcje odczytane; brak modyfikacji wspólnych danych. |
| INTEGRATIONS | PARTIAL | Odczyt zdrowia i konfiguracji; bez sekretów i ponownego onboardingu. |
| CHANNELS | FAIL | Nazwy kanałów poprawne, błędne etykiety mapowania w Settings. |
| SLACK_IN | PARTIAL | Nowe odpowiedzi klienta i nowy root Slack dotarły do USI; nowy CASE-22 i liczniki zaktualizowały się bez refresh. Załączniki inbound i awarie live: NOT TESTED. |
| SLACK_OUT | PARTIAL | Nowa testowa odpowiedź CASE-00000009 pojawiła się w rzeczywistym właściwym wątku Slack. Dotyczy tekstu; nowe załączniki i awarie NOT TESTED live. |
| CASE | PARTIAL | Lista, szczegóły i powiązane źródła działają; nowy root Slack utworzył CASE-22 bez refresh. Terminalny successor: NOT TESTED live. |
| CLAIM | PARTIAL | Nowy CASE-22: New/Unassigned → Claim → Open/Hubert, FRT zachowane; liczniki zaktualizowane bez refresh. Wyścig dwóch użytkowników: NOT TESTED live. |
| REPLY | PARTIAL | CASE-9: trzy kolejne odpowiedzi bez refresh/reclaim, każda Sent w prawidłowym wątku Slack i restart follow-up. ASKED/Hubert zachowane. Customer reply → Open/NRT 30 min bez refresh. |
| RESOLVE | PARTIAL | CASE-9 rozwiązana z ASKED, CASE-22 rozwiązana z OPEN; aktywny termin znika, terminalny composer zablokowany. Undo/race: NOT TESTED live. |
| IGNORE | PARTIAL | Przycisk poprawnie niedostępny dla właściciela; głosowania i terminalność nieweryfikowane live. |
| SNOOZE | PARTIAL | CASE-22: Snooze ukrywa sprawę i zmniejsza licznik Mine; Cancel snooze przywraca kolejkę/liczniki. FRT 15 min i właściciel bez zmian. Automatyczne expiry i drugie konto: NOT TESTED live. |
| SLA | FAIL | AUDIT-SLA-01; follow-up odlicza bez refresh w kolejce, rozmowie i szczegółach. |
| SCHEDULE | PARTIAL | Odczyt tygodnia i następnego otwarcia; zapis i granice nieprzeprowadzone live. |
| NOTIFICATIONS | PARTIAL | Dzwonek zawiera trwałe przypomnienie follow-up CASE-20 z 28.11 00:04 oraz cztery przypomnienia wsparcia. CASE-20 pozostaje ASKED z właścicielem. Nowa dostawa realtime, read-all, izolacja i before/after statystyki: NOT TESTED live; kontrolowane testy są odrębne. |
| READ | PARTIAL | Wskaźniki unread widoczne; pełna izolacja i seen/ack jeszcze nieweryfikowane live. |
| ANALYTICS | FAIL | Potwierdzone polskie legendy i placeholder klienta w EN oraz atrapy eksportu (PR #177).  W polskim widoku 22–28 listopada: FRT 3, unikalne historyczne naruszenia 3, NRT 1, aktualnie zaległe odpowiedzi 1, follow-up 0. Definicje są rozdzielone. Niezależne przeliczenie live całego zbioru i porównania: NOT TESTED. |
| HISTORY | PARTIAL | Dedykowana rozmowa i activity odczytane; pełna paginacja i wyszukiwanie jeszcze NOT TESTED. |
| CASE_NOTES | PARTIAL | CASE-9 w ASKED: zapis nowej wewnętrznej notatki, brak zmiany publicznego preview, workflow i follow-up; notatka nie pojawiła się w otwartym wątku Slack. Izolacja innych kont: NOT TESTED live. |
| REALTIME | PARTIAL | Statusy nowej wysyłki i mutacji zmieniają się bez refresh. Dwa różne konta, reconnect i bursta jeszcze NOT TESTED live. |
| ATTACHMENTS | BLOCKED | Próbę dodania syntetycznego PNG do CASE-20 zatrzymało wyłączone Allow access to file URLs w rozszerzeniu Brave. Nie rozszerzano uprawnień. Nowa live wysyłka i skan: NOT RUN. Automatyczne testy używają izolowanych plików. |
| RETRY | NOT TESTED | Celowo nie wymuszano awarii prawdziwego dostawcy. |
| PERSISTENCE | PARTIAL | Odczyt danych starszych wdrożeń; restart/migracje/PITR nie są przedmiotem live manipulacji. |
| AUDIT | PARTIAL | Widoczne activity request/success dla mutacji; pełny audit/retention nieweryfikowany live. |
| BROWSER | PARTIAL | EN/PL, light/dark i układ mobilny około 355 px bez poziomego overflow odczytane. Nie zastępuje to pełnego audytu dostępności ani fizycznego urządzenia. |
| API | PARTIAL | UI korzysta z REST; nie zastępuje to pełnej macierzy autoryzacji endpointów. |
| CI | PARTIAL | Baseline ma osiem zielonych kontroli; wymagane rozszerzenie nightly i traceability. |
| PROVIDERS | PARTIAL | Rzeczywisty Slack potwierdzony dla wysyłki i mutacji tekstu; Teams i Telegram osobno. |
| I18N | FAIL | Większość odczytanego angielskiego UI zlokalizowana; polski dzień w przykładzie SLA. |
| BULK | NOT TESTED | Nie wykonano jeszcze nowych działań zbiorczych. |
| DIRECT_MESSAGES | PARTIAL | Nawigacja, lista pusta, wyszukiwanie i New message widoczne. Nie wysyłano wiadomości do istniejących współpracowników; brak dedykowanego drugiego konta testowego w live. |
| STAGING | PARTIAL | HTTPS i istniejąca sesja działają; dowód deployment GitHub, brak niezależnego publicznego runtime SHA. |
| HISTORY_RECOVERY | PARTIAL | Odczyt historycznej ukończonej i niekompletnej próby Teams. Nowy import celowo nieuruchamiany. |
| PROVIDER_ONBOARDING | PARTIAL | Formularze/readiness/scope odczytane; instalacja i nowe granty nieprzeprowadzane. |
| INBOX_PREFERENCES | PARTIAL | Unified → Separate by platform → reload utrwala wybór; przywrócono Unified. Przetestowano osobiste EN/PL i light/dark, następnie przywrócono English/light. Drugie niezależne konto live: NOT TESTED. |
| MESSAGE_MUTATIONS | PARTIAL | Slack tekst: send/edit/copy/delete PASS w UI, edycja i usunięcie potwierdzone niezależnie w Slack. Zachowano placeholder i historię; termin follow-up pozostał 29.11 o 19:17. Teams, pliki, błędy i inne konto jeszcze NOT TESTED live. |

## Dziennik sandboxu Slack

28.11, około 19:17 Europe/Warsaw: CASE-00000009, prywatny `usi-intake-test-20261109`, istniejący dedykowany wątek z markerami poprzedniego audytu. Wysłano wyłącznie nową wiadomość `USI FUNCTIONAL AUDIT 28NOV R1`, edytowano ją, skopiowano potwierdzony tekst i usunięto z potwierdzeniem. Slack pokazał wiadomość od aplikacji, zmieniony tekst, a następnie zniknięcie tej odpowiedzi. ApplicationSupport zachował treść i znacznik usunięcia. Innych wiadomości nie edytowano ani nie usuwano. Follow-up przesunął się po wysyłce na 29.11 o 19:17; edycja i usunięcie go nie zmieniły. ASKED i właściciel pozostali.

Późniejsza kontrola zidentyfikowała nakładki informacyjne Slack blokujące poprzednią próbę. Po ich zamknięciu wysłano zachowany syntetyczny szkic, potwierdzono go u dostawcy i w CASE-9. Szkic zniknął. Następnie trzy odpowiedzi R3 dotarły do tego samego wątku bez refresh/reclaim; customer reply przełączyło CASE-9 na OPEN/NRT, a kolejna odpowiedź na ASKED. Zapisano jedną prywatną notatkę w ASKED i rozwiązano dedykowaną sprawę.

Nowy root R4 utworzył CASE-22 (`01a223b1-d693-72e1-a1e4-03fdf320ee96`) bez refresh. Sprawę przejęto, sprawdzono Snooze/cancel i rozwiązano. FRT 15 min oraz NRT 30 min były zatrzymane w sobotę zgodnie z kalendarzem UTC; zaległy CASE-21 nadal pokazywał błędnie stałe 7h45m na starej wdrożonej wersji. Nie zmieniano globalnej polityki ani zegarów.

## Dostarczone poprawki i automatyczna regresja

- [PR #172](https://github.com/Spodyn/ApplicationSupport/pull/172), `f3259aca2ed5677c92688cb332d14a8aed1a12d2`: FIXED w kodzie i kontrolowanym stosie — po terminie FRT/NRT rośnie czas rzeczywisty także poza godzinami pracy. Przed terminem nadal obowiązuje snapshot kalendarza. Historia SLA bez zmian. Oba komplety ośmiu kontroli [push](https://github.com/Spodyn/ApplicationSupport/actions/runs/46176777793) i [PR](https://github.com/Spodyn/ApplicationSupport/actions/runs/46176782570) PASS. Lokalnie backend 346, integracja 354, Vitest 144, browser 61, full-stack 30. Dodano 4 jednostkowe backend + 1 integracyjny + 6 frontend + 4 browser + 2 full-stack. Moduł operational SLA ma 100% w czterech wymiarach pokrycia; to nie jest pokrycie całej aplikacji.
- [PR #173](https://github.com/Spodyn/ApplicationSupport/pull/173), `ccb03d25ad46d5f592a0744369ba46b20ed20f31`: FIXED w kodzie i izolowanych testach — trzy problemy Settings. Przed poprawką 8 z 9 nowych testów komponentowych FAIL, po poprawce 9 PASS. Łącznie 147 Vitest, 60 browser i 29 full-stack PASS lokalnie. Dodano 9 komponentowych + 3 browser + 1 full-stack. Kontrole finalnego HEAD są publikowane na PR; pending nie oznacza PASS.
- Inwentarz obejmuje 37 funkcji, 111 definicji scenariuszy pozytywnych/negatywnych/brzegowych i identyfikatory istniejących suite z warstwą oraz CI. Definicja scenariusza nie oznacza kompletnego pokrycia. Walidator wykrywa usunięte funkcje, brakujące pliki/źródła, nieaktualne identyfikatory, niespójne statusy i niewyjaśnione usunięcie powiązanego testu względem dokładnej bazy Git.
- Rozszerzona regresja: nightly 03:23 UTC i manual, trzy niezależne powtórzenia bez retries plus mutation smoke. Obowiązkowe osiem zadań push/PR pozostaje bez zmian. JUnit, HTML, SHA, inventory i scoped coverage są zachowywane również przy sukcesie.

- [PR #176](https://github.com/Spodyn/ApplicationSupport/pull/176), `bf1c241b4a5cbd8cda5afa11a06652b2b0a1e4e4`: FIXED w kodzie — lokalizacja brakującego mapowania klienta. Lokalny web check: 138 Vitest i 60 browser PASS, lint/typecheck/build PASS. Osiem kontroli [push](https://github.com/Spodyn/ApplicationSupport/actions/runs/46183958363) i [PR](https://github.com/Spodyn/ApplicationSupport/actions/runs/46183978629) PASS.
- [PR #175](https://github.com/Spodyn/ApplicationSupport/pull/175), `6643f41a0ebcfb013abb2bd6bdc38bd7f246a147`: public smoke i zgodność uruchomionych obrazów przy każdym release, prywatny zapis rewizji/wyniku oraz opcjonalny dedykowany auth smoke bez ponownego użycia bootstrap password. Konfiguracja 94 testy PASS, w tym 6 nowych. Wszystkie osiem kontroli [push](https://github.com/Spodyn/ApplicationSupport/actions/runs/46182644027) i [PR](https://github.com/Spodyn/ApplicationSupport/actions/runs/46182664927) PASS. Faktyczna konfiguracja konta na hoście: BLOCKED / NOT RUN.
- PR #173 ma osiem kontroli [push](https://github.com/Spodyn/ApplicationSupport/actions/runs/46182158587) i [PR](https://github.com/Spodyn/ApplicationSupport/actions/runs/46182176867) PASS na wskazanym SHA.
- [PR #174](https://github.com/Spodyn/ApplicationSupport/pull/174): ostatnia rewizja kodu testów `880f4dcaffd3b45f4ea0fd0bb3a9656883815ef1`. Audyt odtworzył współdzielenie Teams/limitów logowania przez `--repeat-each`, wyścig pomiaru zerowej sieci z prawidłowymi zdarzeniami realtime i nieaktualny operator mutation smoke. Kontrola mutation: 13 PASS, wszystkie trzy kompilujące mutanty zabite asercjami. Dziesięć prób zegara po synchronizacji sygnałów PASS; końcowe trzy świeże pełne stosy i extended run są raportowane w PR. Starszy extended run 46183329120 wykonał 84 scenariusze, ale FAIL na starym selektorze mutacji — nie jest zieloną bramką.

Historyczny stan na koniec audytu 28.11: NOT DEPLOYED; w tej fazie nie wykonywano merge/deploy. Późniejszą integrację właściciel zatwierdził 29.11 osobną decyzją. Akceptacja po wdrożeniu jest osobnym dowodem.

## Konkretne ograniczenia dostępu

- Teams web `support-test`: dostawca pokazał błąd ładowania wiadomości; po Odśwież nie uzyskano działającej rozmowy. Live send/edit/delete/attachments: NOT TESTED. Kontrolowane adaptery Slack i Teams przechodzą niezależną regresję.
- Brak drugiego dedykowanego konta USI z dostępną sesją. Dwa odrębne konta są testowane automatycznie, nie zaliczone live.
- Odczyt Jira był zablokowany 28.11 (app unavailable/403); dostęp wrócił 29.11. Właściciel formalnie wycofał zależność merge od Jira i zewnętrznych lease/heartbeat. Nie zmieniano statusów Jira ani nie tworzono fikcyjnych potwierdzeń.
- Publiczny runtime SHA nie jest eksponowany; zgodność ma dowód dokładnego workflow deployment i image labels, nie niezależny odczyt w aplikacji.
- Pełny auth smoke kolejnych wdrożeń wymaga dedykowanego konta i chronionych plików na hoście. Nie tworzono konta ani sekretów. Brak takiego dostępu nie jest PASS.
- Istniejący [PR #145](https://github.com/Spodyn/ApplicationSupport/pull/145) zawiera pracę nad pełnymi CLOSED/OPEN/OVERRIDE i OOO. Nie duplikowano równolegle tego wdrożenia i nie scalano go w audycie.

## Podsumowanie liczb i granice wnioskowania

- Inwentaryzacja: 37 funkcji, 9 sekcji Settings, 111 definicji scenariuszy i 230 powiązań suite. Stan akceptacji live w inwentarzu: 27 PARTIAL, 4 FAIL, 1 BLOCKED i 5 NOT TESTED. FAIL dotyczy wersji wdrożonej; FIXED w PR nie oznacza wdrożenia.
- Pięć potwierdzonych usterek funkcjonalnych ma poprawki: zegar po przekroczeniu SLA, etykiety mapowań, domyślna integracja powiadomień, dzień tygodnia SLA w EN i brak klienta w EN. Oddzielnie poprawiono trzy wykryte problemy infrastruktury testowej. Pozostałe ulepszenia to traceability, raportowanie/nightly i weryfikacja wdrożenia; nie liczymy ich jako dodatkowych funkcji produktu.
- Nowe testy: 4 jednostkowe backend, 1 integracyjny backend, 16 frontend, 12 browser, 3 full-stack, 9 configuration/gate — razem 45 po uwzględnieniu PR #177 (dodatkowo 1 frontend i 2 browser). Wzmocnienia istniejącego scenariusza zegara i istniejących operatorów mutacji nie są liczone jako nowe testy.
- Baseline → łączny oczekiwany zbiór po integracji: backend 342→346, integracja 353→354, Vitest 138→154, browser 57→69, full-stack 28→31, Python configuration 88→94. Liczby per PR i faktyczne wyniki łącznej lokalnej weryfikacji są odrębnymi dowodami; nie zastępują przyszłej bramki dokładnego scalonego `main`.
- Scoped coverage: pięć dotychczasowych modułów miało 85% lines / 82,73% statements / 81,48% functions / 82,75% branches. Po dodaniu operational SLA do jawnego zakresu: 87,05% / 84,90% / 83,87% / 84,84%; SLA osobno 100% we wszystkich czterech wymiarach. Nie jest to pokrycie całej aplikacji. Progów nie obniżono.

## Pozostała akceptacja i kolejność integracji

1. Niezależna integracja PR #172, #173, #176, #177 i #175, następnie uzgodnienie rozszerzonego inwentarza #174. Dokumentacyjne konflikty należy połączyć semantycznie, zachowując wszystkie testy i ich identyfikatory. Każdy nowy HEAD wymaga własnych ośmiu zielonych kontroli; wynik lokalnej gałęzi łącznej nie daje prawa do merge.
2. Po automatycznym wdrożeniu ponowić akceptację poprawek SLA, Settings, lokalizacji i dostępności kontrolek przez Brave i potwierdzić uruchomioną rewizję. Przed integracją pozostaje to NOT TESTED, bez deklaracji gotowości produkcyjnej.
3. Przywrócić działający odczyt sandboxu Teams, udostępnić odrębne dedykowane konto USI oraz autoryzowane przesyłanie plików przez rozszerzenie. Nie zmieniano sekretów, uprawnień ani wspólnych polityk.
4. Operator może osobno przygotować dedykowane chronione konto auth smoke; ten audyt go nie tworzy. Uwierzytelniona akceptacja kolejnych wdrożeń bez tego konta pozostaje NOT RUN.
5. Odczytane formularze wspólnej konfiguracji nie oznaczają pełnej live akceptacji zapisów, konfliktów, OOO i wszystkich granic kalendarza. Te ograniczenia pozostają w tabelach; istniejącego PR #145 nie duplikowano.

Nie jest to potwierdzenie gotowości produkcyjnej ani deklaracja braku pozostałych usterek.

### Końcowa kontrola powtarzalności

Trzy lokalne, niezależne pełne stosy na kodzie `880f4dc` zakończyły się
28/28 każdy (84/84). Extended CI [46185464871](https://github.com/Spodyn/ApplicationSupport/actions/runs/46185464871)
zakończyło się PASS, łącznie z trzema powtórzeniami oraz mutation smoke.
Następny push CI wykrył odrębny wyścig testu UI załącznika: ślad Playwright
potwierdził `setInputFiles` na jeszcze wyłączonym polu przed zakończeniem
refetch uprawnień po Claim. Dodano asercję gotowości pola przed wyborem pliku;
wszystkie asercje uploadu i zapisu zachowano. Dziesięć powtórzeń scenariusza
PASS. Wynik starszego czerwonego push nie zastępuje wymaganych bramek nowego HEAD.

## Uzupełnienie końcowe — statystyki i wspólna walidacja

[PR #177](https://github.com/Spodyn/ApplicationSupport/pull/177), `8a4c68e8fa8c418886a39549d51333bd2dccb42e`, poprawia legendy wykresów, placeholder braku klienta według stabilnego ID i mylącą dostępność CSV/XLSX. Rzeczywista nazwa klienta `Nie przypisano` pozostaje literalna. Eksport, drill-down i dodatkowe filtry nadal są NOT IMPLEMENTED; nie dodano nowego backendu eksportu. Live kliknięcia CSV i XLSX wyświetlały wyłącznie toast przyszłego endpointu. Dwa nowe scenariusze EN/PL odtworzyły błędy przed poprawką i przeszły po niej; jeden test projekcji zachowuje ID klientów. Lokalnie 139 Vitest, 59 browser, lint/typecheck/build PASS. [Szczegóły](https://github.com/Spodyn/ApplicationSupport/blob/8a4c68e8fa8c418886a39549d51333bd2dccb42e/docs/REGRESSION_VALIDATION.md#statistics-presentation-audit-2026-11-28) są w PR #177.

Łączna lokalna gałąź kontrolna `487c2c5334c80bb8713a3290f951bfe49e0510dd` obejmuje wszystkie sześć PR. Nie została wysłana ani scalona do main. Semantycznie połączono dokumenty i inwentarz, zachowując nowe identyfikatory suite. Wyniki: backend 346/346 i integracja 354/354 (przed dodaniem wyłącznie frontendowej prezentacji statystyk), końcowe Vitest 154/154, browser 69/69, full-stack 31/31, inventory 37 funkcji/111 definicji/240 powiązań suite. Pokrycie jawnego zakresu sześciu modułów: lines 87,05%, statements 84,90%, functions 83,87%, branches 84,84%. Pierwszy równoległy lokalny przebieg coverage przekroczył istniejący limit czasu odczytu plików testu granicy architektury; izolowany przebieg z jednym workerem przeszedł bez zmiany limitu i asercji.

Kod #174 na `c282f012fb32b40342d3e20ff9cbdee2bd3a1631` ma oba komplety 8/8 CI PASS: [push](https://github.com/Spodyn/ApplicationSupport/actions/runs/46186658920), [PR](https://github.com/Spodyn/ApplicationSupport/actions/runs/46186663062). [Extended na tym samym SHA](https://github.com/Spodyn/ApplicationSupport/actions/runs/46187379568) PASS: trzy świeże stosy po 28/28 oraz kontrola mutacji i trzy zabite kompilujące mutanty. Końcowe uzupełnienie dokumentacyjne wymaga własnych ośmiu kontroli; aktualny dokładny HEAD i wyniki są publikowane na PR. Nie zaliczamy poprzedniej zielonej rewizji jako dowodu późniejszego HEAD.

Pierwszy PR CI #177 zakończył backend przed testami: pobranie pluginu Maven z Central zwróciło TLS `bad_record_mac / Tag mismatch`. Push tego samego HEAD przeszedł 8/8. Cały PR CI ponowiono, nie zmieniono TLS ani zależności i nie dodano retries testów. Wynik ponowienia jest osobno raportowany na PR. Nie jest to ukryte zaliczenie pierwszego nieudanego przebiegu.

## Uzupełnienie live — wygaśnięcie follow-up, 29.11.2026

Około 10:38 Europe/Warsaw, jeszcze przed wdrożeniem poprawki zegara po terminie, Brave potwierdził wygasły o 10:22 termin CASE-00000020. Sprawa nadal miała ASKED i właściciela Huberta. Publiczna odpowiedź, notatka wewnętrzna i Resolve pozostały dostępne; nie rozwiązano jej automatycznie ani nie usunięto właściciela. Zegar follow-up rósł spójnie w liście, rozmowie i szczegółach. Dzwonek zawierał jedno nowe nieprzeczytane przypomnienie z 29.11 o 10:22 oraz odrębne stare przypomnienie z poprzedniego terminu 28.11 o 00:04. Nie traktujemy dwóch różnych terminów jako duplikatu.

Dla tego samego zakresu **22–28 listopada, UTC, bez dodatkowych filtrów** odczyt przed/po wygaśnięciu zmienił tylko liczbę zaległych follow-up z 0 na 1. Pozostały: missed FRT 3, unikalne sprawy z historycznymi przekroczeniami wsparcia 3, sprawy z przekroczeniem NRT 1 i aktualnie zaległe odpowiedzi wsparcia 1. To porównanie widocznych liczników; nie jest pełnym niezależnym audytem każdego rekordu historii. Liczba spraw pozostawała 22. Nie zmieniano rozmów, konfiguracji ani zegarów.

Sesja była wygasła w chwili samego terminu; po ponownym logowaniu właściciela odczytano trwałe przypomnienie. Natychmiastowego doręczenia tego konkretnego zdarzenia bez refresh **nie obserwowano**. Kontrolowane testy realtime/reminder i deduplikacji pozostają oddzielnym dowodem. Przywrócono domyślny filtr 7 dni.

## Integracja zatwierdzona przez właściciela — 29.11.2026

PR #178 formalnie zastąpił obowiązkowe potwierdzenia Jira/lease ścieżką owner-approved. PR #172 scalono jako `803006f391fb7ffc8977d0475cee45946f598750`, po dwóch kompletnych zestawach CI na `0d00d642af5ab738c68997c5d45865246b2f5458`.

Rzeczywista integracja ujawniła tłumienie downstream push przez GITHUB_TOKEN: dla `803006f3` nie powstało CI main ani deployment. PR #179 naprawił to przez read-only kwalifikację Actions i chronione scalenie istniejącą autoryzacją właściciela. Nie wytworzono sztucznego zdarzenia ani nie osłabiono deploymentu. Oba finalne zestawy CI #179 (push 46248281125, PR 46248287062) przeszły 8/8; merge to `ba5f4efc50955e4f6663b8766d8a94aef1107009`. Rzeczywiste CI push main 46249167352 uruchomiło się automatycznie. Jego wynik, późniejsze integracje i docelowe wdrożenie weryfikuje się osobno dla aktualnej rewizji.

Dodatkowe regresje procesu: 30 testów owner integration obok wcześniejszych 9 testów merge guard, kontrola duplikatów zagnieżdżonych kluczy polityki oraz test izolacji Flyway od niezwiązanego pollera SLA. Rzeczywisty pełny stos jawnie włącza scheduler; produkcyjne wartości i asercje realtime/reminder są zachowane. Wcześniejsze 45 nowych testów sześciu PR nie jest zastępowane tymi testami procesu. [Aktualna procedura](CI_INTEGRATION.md).

### Pierwsze wdrożenie poprawki SLA, 29.11.2026

CI main [46249167352](https://github.com/Spodyn/ApplicationSupport/actions/runs/46249167352) ma osiem PASS dla `ba5f4efc50955e4f6663b8766d8a94aef1107009`. Automatyczny staging [46249795481](https://github.com/Spodyn/ApplicationSupport/actions/runs/46249795481) zakończył build i deploy sukcesem; log potwierdza healthy kontenery. Nie zastępuje to późniejszej weryfikacji finalnego main i obu runtime revision labels w PR #175.

Świeża karta Brave po tym wdrożeniu pokazała CASE-21 FRT kolejno **48h48m33s, 48h48m34s, 48h48m35s** na liście, w rozmowie i szczegółach, bez refresh ani interakcji pomiędzy próbkami. Niedziela, zamknięty kalendarz, termin z piątku. Ten zakres live jest **PASS**; poprzednie stałe 7h45m0s należą do historycznej wersji baseline. Nie wykonano pomiaru ruchu sieciowego w tej konkretnej próbie live — brak per-second requestów jest osobno asercją kontrolowanych testów. Ta obserwacja nie oznacza zaliczenia całej funkcji SLA.

Po obu nowych zestawach 8/8 na `8a2f1c197af0f114798cb6ab2a8f7fbb74baa4c6` oraz rzeczywistej kwalifikacji 46250081418, owner CLI scalił PR #173 jako `02aed940efd6ced8b0b4bafa351fae2127fd441f`. CI push main 46250456373 uruchomiło się automatycznie. Właściciel zatwierdził tę ścieżkę; nie przedstawia się jej jako niezależnego review.

Pierwsza aktualizacja #174 z nowym main zachowała nowe suite Settings w tests, ale nie miała wszystkich odpowiadających im testIdentifiers. Walidator odrzucił niepełne mapowanie. Uzupełniono identyfikatory komponentowe, browser i full-stack przy odpowiednich funkcjach; nie usunięto testów ani nie osłabiono walidatora. Wynik starej rewizji nie jest wymaganym wynikiem finalnego HEAD.

## Checkpoint po integracji #175 — 29.11.2026

Poniższe uzupełnienie zastępuje historyczne „pending” wyłącznie w opisanym zakresie, nie zamienia brakującej akceptacji w PASS.

- #174 scalono jako `24fe6a9a110c9f8dcb6ddeed40f8fa3b466f5496`. [CI main 46253873080](https://github.com/Spodyn/ApplicationSupport/actions/runs/46253873080): 8/8 PASS; raporty potwierdzają 346 backend, 355 integration, 64 browser i 31 full-stack bez failures/errors/skips. [Automatyczne wdrożenie 46254555129](https://github.com/Spodyn/ApplicationSupport/actions/runs/46254555129) zakończyło się sukcesem i zachowało dane.
- Po tym wdrożeniu Brave odczytał wszystkie dziewięć sekcji Settings po angielsku. Kanały pokazują `Teams Sandbox` / `Unassigned` zamiast UUID / `__unmapped__`; nowy, niezapisany dialog notification wybrał rzeczywistą integrację `Slack · TestApp`, po czym został anulowany. Przykład Received ma `Mon`, nie `pon.`. Odczytane dwie integracje i sześć mapowań pozostały zachowane. Ten wynik dotyczy odczytu/prezentacji; nie oznacza zapisania wszystkich globalnych ustawień ani pełnej akceptacji PL po finalnym wdrożeniu.
- Main po #173 dwukrotnie zatrzymał build obrazu API przed kompilacją na Maven Central HTTP 429, przy pozostałych sześciu wykonanych bramkach PASS. #180 naprawił odrębny pusty cache kontenera: host ogrzewa zależności tym samym wrapperem, a Docker kompiluje źródła offline z kontekstu zawierającego wyłącznie artefakty repozytorium. Nie dodano retry testów, alternatywnego registry, nowych credentials ani wyjątku bezpieczeństwa. Oba CI źródła `487581be017cf19086a96c6de4f6258354b23641` mają 8/8 PASS; merge to `e2901aa49ffe1939b11fec51509cab8a990e0c94`. [CI main 46274052977](https://github.com/Spodyn/ApplicationSupport/actions/runs/46274052977) ma 8/8 PASS, w tym rzeczywisty offline build 385 plików Java oraz HTTPS/API/STOMP/persistence i skan obrazów.
- #175 scalono jako `3462be3ead190432b801d08526228769bd94fc7e`, po 8/8 zarówno [push 46274109685](https://github.com/Spodyn/ApplicationSupport/actions/runs/46274109685), jak i [PR 46274114587](https://github.com/Spodyn/ApplicationSupport/actions/runs/46274114587), oraz kwalifikacji 46275077515. Każdy kolejny release sprawdza oba runtime OCI revision labels i public smoke; dedykowany hostowy authenticated smoke bez osobnego konta pozostaje NOT RUN. [CI main 46275211939](https://github.com/Spodyn/ApplicationSupport/actions/runs/46275211939) ma 8/8 PASS; [staging 46275909415](https://github.com/Spodyn/ApplicationSupport/actions/runs/46275909415) potwierdził oba runtime revision labels i public smoke, z jawnym NOT RUN dedykowanego authenticated smoke. Późniejszy końcowy main nadal wymaga własnej weryfikacji.
- #176 scalono jako `a3556e7bd41abe277bf4147bdaccd42273ca82d6` po kompletnych ośmiu kontrolach [push 46275256278](https://github.com/Spodyn/ApplicationSupport/actions/runs/46275256278) oraz [PR 46275261101](https://github.com/Spodyn/ApplicationSupport/actions/runs/46275261101) i kwalifikacji 46277070610. Konflikty sąsiadujących dopisków dokumentacyjnych połączono bez usuwania żadnego testu ani mapowania.

Dedykowany root Slack `USI INTEGRATION ACCEPTANCE 29NOV R5` utworzył CASE-23 bez refresh: All 22→23, Unassigned 4→5, a w drugiej karcie tego samego użytkownika Statistics Created 8→9 i backlog 14→15. Poprzednia selekcja rozmowy nie została zmieniona przez zdarzenie. Nowy, nieprzejęty FRT pozostaje 15m0s w niedzielę, z terminem 30.11 o 10:15 Europe/Warsaw; nie zmieniano kalendarza ani polityki. Nie zmierzono dokładnego opóźnienia 1–2s. Dwie karty jednego konta nie zastępują dwóch niezależnych użytkowników. CASE-23 pozostawiono jako izolowany fixture do końcowego workflow.

Slack jest dostępny; poprawny provider root CASE-20 zawiera oczekiwane dwie odpowiedzi, bez automatycznej zewnętrznej wiadomości po wygaśnięciu follow-up. Teams web pokazuje rzeczywistą nazwę `support-test`, lecz dwukrotnie nie załadował wiadomości, także po zwykłym Refresh. Nie stwierdzono przyczyny uwierzytelnienia; nowe wysłanie/mutacje/załączniki Teams pozostają NOT TESTED. Globalnych konfiguracji, credentials, cudzych rozmów ani danych historycznych nie zmieniano.

## Końcowe obserwacje stagingu `256b090` — 29.11.2026

- Rzeczywiste main CI 46278426936: 8/8 PASS. Deployment 46279122633: SUCCESS, oba OCI runtime revision labels zgodne z `256b090f5c9c607fba3b32476feecd95c4246bbe`, public smoke PASS; dedykowany hostowy authenticated smoke NOT RUN bez osobnego konta. Późniejszy main wymaga własnego dowodu.
- CASE-23 w dedykowanym Slack sandboxie `usi-intake-test-20261109`, root `1795947266.587869`: Claim, trzy kolejne publiczne odpowiedzi bez refresh/reclaim, wszystkie widoczne w tym samym rzeczywistym wątku, ASKED i niezmieniony właściciel. Trzy powierzchnie follow-up zgodnie odliczały 12→11→10 sekund; zaległy FRT innej sprawy rósł także w niedzielę. Notatka wewnętrzna pozostała prywatna. Copy, edit i delete własnych wiadomości potwierdzono również w Slacku; czas wysłania i bieżący termin nie zostały zrestartowane przez mutacje.
- Odpowiedź klienta o 20:51 Europe/Warsaw zmieniła CASE-23 na OPEN z tym samym właścicielem i NRT 30m0s, zatrzymanym w niedzielę do poniedziałkowych godzin pracy. Kolejna potwierdzona odpowiedź wsparcia o 20:53 zresetowała follow-up do 24h; Resolve bezpośrednio z ASKED zakończył sprawę bez aktywnego SLA.
- Dwie karty tego samego konta potwierdziły realtime zmiany preferencji: Slack 7 / Teams 16, poprawne listy i Quick View oraz zachowanie szkicu po przełączeniu platform. Przywrócono Unified. Nie jest to live test dwóch niezależnych użytkowników; ten zakres pozostaje dowodem kontrolowanego full-stack.
- Ujawniono regresję: zmiana trybu inboxu przez drugą kartę zastępuje wybraną nie-pierwszą sprawę pierwszą pozycją kolejki. Przed poprawką odtworzono ją testem dwóch sesji i stabilnego Case ID (aria-pressed=false). Wspólny parent target przy nawigacji jest naprawiany osobno, bez zmiany provider scope ani resetów bulk selection.
- Podczas audytu agent nie zweryfikował ponownie odbiorcy po przywróceniu Unified i omyłkowo wysłał syntetyczną wiadomość `USI FINAL 29NOV R5 — final support reply before ASKED resolution` do CASE-21 (#new-channel), poza dedykowanym fixture. CASE-21 przeszedł do ASKED; właściciel i wcześniejsza historia naruszenia pozostały. Właściciel projektu został niezwłocznie poinformowany i wyraźnie polecił pozostawić wiadomość i audyt. Nie cofano statusu ani nie modyfikowano historii SLA. Tego działania nie przedstawia się jako testu CASE-23.
- Potwierdzono EN/PL etykiety/legendy Statistics i Unassigned zamiast sentinelowej nazwy klienta. CSV/XLSX są uczciwie wyłączone (NOT IMPLEMENTED); drill-down i More filters nadal wymagają osobnego zakresu. Sprawdzono ciemny motyw i wąski viewport, po czym przywrócono Light/English oraz standardowy viewport.
- Teams web ponownie nie załadował wiadomości; nie ustalono przyczyny autoryzacji. Nowe Teams send/mutations/attachments: NOT TESTED. Upload Slack załącznika przez rozszerzenie: NOT RUN, brak potwierdzonego uprawnienia dostępu rozszerzenia do URL plików. Dokładny moment dostarczenia przypomnienia CASE-20 i live dwóch niezależnych kont: NOT TESTED. Kalendarzy, globalnych polityk SLA, uprawnień i credentials nie zmieniano.

Rozszerzony run 46278450349 nie przeszedł (30/31, teardown), a późniejszy PR run 46303531673 ujawnił natywny SIGSEGV Chromium Headless Shell podczas tworzenia peer context. Nie zamieniono tych wyników w PASS. Konfiguracja pełnego Chromium i synchronizacja przyczynowa pomiaru FRT/NRT są w oddzielnym PR #181; finalne oba CI, rozszerzony run i wdrożenie nadal wymagają weryfikacji na właściwym HEAD.

PR #181 scalono chronionym owner CLI jako `24dab8eb906709d12d0b538936663076232744a4`, po źródłowym HEAD `4291cb44e5e8515efa521b47e13f2980f77affb1`: [push CI 46304925951](https://github.com/Spodyn/ApplicationSupport/actions/runs/46304925951) i [PR CI 46304931506](https://github.com/Spodyn/ApplicationSupport/actions/runs/46304931506) oba 8/8 PASS oraz kwalifikacja 46306038082. Pełny Chromium na poprzedniku `5f52e6c` (ten sam kod wykonywalny; późniejszy commit wyłącznie wyjaśnia zastąpienie eksperymentalnego testu w inventory) zaliczył 3×31 scenariuszy i wszystkie trzy mutacje w [46304473314](https://github.com/Spodyn/ApplicationSupport/actions/runs/46304473314). Nie jest to zastępstwo świeżego rozszerzonego runu na docelowym main. Nowy push main 46306225815 uruchomił się automatycznie; wynik i deployment sprawdza się oddzielnie.
