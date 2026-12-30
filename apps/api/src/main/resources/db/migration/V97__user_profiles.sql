-- What a person says about themselves; colleagues see it in private messages and on the Users page (DEC-USER-PROFILE-001).
CREATE TABLE user_profiles (
    user_id         UUID        NOT NULL,
    job_title       VARCHAR(80) NULL,
    picture         BYTEA       NULL,
    picture_version VARCHAR(16) NULL,
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT pk_user_profiles PRIMARY KEY (user_id),
    CONSTRAINT fk_user_profiles_user FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT ck_user_profiles_job_title CHECK (job_title IS NULL OR char_length(btrim(job_title)) BETWEEN 1 AND 80),
    CONSTRAINT ck_user_profiles_picture CHECK ((picture IS NULL) = (picture_version IS NULL)
        AND (picture IS NULL OR octet_length(picture) <= 262144))
);
