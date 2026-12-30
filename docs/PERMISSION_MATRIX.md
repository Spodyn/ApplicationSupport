# Role aplikacji i matryca uprawnień

**Stan: 30 grudnia 2026 (DEC-ROLES-001).**

## Role

Kanoniczne role są dokładnie cztery:

| Rola | Nazwa na ekranie | Co może | Drugi krok logowania |
|---|---|---|---|
| `SUPERADMIN` | Superadmin | Wszystko, także zarządzanie firmami (Środowiska). Nadaje i odbiera ją tylko superadmin, za każdym razem ze świeżym kodem. | zawsze wymagany |
| `ADMIN` | Administrator | Wszystko w swojej firmie. Nadaje role Administrator, Użytkownik i Niestandardowy. | zawsze wymagany |
| `CUSTOM` | Niestandardowy | To co Użytkownik oraz zaznaczone permissions, nigdy `manage_users`. | według ustawień |
| `USER` | Użytkownik | Praca na sprawach, własne podstawowe statystyki, własne konto. Widzi wszystkie sprawy firmy. | według ustawień |

`ADMIN` i `SUPERADMIN` mają zawsze komplet permissions; osobno zaznacza się je tylko przy `CUSTOM`. O dostępie do funkcji decyduje permission, a nie nazwa roli.
Ustawienia Ogólne, AI, poczta systemowa i zasady logowania są tylko dla `ADMIN` i `SUPERADMIN`. W tabelach poniżej `ADMIN` oznacza też `SUPERADMIN`.

Permission zapisany przy `USER` nie daje niczego. Backend jest authoritative; ukrycie przycisku/trasy nie jest zabezpieczeniem.

## Zamknięty katalog permissions

| Permission | Zakres |
|---|---|
| `manage_users` | Konta, role, ważność, permissions, deactivate/reactivate/delete; czasowa waga Ignore2. |
| `manage_integrations` | Integracje, monitorowane/ignorowane Channels, test/re-auth/disconnect. |
| `manage_sla` | Polityka SLA. |
| `manage_schedule` | Business hours, exceptions i OOO. |
| `manage_notifications` | Destinations/rules, DLQ replay i test notifications. |
| `view_global_statistics` | Statystyki globalne/per-user dla organizacji. |
| `reassign_cases` | Administracyjny assign/reassign/unassign. |
| `force_resolve` | Administracyjny force-resolve nieterminalnego Case. |
| `view_audit` | Podgląd logów: Audit Logs i App Logs własnej firmy, z eksportem CSV. |

Nie dodawać nowego permission bez jawnej zmiany kontraktu.

## Widoki i akcje

| Widok/akcja | Wymaganie |
|---|---|
| `/cases`, Case detail/messages, zwykłe workflow | Każde aktywne konto + state/ownership guards. |
| Własne statystyki | Każde aktywne konto. |
| Global/team statistics | `view_global_statistics`. |
| `/statistics` -> `Aktualna praca` (odczyt) | `ADMIN` bez `view_global_statistics`. |
| `/users` | `ADMIN + manage_users`. |
| `/settings` -> Ogólne | `ADMIN`. |
| `/settings` -> SLA | `manage_sla`. |
| `/settings` -> Godziny/OOO | `manage_schedule`. |
| `/settings` -> Integracje/Kanały | `manage_integrations`. |
| `/settings` -> Powiadomienia | `manage_notifications`. |
| `/settings` -> Logowanie dwuetapowe, AI, Poczta systemowa | `ADMIN`. |
| `/settings` -> Poczta Superadmina | `SUPERADMIN` z drugim krokiem; zapis wymaga świeżego kodu. |
| `/environments` | `SUPERADMIN` z włączonym drugim krokiem. |
| Wejście do firmy | `SUPERADMIN` ze świeżym kodem; w firmie ma wszystkie uprawnienia administratora przez 8 godzin (DEC-SUPERADMIN-COMPANY-ACCESS-001). |
| Usunięcie firmy | `SUPERADMIN`, nazwa firmy i świeży kod (DEC-COMPANY-DELETION-001). |
| Wyłączenie komuś drugiego kroku | `ADMIN` i własny świeży kod. |
| Reassign/unassign | `reassign_cases`. |
| Force-resolve | `force_resolve`. |
| Audit search/export | `view_audit`. |

UI może ukrywać niedostępne zakładki/akcje, ale backend ponownie sprawdza role, permissions, aktywność, ownership i state.

## Endpoint families

Wszystkie ścieżki pod `/api/v1`.

- `/cases/**`: każde aktywne konto + reguły stanu i własności. Uprawniony właściciel może odpowiadać i rozwiązać sprawę w OPEN i ASKED. Notatkę wewnętrzną może dodać każdy uprawniony użytkownik z dostępem do odczytu sprawy, bez przejmowania (DEC-NOTE-ANY-VIEWER-001). Uprawniony agent może przejąć historyczną sprawę ASKED bez właściciela, zgodnie z ograniczeniem Ignore.
- `/admin/users/**`: `ADMIN + manage_users`.
- `/admin/settings/general`: ADMIN.
- `/admin/sla/**`: `manage_sla`.
- `/admin/schedule/**`, `/admin/out-of-office/**`: `manage_schedule`.
- `/admin/integrations/**`, `/admin/channels/**`: `manage_integrations`.
- `/admin/notifications/**`: `manage_notifications`.
- `/statistics/me/**`: current active user.
- `/statistics/**` global/team: `view_global_statistics`.
- `GET /admin/current-cases`: ADMIN.
- `/admin/cases/{id}/reassign|unassign`: `reassign_cases`.
- `/admin/cases/{id}/force-resolve`: `force_resolve`.
- `/admin/audit/**`, `/admin/logs/**`: `view_audit`.

Każdy zmienia własne imię, nazwisko, stanowisko i zdjęcie; e-mail i rolę zmienia tylko administrator (DEC-USER-PROFILE-001). Zdjęcie widzą zalogowane osoby z tej samej firmy.

## Administrative invariants

- `ADMIN` ma zawsze komplet dziewięciu permissions; kto ma mieć mniej, dostaje rolę `CUSTOM`.
- Zawsze zostaje co najmniej jeden aktywny `SUPERADMIN` tam, gdzie ta rola istnieje. Zmiana roli wylogowuje daną osobę.
- Administrator nie zmieni, nie wyłączy ani nie usunie konta superadmina.
- Nie wolno samemu podnieść swojej roli ani nadać sobie brakującego permission.
- System zawsze musi zachować co najmniej jednego aktywnego ADMIN-a z `manage_users`.
- Brak sesji -> `401`; brak roli/permission -> `403`; autoryzowany command kolidujący z workflow/state zwraca stabilny conflict/problem code zgodnie z endpointem.
