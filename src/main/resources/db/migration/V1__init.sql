-- Deployment Approval Agent: initial schema.
-- Timestamps are written by the application (from its Clock) so tests can control time.

CREATE TABLE deployment_request (
    id            UUID PRIMARY KEY,
    service       VARCHAR(63)  NOT NULL,
    environment   VARCHAR(20)  NOT NULL CHECK (environment IN ('DEV', 'STAGING', 'PRODUCTION')),
    commit_ref    VARCHAR(200) NOT NULL,
    requested_by  VARCHAR(100),
    scheduled_for TIMESTAMPTZ  NOT NULL,
    status        VARCHAR(30)  NOT NULL CHECK (status IN ('RECEIVED', 'GATHERING_CONTEXT', 'ASSESSING',
                      'AWAITING_APPROVAL', 'APPROVED', 'REJECTED', 'DEPLOYING', 'DONE', 'FAILED')),
    trace_id      VARCHAR(64)  NOT NULL,
    -- Facts gathered by the context tools; the policy engine reads these, never the LLM's summary of them.
    context       JSONB,
    -- Incremented on every state change; together with the expected-status check this makes transitions compare-and-set.
    version       INT          NOT NULL DEFAULT 0,
    created_at    TIMESTAMPTZ  NOT NULL,
    updated_at    TIMESTAMPTZ  NOT NULL
);
CREATE INDEX idx_deployment_status ON deployment_request (status);
CREATE INDEX idx_deployment_created ON deployment_request (created_at DESC);

CREATE TABLE assessment (
    id                 BIGSERIAL PRIMARY KEY,
    deployment_id      UUID         NOT NULL REFERENCES deployment_request (id),
    requested_assessor VARCHAR(30)  NOT NULL,
    assessor           VARCHAR(30)  NOT NULL,
    model_name         VARCHAR(100),
    prompt_version     VARCHAR(30),
    risk_score         NUMERIC(4, 3) NOT NULL CHECK (risk_score BETWEEN 0 AND 1),
    level              VARCHAR(10)  NOT NULL CHECK (level IN ('LOW', 'MEDIUM', 'HIGH')),
    confidence         NUMERIC(4, 3) NOT NULL CHECK (confidence BETWEEN 0 AND 1),
    reasons            JSONB        NOT NULL,
    question_answer    TEXT,
    human_question     TEXT,
    fallback_used      BOOLEAN      NOT NULL,
    fallback_reason    VARCHAR(30),
    input_tokens       INT          NOT NULL DEFAULT 0,
    output_tokens      INT          NOT NULL DEFAULT 0,
    llm_calls          INT          NOT NULL DEFAULT 0,
    latency_ms         BIGINT       NOT NULL,
    created_at         TIMESTAMPTZ  NOT NULL
);
CREATE INDEX idx_assessment_deployment ON assessment (deployment_id, id);
-- Supports the restart-safe daily LLM call budget (sum of llm_calls since midnight).
CREATE INDEX idx_assessment_created ON assessment (created_at);

CREATE TABLE policy_decision (
    id            BIGSERIAL PRIMARY KEY,
    deployment_id UUID        NOT NULL REFERENCES deployment_request (id),
    assessment_id BIGINT      NOT NULL REFERENCES assessment (id),
    outcome       VARCHAR(20) NOT NULL CHECK (outcome IN ('AUTO_APPROVE', 'NEEDS_HUMAN', 'REJECT')),
    fired_rules   JSONB       NOT NULL,
    -- Thresholds in effect when the decision was made, so old decisions stay explainable after config changes.
    policy_config JSONB       NOT NULL,
    created_at    TIMESTAMPTZ NOT NULL
);
CREATE INDEX idx_policy_deployment ON policy_decision (deployment_id, id);

CREATE TABLE approval_task (
    id                 BIGSERIAL PRIMARY KEY,
    deployment_id      UUID         NOT NULL REFERENCES deployment_request (id),
    policy_decision_id BIGINT       NOT NULL REFERENCES policy_decision (id),
    assignee           VARCHAR(100) NOT NULL,
    escalation_level   INT          NOT NULL DEFAULT 0,
    status             VARCHAR(20)  NOT NULL CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'INFO_REQUESTED', 'ESCALATED')),
    due_at             TIMESTAMPTZ  NOT NULL,
    decided_by         VARCHAR(100),
    decision_comment   TEXT,
    decided_at         TIMESTAMPTZ,
    created_at         TIMESTAMPTZ  NOT NULL
);
-- At most one open approval task per deployment.
CREATE UNIQUE INDEX uq_approval_one_pending ON approval_task (deployment_id) WHERE status = 'PENDING';

CREATE TABLE audit_event (
    id            BIGSERIAL PRIMARY KEY,
    deployment_id UUID REFERENCES deployment_request (id),
    event_type    VARCHAR(40)  NOT NULL,
    actor         VARCHAR(120) NOT NULL,
    trace_id      VARCHAR(64),
    payload       JSONB        NOT NULL DEFAULT '{}'::jsonb,
    created_at    TIMESTAMPTZ  NOT NULL
);
CREATE INDEX idx_audit_deployment ON audit_event (deployment_id, id);

-- Append-only is enforced by the database, not just by convention in the code.
CREATE FUNCTION audit_event_is_append_only() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'audit_event is append-only (% rejected)', TG_OP;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_audit_event_append_only
    BEFORE UPDATE OR DELETE ON audit_event
    FOR EACH ROW EXECUTE FUNCTION audit_event_is_append_only();

CREATE TABLE job (
    id            BIGSERIAL PRIMARY KEY,
    type          VARCHAR(30)  NOT NULL,
    deployment_id UUID         NOT NULL REFERENCES deployment_request (id),
    payload       JSONB        NOT NULL DEFAULT '{}'::jsonb,
    status        VARCHAR(20)  NOT NULL CHECK (status IN ('PENDING', 'RUNNING', 'DONE', 'FAILED')),
    attempts      INT          NOT NULL DEFAULT 0,
    max_attempts  INT          NOT NULL DEFAULT 3,
    run_at        TIMESTAMPTZ  NOT NULL,
    locked_at     TIMESTAMPTZ,
    locked_by     VARCHAR(100),
    last_error    TEXT,
    created_at    TIMESTAMPTZ  NOT NULL,
    updated_at    TIMESTAMPTZ  NOT NULL
);
CREATE INDEX idx_job_pending_due ON job (run_at) WHERE status = 'PENDING';
CREATE INDEX idx_job_running ON job (locked_at) WHERE status = 'RUNNING';
CREATE INDEX idx_job_deployment ON job (deployment_id);
-- Never queue two pending "advance" jobs for the same deployment; duplicates are dropped with ON CONFLICT DO NOTHING.
CREATE UNIQUE INDEX uq_job_one_pending_advance ON job (deployment_id) WHERE status = 'PENDING' AND type = 'ADVANCE';
