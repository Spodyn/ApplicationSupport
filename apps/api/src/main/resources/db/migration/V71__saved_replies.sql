-- DEC-SAVED-REPLIES-001: personal and team saved replies for the reply composer.
-- PERSONAL replies belong to one user and are visible only to them; TEAM replies are visible to every
-- user and edited by administrators. Replies are archived, never hard-deleted, so usage statistics stay.
CREATE TABLE saved_replies (
    id              UUID         NOT NULL DEFAULT uuidv7(),
    scope           VARCHAR(16)  NOT NULL,
    owner_user_id   UUID         NULL,
    name            VARCHAR(120) NOT NULL,
    shortcut        VARCHAR(40)  NULL,
    category        VARCHAR(80)  NULL,
    language        VARCHAR(2)   NOT NULL DEFAULT 'pl',
    body            TEXT         NOT NULL,
    archived        BOOLEAN      NOT NULL DEFAULT FALSE,
    usage_count     INTEGER      NOT NULL DEFAULT 0,
    last_used_at    TIMESTAMPTZ  NULL,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    version         BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT pk_saved_replies PRIMARY KEY (id),
    CONSTRAINT fk_saved_replies_owner FOREIGN KEY (owner_user_id) REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT ck_saved_replies_scope CHECK (scope IN ('PERSONAL', 'TEAM')),
    CONSTRAINT ck_saved_replies_owner CHECK ((scope = 'PERSONAL') = (owner_user_id IS NOT NULL)),
    CONSTRAINT ck_saved_replies_language CHECK (language IN ('pl', 'en')),
    CONSTRAINT ck_saved_replies_name CHECK (char_length(btrim(name)) BETWEEN 1 AND 120),
    CONSTRAINT ck_saved_replies_shortcut CHECK (shortcut IS NULL OR shortcut ~ '^[a-z0-9][a-z0-9_-]{0,39}$'),
    CONSTRAINT ck_saved_replies_body CHECK (char_length(body) BETWEEN 1 AND 10000),
    CONSTRAINT ck_saved_replies_usage CHECK (usage_count >= 0)
);

CREATE UNIQUE INDEX uq_saved_replies_team_shortcut ON saved_replies (shortcut)
    WHERE scope = 'TEAM' AND shortcut IS NOT NULL AND NOT archived;
CREATE UNIQUE INDEX uq_saved_replies_personal_shortcut ON saved_replies (owner_user_id, shortcut)
    WHERE scope = 'PERSONAL' AND shortcut IS NOT NULL AND NOT archived;
CREATE INDEX idx_saved_replies_owner ON saved_replies (owner_user_id) WHERE owner_user_id IS NOT NULL;

-- Editable starter set (team scope, Polish).
INSERT INTO saved_replies (scope, name, shortcut, category, language, body) VALUES
('TEAM', 'Powitanie', 'powitanie', 'Ogólne', 'pl',
 E'Dzień dobry {{osoba}},\n\ndziękujemy za wiadomość. Nazywam się {{agent}} i zajmę się Twoim zgłoszeniem.'),
('TEAM', 'Potwierdzenie przyjęcia zgłoszenia', 'przyjete', 'Ogólne', 'pl',
 E'Dzień dobry {{osoba}},\n\npotwierdzamy przyjęcie zgłoszenia {{numer_sprawy}}. Wrócimy z odpowiedzią najszybciej, jak to możliwe.'),
('TEAM', 'Prośba o szczegóły lub zrzut ekranu', 'szczegoly', 'Diagnoza', 'pl',
 E'Aby pomóc, potrzebujemy kilku informacji:\n- co dokładnie się dzieje i od kiedy,\n- jakie kroki prowadzą do problemu,\n- **zrzut ekranu** z komunikatem błędu, jeśli się pojawia.'),
('TEAM', 'Przekazanie do zespołu technicznego', 'technika', 'Diagnoza', 'pl',
 E'Przekazaliśmy zgłoszenie {{numer_sprawy}} do zespołu technicznego. Damy znać, gdy tylko będziemy wiedzieć więcej.'),
('TEAM', 'Informacja o awarii', 'awaria', 'Awarie', 'pl',
 E'Wiemy o problemie i **pracujemy nad jego usunięciem**. Przepraszamy za utrudnienia — poinformujemy, gdy wszystko wróci do normy.'),
('TEAM', 'Odpowiedź poza godzinami pracy', 'pozagodzinami', 'Ogólne', 'pl',
 E'Dziękujemy za wiadomość. Obecnie jesteśmy poza godzinami pracy ({{godziny_pracy}}). Odpowiemy najszybciej, jak to możliwe.'),
('TEAM', 'Prośba o potwierdzenie rozwiązania', 'potwierdz', 'Zamknięcie', 'pl',
 E'Czy problem został rozwiązany? Daj nam znać, jeśli coś nadal nie działa.'),
('TEAM', 'Zamknięcie sprawy', 'zamkniecie', 'Zamknięcie', 'pl',
 E'Dziękujemy za kontakt, {{osoba}}. Zamykamy zgłoszenie {{numer_sprawy}}. Jeśli będzie potrzebna pomoc, po prostu odpisz w tej rozmowie.');
