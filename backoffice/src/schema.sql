CREATE TABLE IF NOT EXISTS vehicles (
  id text PRIMARY KEY,
  scope jsonb NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now()
);
ALTER TABLE vehicles ADD COLUMN IF NOT EXISTS repair_fitment_key text;
CREATE UNIQUE INDEX IF NOT EXISTS exact_repair_vehicle ON vehicles (repair_fitment_key);
CREATE TABLE IF NOT EXISTS sources (
  id text PRIMARY KEY,
  details jsonb NOT NULL,
  revision integer NOT NULL DEFAULT 1,
  updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE IF NOT EXISTS identities (
  token_hash text PRIMARY KEY,
  subject text NOT NULL,
  email text NOT NULL,
  expires_at timestamptz NOT NULL
);
CREATE TABLE IF NOT EXISTS sign_in (
  state_hash text PRIMARY KEY,
  verifier text NOT NULL,
  nonce text NOT NULL,
  expires_at timestamptz NOT NULL
);
CREATE TABLE IF NOT EXISTS runs (
  id text PRIMARY KEY,
  vehicle_id text NOT NULL REFERENCES vehicles (id),
  actor text NOT NULL,
  method text NOT NULL CHECK (method IN ('Manual','AI')),
  created_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE IF NOT EXISTS stage_jobs (
  run_id text NOT NULL REFERENCES runs (id),
  vehicle_id text NOT NULL REFERENCES vehicles (id),
  stage text NOT NULL,
  status text NOT NULL CHECK (status IN ('queued','running','review','failed','canceled','published')),
  input jsonb NOT NULL,
  result jsonb,
  lease text,
  leased_at timestamptz,
  PRIMARY KEY (run_id, stage)
);
CREATE UNIQUE INDEX IF NOT EXISTS active_stage_job ON stage_jobs (vehicle_id, stage) WHERE status IN ('queued','running','review');
CREATE INDEX IF NOT EXISTS queued_stage_job ON stage_jobs (status, leased_at);
CREATE TABLE IF NOT EXISTS releases (
  seq bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  vehicle_id text NOT NULL REFERENCES vehicles (id),
  run_id text NOT NULL REFERENCES runs (id) UNIQUE,
  actor text NOT NULL,
  snapshot jsonb NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS vehicle_release ON releases (vehicle_id, seq DESC);
CREATE TABLE IF NOT EXISTS raw_artifacts (
  source_id text NOT NULL REFERENCES sources (id),
  sha256 text NOT NULL,
  generation text NOT NULL,
  object_name text NOT NULL,
  bucket text NOT NULL DEFAULT '',
  PRIMARY KEY (source_id, sha256, bucket)
);
DO $$
BEGIN
  LOCK TABLE raw_artifacts IN ACCESS EXCLUSIVE MODE;
  ALTER TABLE raw_artifacts ADD COLUMN IF NOT EXISTS bucket text NOT NULL DEFAULT '';
  IF NOT EXISTS (
    SELECT 1 FROM pg_constraint WHERE conrelid='raw_artifacts'::regclass AND contype='p' AND cardinality(conkey)=3
  ) THEN
    ALTER TABLE raw_artifacts DROP CONSTRAINT raw_artifacts_pkey, ADD PRIMARY KEY (source_id, sha256, bucket);
  END IF;
END
$$;
CREATE TABLE IF NOT EXISTS repair_raw_intents (
  run_id text NOT NULL,
  source_id text NOT NULL,
  bucket text NOT NULL,
  request_key text NOT NULL,
  sha256 text NOT NULL,
  created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
  PRIMARY KEY (run_id, bucket, request_key, sha256)
);
CREATE TABLE IF NOT EXISTS audit (
  seq bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  actor text NOT NULL,
  action text NOT NULL,
  target text NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS stage_job_events (
  seq bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  run_id text NOT NULL,
  stage text NOT NULL,
  event text NOT NULL CHECK (event IN ('queued','running','resumed','review','reviewed','failed','canceled','retried','published')),
  message text,
  occurred_at timestamptz NOT NULL DEFAULT clock_timestamp(),
  FOREIGN KEY (run_id, stage) REFERENCES stage_jobs (run_id, stage)
);
CREATE INDEX IF NOT EXISTS stage_job_event_history ON stage_job_events (run_id, stage, seq DESC);
CREATE INDEX IF NOT EXISTS vehicle_run_history ON runs (vehicle_id, created_at DESC, id DESC);
CREATE INDEX IF NOT EXISTS vehicle_stage_history ON stage_jobs (vehicle_id, stage, run_id);

CREATE OR REPLACE FUNCTION record_stage_job_event() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  next_event text;
BEGIN
  next_event := NEW.status;
  IF TG_OP = 'UPDATE' THEN
    IF NEW.status = OLD.status THEN
      IF NEW.status = 'running' AND NEW.lease IS DISTINCT FROM OLD.lease THEN
        next_event := 'resumed';
      ELSIF NEW.status = 'review' AND NEW.result->'accepted' IS DISTINCT FROM OLD.result->'accepted' THEN
        next_event := 'reviewed';
      ELSE
        RETURN NULL;
      END IF;
    ELSIF NEW.status = 'queued' THEN
      next_event := 'retried';
    END IF;
  END IF;
  INSERT INTO stage_job_events (run_id, stage, event, message)
    VALUES (NEW.run_id, NEW.stage, next_event,
      CASE WHEN next_event = 'failed' THEN NEW.result->>'error' END);
  RETURN NULL;
END
$$;

CREATE OR REPLACE TRIGGER stage_job_state_change
  AFTER INSERT OR UPDATE ON stage_jobs
  FOR EACH ROW EXECUTE FUNCTION record_stage_job_event();

CREATE TABLE IF NOT EXISTS source_api_tests (
  source_id text PRIMARY KEY REFERENCES sources (id),
  revision integer NOT NULL,
  connector_key text NOT NULL,
  test_id text NOT NULL,
  vehicle_id text NOT NULL REFERENCES vehicles (id),
  tested_at timestamptz NOT NULL DEFAULT now(),
  error text,
  confirmed_at timestamptz
);

CREATE TABLE IF NOT EXISTS source_api_cache (
  object_id text PRIMARY KEY,
  source_id text NOT NULL REFERENCES sources (id),
  revision integer NOT NULL,
  request_key text NOT NULL,
  bucket text NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  expires_at timestamptz NOT NULL,
  generation text,
  sha256 text
);
CREATE INDEX IF NOT EXISTS source_api_cache_lookup
  ON source_api_cache (source_id, revision, request_key, bucket, expires_at DESC)
  WHERE generation IS NOT NULL;
CREATE INDEX IF NOT EXISTS stage_job_source_revision
  ON stage_jobs ((input->>'source_id'), (input->'source_revision'));
CREATE INDEX IF NOT EXISTS source_api_cache_expiry ON source_api_cache (expires_at);

CREATE TABLE IF NOT EXISTS repair_import_candidates (
  source_id text NOT NULL REFERENCES sources (id),
  source_revision integer NOT NULL,
  vehicle_id text NOT NULL,
  operation text NOT NULL,
  document_id text NOT NULL,
  document_revision text NOT NULL,
  run_id text NOT NULL REFERENCES runs (id),
  PRIMARY KEY (source_id, vehicle_id, operation, document_id, document_revision)
);
