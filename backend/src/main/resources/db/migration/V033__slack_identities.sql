-- The Slack account a user has connected with Sign in with Slack. Link previews in
-- Slack go by the person who posted the link; this is how a poster whose Slack email
-- differs from their login here is still recognised.
CREATE TABLE slack_identities (
    id             UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id        UUID          NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    slack_team_id  VARCHAR(32)   NOT NULL,
    slack_user_id  VARCHAR(32)   NOT NULL,
    -- Shown on the account page ("Connected as …").
    slack_name     VARCHAR(255),
    created_at     TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT uq_slack_identities_slack_user UNIQUE (slack_team_id, slack_user_id),
    CONSTRAINT uq_slack_identities_user_team UNIQUE (user_id, slack_team_id)
);
