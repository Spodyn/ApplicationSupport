-- DEC-TEAMS-PERSONAL-001: images of personal Teams messages wait here until they are downloaded and scanned.
CREATE TABLE teams_personal_attachment_jobs (
    attachment_id UUID PRIMARY KEY REFERENCES attachments(id) ON DELETE CASCADE,
    attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts BETWEEN 0 AND 8),
    due_at TIMESTAMPTZ,
    lease_token UUID,
    lease_until TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp()
);
CREATE INDEX idx_teams_personal_attachment_jobs_due ON teams_personal_attachment_jobs (due_at, attachment_id)
    WHERE due_at IS NOT NULL;

-- Current reactions to a message as its provider shows them. "own" marks the connected account's reaction.
CREATE TABLE message_reactions (
    message_id UUID NOT NULL REFERENCES messages(id) ON DELETE CASCADE,
    author_ref VARCHAR(255) NOT NULL,
    emoji VARCHAR(64) NOT NULL,
    author_name VARCHAR(255),
    own BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (message_id, author_ref, emoji)
);
