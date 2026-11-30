-- Sparse per-account appearance. Accounts without a row keep the default
-- (Violet Aura, dark) or the explicit choice their browser already holds.
-- Expand-only: the previous application version ignores this table.
CREATE TABLE user_appearance_preferences (
    user_id uuid PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
    look varchar(16) NOT NULL CHECK (look IN ('VIOLET', 'PRECISION')),
    mode varchar(8) NOT NULL CHECK (mode IN ('LIGHT', 'DARK'))
);

-- The same commit-bound personal hint as inbox preferences refreshes the
-- account's other open sessions; the function skips unchanged updates.
CREATE TRIGGER application_appearance_preferences AFTER INSERT OR UPDATE ON user_appearance_preferences
FOR EACH ROW EXECUTE FUNCTION inbox_preferences_realtime_hint();
