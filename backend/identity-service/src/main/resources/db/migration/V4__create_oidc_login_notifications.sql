CREATE TABLE oidc_login_notifications (
    issuer TEXT NOT NULL,
    session_id TEXT NOT NULL,
    first_seen_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (issuer, session_id)
);
