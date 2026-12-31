ALTER TABLE users
    ADD COLUMN account_category varchar(20) CHECK (account_category IN ('INDIVIDUAL','ORGANIZATIONAL')),
    ADD COLUMN classification_status varchar(12) NOT NULL DEFAULT 'PENDING'
        CHECK (classification_status IN ('PENDING','VERIFIED','CONFLICT')),
    ADD COLUMN first_selection_eligible boolean NOT NULL DEFAULT false,
    ADD CONSTRAINT valid_classification CHECK (
        (classification_status = 'VERIFIED') = (account_category IS NOT NULL)
        AND (NOT first_selection_eligible OR (classification_status = 'PENDING' AND auth_provider = 'OIDC'))
    );

CREATE TABLE classification_reviews (
    user_id uuid NOT NULL REFERENCES users(id),
    evidence_reference varchar(160) NOT NULL,
    reviewer varchar(120) NOT NULL,
    prior_state varchar(12) NOT NULL,
    outcome varchar(12) NOT NULL,
    category varchar(20),
    reviewed_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, evidence_reference)
);
