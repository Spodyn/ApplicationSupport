-- DEC-RICH-TEXT-001: an edit may add or remove formatting, so it carries the format of its own text.
ALTER TABLE message_mutations ADD COLUMN requested_body_format varchar(16)
    CHECK (requested_body_format IS NULL OR requested_body_format IN ('PLAIN_TEXT', 'MARKDOWN'));

-- The words of a formatted message without its markers, for search, previews and AI. It follows the stored form closely
-- enough for matching text; RichText.java remains the exact reader.
CREATE FUNCTION message_words(body text, format varchar) RETURNS text LANGUAGE sql IMMUTABLE PARALLEL SAFE AS $$
    SELECT CASE WHEN format <> 'MARKDOWN' THEN body ELSE
        regexp_replace(regexp_replace(regexp_replace(regexp_replace(regexp_replace(regexp_replace(body,
            '\[((?:\\.|[^\]\\\n])+)\]\((?:https?://|mailto:|mention:)[^)\s]*\)', '\1', 'gi'),
            '^```[A-Za-z0-9+#._-]*\n|\n```$', '', 'gn'),
            '^> ?', '', 'gn'),
            '(?<!\\)(?:\*\*|~~|\+\+|`)', '', 'g'),
            '(?<![\\[:alnum:]])_|(?<!\\)_(?![[:alnum:]])', '', 'g'),
            '\\([\\`*_~+\[\]>-])', '\1', 'g')
    END
$$;

-- The start of a message for a list; the quoted message is left out when the person wrote something below it.
CREATE FUNCTION message_preview(body text, format varchar) RETURNS text LANGUAGE sql IMMUTABLE PARALLEL SAFE AS $$
    SELECT left(btrim(COALESCE(
        NULLIF(btrim(message_words(CASE WHEN format = 'MARKDOWN' THEN regexp_replace(body, '^>.*\n?', '', 'gn') ELSE body END, format), E' \n'), ''),
        message_words(body, format)), E' \n'), 240)
$$;

ALTER TABLE messages ADD COLUMN words text GENERATED ALWAYS AS (message_words(body, body_format)) STORED;
CREATE INDEX idx_messages_words_search ON messages USING gin (lower(words) gin_trgm_ops) WHERE deleted_at IS NULL AND words IS NOT NULL;

-- Teams knows a person under two ids: the bot sees one, the shared account can mention only by the other.
CREATE TABLE teams_user_ids (
    integration_id uuid NOT NULL REFERENCES integrations (id) ON DELETE CASCADE,
    user_id varchar(255) NOT NULL,
    aad_object_id varchar(64) NOT NULL,
    PRIMARY KEY (integration_id, user_id)
);
