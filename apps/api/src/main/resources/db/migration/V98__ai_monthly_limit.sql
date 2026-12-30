-- DEC-AI-LIMIT-001: what AI requests cost in a calendar month (UTC) and the limit only the owner of the service sets.
CREATE TABLE ai_usage (
    month DATE PRIMARY KEY,
    requests BIGINT NOT NULL DEFAULT 0,
    input_tokens BIGINT NOT NULL DEFAULT 0,
    output_tokens BIGINT NOT NULL DEFAULT 0,
    cost_micro_usd BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT chk_ai_usage_month CHECK (date_trunc('month', month) = month),
    CONSTRAINT chk_ai_usage_amounts CHECK (requests >= 0 AND input_tokens >= 0 AND output_tokens >= 0 AND cost_micro_usd >= 0)
);

ALTER TABLE ai_settings ADD COLUMN monthly_limit_cents INTEGER NOT NULL DEFAULT 300
    CONSTRAINT chk_ai_settings_monthly_limit CHECK (monthly_limit_cents BETWEEN 0 AND 100000);

-- The owner's console: the limit chosen for each company and what its environment last reported.
ALTER TABLE platform_environments ADD COLUMN ai_limit_cents INTEGER NOT NULL DEFAULT 300
    CONSTRAINT chk_platform_environments_ai_limit CHECK (ai_limit_cents BETWEEN 0 AND 100000);
ALTER TABLE platform_environments ADD COLUMN ai_cost_micro_usd BIGINT;
