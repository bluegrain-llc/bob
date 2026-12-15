use crate::{Shared, auth, catalog, ingest, source_api, storage};
use axum::{
    Json, Router,
    body::Bytes,
    extract::{DefaultBodyLimit, Path, Query, Request, State},
    http::{HeaderMap, StatusCode, header},
    middleware::{self, Next},
    response::{IntoResponse, Response},
    routing::{get, post},
};
use serde::Deserialize;
use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use tokio_postgres::GenericClient;
use uuid::Uuid;

#[derive(Debug)]
pub struct Error {
    status: StatusCode,
    pub message: &'static str,
}
pub type WebResult<T> = Result<T, Error>;
impl Error {
    pub fn new(status: StatusCode, message: &'static str) -> Self {
        Self { status, message }
    }
    pub fn bad(message: &'static str) -> Self {
        Self::new(StatusCode::BAD_REQUEST, message)
    }
    pub fn forbidden(message: &'static str) -> Self {
        Self::new(StatusCode::FORBIDDEN, message)
    }
    pub fn not_found(message: &'static str) -> Self {
        Self::new(StatusCode::NOT_FOUND, message)
    }
    pub fn conflict(message: &'static str) -> Self {
        Self::new(StatusCode::CONFLICT, message)
    }
    pub fn unauthorized() -> Self {
        Self::new(
            StatusCode::UNAUTHORIZED,
            "Sign in with an approved staff account.",
        )
    }
    pub fn provider_result() -> Self {
        Self::new(
            StatusCode::BAD_GATEWAY,
            "The source could not return usable data.",
        )
    }
    pub fn upstream(_: reqwest::Error) -> Self {
        Self::new(
            StatusCode::BAD_GATEWAY,
            "The upstream service is unavailable.",
        )
    }
    pub fn data(_: serde_json::Error) -> Self {
        Self::new(
            StatusCode::INTERNAL_SERVER_ERROR,
            "Stored data could not be read.",
        )
    }
}
impl From<tokio_postgres::Error> for Error {
    fn from(error: tokio_postgres::Error) -> Self {
        if error.code() == Some(&tokio_postgres::error::SqlState::UNIQUE_VIOLATION) {
            Self::conflict("This stage already has an open run.")
        } else {
            eprintln!("Backoffice PostgreSQL operation failed: {:?}", error.code());
            Self::new(
                StatusCode::INTERNAL_SERVER_ERROR,
                "The backoffice database operation failed.",
            )
        }
    }
}
impl IntoResponse for Error {
    fn into_response(self) -> Response {
        (self.status, Json(json!({"error":self.message}))).into_response()
    }
}

pub fn router(s: Shared) -> Router {
    Router::new()
        .route("/", get(index))
        .route("/onboarding", get(index))
        .route("/onboarding/{id}", get(index))
        .route("/sources", get(index))
        .route("/runs", get(index))
        .route("/review", get(index))
        .route(
            "/style.css",
            get(|| async {
                file(
                    "text/css; charset=utf-8",
                    include_bytes!("../web/style.css"),
                )
            }),
        )
        .route(
            "/app.js",
            get(|| async {
                file(
                    "text/javascript; charset=utf-8",
                    include_bytes!("../web/app.js"),
                )
            }),
        )
        .route(
            "/assets/fonts/roboto-latin.woff2",
            get(|| async {
                file(
                    "font/woff2",
                    include_bytes!("../web/assets/fonts/roboto-latin.woff2"),
                )
            }),
        )
        .route(
            "/assets/fonts/OFL.txt",
            get(|| async {
                file(
                    "text/plain; charset=utf-8",
                    include_bytes!("../web/assets/fonts/OFL.txt"),
                )
            }),
        )
        .route("/healthz", get(health))
        .route("/api/auth/config", get(auth_config))
        .route("/auth/google", get(auth::begin))
        .route("/auth/google/callback", get(auth::finish))
        .route("/api/auth/local", post(auth::dev))
        .route("/api/auth/logout", post(auth::logout))
        .route("/api/workspace", get(workspace))
        .route("/api/vehicles", post(add_vehicle))
        .route("/api/vehicles/{id}/onboarding", get(vehicle_onboarding))
        .route("/api/runs/{id}/stages/{stage}/events", get(stage_events))
        .route("/api/sources", post(add_source))
        .route("/api/sources/{id}", post(change_source))
        .route("/api/sources/{id}/test", post(source_api::test))
        .route("/api/sources/{id}/confirm", post(source_api::confirm))
        .route("/api/sources/{id}/lookup", post(source_api::lookup))
        .route(
            "/api/sources/{id}/raw",
            post(raw).layer(DefaultBodyLimit::max(8 * 1024 * 1024)),
        )
        .route("/api/runs", post(start))
        .route("/api/ai/plan", post(plan))
        .route("/api/runs/{id}/stages/{stage}/cancel", post(cancel))
        .route("/api/runs/{id}/stages/{stage}/retry", post(retry))
        .route(
            "/api/runs/{id}/stages/{stage}/review",
            get(review_details).post(review),
        )
        .route("/api/runs/{id}/publish", post(publish))
        .route("/v1/vehicle-information/{id}", get(consumer))
        .route("/v1/vehicle-information/search", get(search))
        .with_state(s)
        .layer(middleware::from_fn(security_headers))
}
async fn index() -> impl IntoResponse {
    file(
        "text/html; charset=utf-8",
        include_bytes!("../web/index.html"),
    )
}
fn file(kind: &'static str, body: &'static [u8]) -> impl IntoResponse {
    ([(header::CONTENT_TYPE, kind)], body)
}
async fn security_headers(req: Request, next: Next) -> Response {
    let mut response = next.run(req).await;
    response.headers_mut().extend([
        (header::CONTENT_SECURITY_POLICY,"default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self'; font-src 'self'; connect-src 'self'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'; form-action 'self' https://accounts.google.com".parse().unwrap()),
        (header::X_CONTENT_TYPE_OPTIONS,"nosniff".parse().unwrap()),
        (header::REFERRER_POLICY,"no-referrer".parse().unwrap()),
        (header::CACHE_CONTROL,"no-store".parse().unwrap()),
    ]);
    response
}
async fn health(State(s): State<Shared>) -> WebResult<Json<Value>> {
    s.db.lock().await.simple_query("SELECT 1").await?;
    Ok(Json(json!({"status":"ok"})))
}
async fn auth_config(State(s): State<Shared>) -> Json<Value> {
    Json(json!({"local":s.settings.dev}))
}
pub async fn audit(
    db: &impl GenericClient,
    actor: &str,
    action: &str,
    target: &str,
) -> WebResult<()> {
    db.execute(
        "INSERT INTO audit (actor,action,target) VALUES ($1,$2,$3)",
        &[&actor, &action, &target],
    )
    .await?;
    Ok(())
}

async fn workspace(State(s): State<Shared>, headers: HeaderMap) -> WebResult<Json<Value>> {
    let staff = auth::staff(&s, &headers).await?;
    let db = s.db.lock().await;
    let raw_registry = ingest::source_rows(&*db).await?;
    let rows=db.query("SELECT v.scope, r.seq, r.snapshot FROM vehicles v LEFT JOIN LATERAL
          (SELECT seq,snapshot FROM releases WHERE vehicle_id=v.id ORDER BY seq DESC LIMIT 1) r ON true
          ORDER BY v.scope->>'make',v.scope->>'model',v.scope->>'year' LIMIT 5000",&[]).await?;
    let mut vehicles = Vec::with_capacity(rows.len());
    for row in rows {
        let value: Value = row.get(0);
        let scope: catalog::Scope = serde_json::from_value(value.clone()).map_err(Error::data)?;
        let revision: Option<i64> = row.get(1);
        let records = if let Some(snapshot) = row.get::<_, Option<Value>>(2) {
            catalog::visible_snapshot(snapshot, &raw_registry)
        } else {
            json!({"records":[]})
        };
        let mut result = value;
        result["release"] = json!(revision);
        result["published"] = records["records"].clone();
        result["stages"] = serde_json::to_value(stages_for(&scope, &raw_registry, &records))
            .map_err(Error::data)?;
        vehicles.push(result);
    }
    let runs = onboarding_runs(&*db, None, &raw_registry).await?;
    let readiness = source_api::readiness(&s, &*db, &raw_registry).await?;
    Ok(Json(
        json!({"staff":staff,"sources":registry_payload(&raw_registry, &readiness),"vehicles":vehicles,"runs":runs,
        "ai_configured":s.settings.gemini_key.is_some(),"raw_configured":s.settings.bucket.is_some()}),
    ))
}
fn registry_payload(
    registry: &[(String, catalog::Source, i32)],
    readiness: &std::collections::BTreeMap<String, Value>,
) -> Value {
    Value::Object(
        registry
            .iter()
            .map(|(id, source, rev)| {
                let mut data = serde_json::to_value(source).expect("source is serializable");
                data["revision"] = json!(rev);
                if let Some(readiness) = readiness.get(id) {
                    data["readiness"] = readiness.clone();
                }
                (id.clone(), data)
            })
            .collect(),
    )
}
async fn vehicle_onboarding(
    State(s): State<Shared>,
    headers: HeaderMap,
    Path(id): Path<String>,
) -> WebResult<Json<Value>> {
    auth::staff(&s, &headers).await?;
    let db = s.db.lock().await;
    let scope = catalog::scope(&*db, &id).await?;
    let registry = ingest::source_rows(&*db).await?;
    let published = db
        .query_opt(
            "SELECT seq,snapshot FROM releases WHERE vehicle_id=$1 ORDER BY seq DESC LIMIT 1",
            &[&id],
        )
        .await?;
    let release = published.as_ref().map(|row| row.get::<_, i64>(0));
    let snapshot = published
        .map(|row| catalog::visible_snapshot(row.get(1), &registry))
        .unwrap_or(Value::Null);
    let runs = onboarding_runs(&*db, Some(&id), &registry).await?;
    let readiness = source_api::readiness(&s, &*db, &registry).await?;
    Ok(Json(json!({
        "vehicle": id, "runs": runs, "release": release, "sources": registry_payload(&registry, &readiness),
        "stages": stages_for(&scope, &registry, &snapshot)
    })))
}

async fn onboarding_runs(
    db: &impl GenericClient,
    vehicle: Option<&str>,
    registry: &[(String, catalog::Source, i32)],
) -> WebResult<Vec<Value>> {
    let rows = db.query(
        "WITH recent AS (
            SELECT id FROM runs WHERE $1::text IS NULL OR vehicle_id=$1
            ORDER BY created_at DESC,id DESC LIMIT 100
        ), active AS (
            SELECT DISTINCT run_id AS id FROM stage_jobs
            WHERE status IN ('queued','running','review') AND ($1::text IS NULL OR vehicle_id=$1)
        ), latest_stages AS (
            SELECT DISTINCT ON (j.stage) j.run_id AS id
            FROM stage_jobs j JOIN runs r ON r.id=j.run_id
            LEFT JOIN LATERAL (
                SELECT occurred_at FROM stage_job_events
                WHERE run_id=j.run_id AND stage=j.stage ORDER BY seq DESC LIMIT 1
            ) e ON true
            WHERE j.vehicle_id=$1
            ORDER BY j.stage,coalesce(e.occurred_at,r.created_at) DESC,r.id DESC
        ), selected AS (
            SELECT id FROM recent UNION SELECT id FROM active UNION SELECT id FROM latest_stages
        )
        SELECT r.id,r.vehicle_id,r.method,to_char(r.created_at AT TIME ZONE 'UTC','YYYY-MM-DD HH24:MI:SS'),
            jsonb_agg(jsonb_build_object(
                'stage',j.stage,'status',j.status,'source_id',j.input->>'source_id',
                'result',CASE WHEN $1 IS NULL THEN j.result ELSE
                    jsonb_strip_nulls(jsonb_build_object('accepted',j.result->'accepted','error',j.result->'error')) END,
                'source_revision',j.input->'source_revision',
                'input_ready',CASE WHEN j.input->>'source_id'='vpic' THEN coalesce(length(j.input->>'vin')=17,false) ELSE true END,
                'updated',to_char(e.updated AT TIME ZONE 'UTC','YYYY-MM-DD HH24:MI:SS'),
                'event_seq',e.seq::text,'attempts',e.attempts,'run_released',released.seq IS NOT NULL
            ) ORDER BY j.stage)
        FROM selected q JOIN runs r ON r.id=q.id JOIN stage_jobs j ON j.run_id=r.id
        LEFT JOIN releases released ON released.run_id=r.id
        LEFT JOIN LATERAL (
            SELECT max(occurred_at) AS updated,max(seq) AS seq,
                count(*) FILTER (WHERE event IN ('running','resumed')) AS attempts
            FROM stage_job_events WHERE run_id=j.run_id AND stage=j.stage
        ) e ON true
        GROUP BY r.id ORDER BY r.created_at DESC,r.id DESC",
        &[&vehicle],
    ).await?;
    Ok(rows
        .into_iter()
        .map(|row| {
            json!({
                "id":row.get::<_, String>(0), "vehicle":row.get::<_, String>(1),
                "method":row.get::<_, String>(2), "created":row.get::<_, String>(3),
                "jobs":review_payload(row.get(4), registry)
            })
        })
        .collect())
}

async fn stage_events(
    State(s): State<Shared>,
    headers: HeaderMap,
    Path((id, stage)): Path<(String, String)>,
) -> WebResult<Json<Value>> {
    auth::staff(&s, &headers).await?;
    let db = s.db.lock().await;
    let row = db.query_opt(
        "SELECT coalesce(jsonb_agg(history.entry ORDER BY history.seq DESC) FILTER (WHERE history.seq IS NOT NULL),'[]') FROM stage_jobs j
         LEFT JOIN LATERAL (
            SELECT seq, jsonb_build_object('event',event,'message',message,
              'at',to_char(occurred_at AT TIME ZONE 'UTC','YYYY-MM-DD HH24:MI:SS')) AS entry
            FROM stage_job_events WHERE run_id=j.run_id AND stage=j.stage
            ORDER BY seq DESC LIMIT 50
         ) history ON true
         WHERE j.run_id=$1 AND j.stage=$2 GROUP BY j.run_id,j.stage",
        &[&id, &stage],
    ).await?.ok_or_else(|| Error::not_found("Stage run not found."))?;
    Ok(Json(json!({"events":row.get::<_, Value>(0)})))
}

async fn review_details(
    State(s): State<Shared>,
    headers: HeaderMap,
    Path((id, stage)): Path<(String, String)>,
) -> WebResult<Json<Value>> {
    auth::staff(&s, &headers).await?;
    let db = s.db.lock().await;
    let row = db
        .query_opt(
            "SELECT status,result,input->>'source_id',input->'source_revision'
         FROM stage_jobs WHERE run_id=$1 AND stage=$2",
            &[&id, &stage],
        )
        .await?
        .ok_or_else(|| Error::not_found("Stage run not found."))?;
    let status: String = row.get(0);
    if status != "review" {
        return Err(Error::conflict(
            "This stage is no longer waiting for review.",
        ));
    }
    let mut result: Option<Value> = row.get(1);
    let id: Option<String> = row.get(2);
    let revision: Option<Value> = row.get(3);
    let registry = ingest::source_rows(&*db).await?;
    let usable = registry.iter().any(|(key, source, rev)| {
        id.as_ref() == Some(key)
            && revision.as_ref() == Some(&json!(rev))
            && source.permits_record()
    });
    if !usable && let Some(value) = result.as_mut() {
        *value = unavailable_evidence(value);
    }
    Ok(Json(json!({"result":result})))
}

fn unavailable_evidence(result: &Value) -> Value {
    let mut hidden = json!({
        "records": [],
        "gaps": ["Source permission changed. Review this stage as a gap or cancel it."]
    });
    if result["accepted"] == json!([]) {
        hidden["accepted"] = json!([]);
    }
    hidden
}

fn review_payload(jobs: Value, registry: &[(String, catalog::Source, i32)]) -> Value {
    let mut jobs = jobs.as_array().cloned().unwrap_or_default();
    for job in &mut jobs {
        let usable = registry.iter().any(|(id, source, rev)| {
            job["source_id"] == *id && job["source_revision"] == *rev && source.permits_record()
        });
        let input_ready = job["input_ready"] == true;
        let run_released = job["run_released"] == true;
        job["retryable"] = json!(usable && input_ready && !run_released);
        job["restart_reason"] = if run_released {
            json!("This run already has a release. Start a new run to publish this stage.")
        } else if !usable {
            json!("Source permissions changed. Start a new run with an approved source.")
        } else if !input_ready {
            json!("The VIN is no longer available. Start a new run and enter it again.")
        } else {
            Value::Null
        };
        if !job["result"].is_null() && job["status"] != "failed" && !usable {
            job["result"] = unavailable_evidence(&job["result"]);
        }
        let object = job.as_object_mut().expect("job object");
        object.remove("source_revision");
        object.remove("input_ready");
        object.remove("run_released");
    }
    json!(jobs)
}
fn stages_for(
    scope: &catalog::Scope,
    registry: &[(String, catalog::Source, i32)],
    published: &Value,
) -> Vec<Value> {
    catalog::SEED.stages.iter().map(|stage|{
        let applicable:Vec<_>=registry.iter().filter(|(id,source,_)| catalog::applies(source,id,stage,scope)).collect();
        let evidence:Vec<_>=published["records"].as_array().into_iter().flatten().filter(|record|record["stage"]==stage.id)
            .filter_map(|r|r["title"].as_str()).collect();
        let source_ids:Vec<_>=applicable.iter().map(|(id,_,_)|id).collect();
        let manual_sources:Vec<_>=applicable.iter().filter(|(_,source,_)|source.permits_record() && source.mode=="Manual entry").map(|(id,_,_)|id).collect();
        let active=applicable.iter().any(|(_,source,_)|source.permits_record() && source.mode=="Import");
        let access=if stage.access=="inactive" && !active {"inactive"}else if active {"active"}else if stage.access=="api" {"api"}else if stage.access=="reference"{"reference"}else if !manual_sources.is_empty(){"active"}else{"inactive"};
        let mut gaps=stage.gaps.clone();
        if !evidence.is_empty() && let Some(reported)=published["coverage"][&stage.id].as_array() {
            gaps=reported.iter().filter_map(Value::as_str).map(str::to_owned).collect();
        }
        if evidence.is_empty() && gaps.is_empty(){gaps.push("No reviewed information is published for this vehicle.".into());}
        let coverage=if evidence.is_empty(){"missing"}else if gaps.is_empty(){"verified"}else{"partial"};
        json!({"id":stage.id,"name":stage.name,"icon":stage.icon,"detail":stage.detail,"priority":stage.priority,
            "sources":source_ids,"manual_sources":manual_sources,"access":access,"coverage":coverage,
            "gaps":gaps,"verified":evidence,"can_fetch":ingest::can_fetch(stage,scope,registry,true)})
    }).collect()
}

async fn add_vehicle(
    State(s): State<Shared>,
    headers: HeaderMap,
    Json(mut scope): Json<catalog::Scope>,
) -> WebResult<Json<Value>> {
    let actor = write_access(&s, &headers, "operator").await?;
    scope.id = Uuid::new_v4().simple().to_string();
    if !scope.valid() {
        return Err(Error::bad(
            "Enter a valid year, make, model, market and vehicle type.",
        ));
    }
    let mut db = s.db.lock().await;
    let tx = db.transaction().await?;
    let value = serde_json::to_value(&scope).map_err(Error::data)?;
    let existing = tx
        .query_opt(
            "SELECT id FROM vehicles WHERE scope-'id'=$1::jsonb-'id'",
            &[&value],
        )
        .await?;
    if existing.is_some() {
        return Err(Error::conflict(
            "That exact vehicle scope is already registered.",
        ));
    }
    tx.execute(
        "INSERT INTO vehicles (id,scope) VALUES ($1,$2)",
        &[&scope.id, &value],
    )
    .await?;
    audit(&tx, &actor.subject, "add_vehicle", &scope.id).await?;
    tx.commit().await?;
    Ok(Json(json!({"id":scope.id})))
}
async fn add_source(
    State(s): State<Shared>,
    headers: HeaderMap,
    Json(mut source): Json<catalog::Source>,
) -> WebResult<Json<Value>> {
    let actor = write_access(&s, &headers, "operator").await?;
    source.status = "inactive".into();
    source.retain_derived = false;
    source.retain_raw = false;
    source.ai = false;
    source.publish = false;
    source.cache_hours = 0;
    source.check()?;
    let id = Uuid::new_v4().simple().to_string();
    let mut db = s.db.lock().await;
    let tx = db.transaction().await?;
    if let Some(vehicle) = &source.vehicle {
        catalog::scope(&tx, vehicle).await?;
    }
    tx.execute(
        "INSERT INTO sources (id,details) VALUES ($1,$2)",
        &[&id, &serde_json::to_value(source).map_err(Error::data)?],
    )
    .await?;
    audit(&tx, &actor.subject, "register_source", &id).await?;
    tx.commit().await?;
    Ok(Json(json!({"id":id})))
}
#[derive(Deserialize)]
struct SourceChange {
    revision: i32,
    status: String,
    license: String,
    retain_raw: bool,
    retain_derived: bool,
    publish: bool,
    #[serde(default)]
    cache_hours: u16,
}
async fn change_source(
    State(s): State<Shared>,
    headers: HeaderMap,
    Path(id): Path<String>,
    Json(change): Json<SourceChange>,
) -> WebResult<StatusCode> {
    let actor = write_access(&s, &headers, "admin").await?;
    if !["active", "inactive"].contains(&change.status.as_str()) {
        return Err(Error::bad("Choose active or inactive."));
    }
    let mut db = s.db.lock().await;
    let tx = db.transaction().await?;
    let (mut source, revision) = catalog::source(&tx, &id).await?;
    if revision != change.revision {
        return Err(Error::conflict(
            "Source permissions changed. Reload the source.",
        ));
    }
    if change.status == "active"
        && source.mode == "API only"
        && !s.settings.api_connectors.contains_key(&id)
    {
        return Err(Error::bad(
            "No approved live connector is installed for this API-only source.",
        ));
    }
    if change.publish && !change.retain_derived {
        return Err(Error::bad(
            "Publishing requires permission to retain the normalized records.",
        ));
    }
    source.status = change.status;
    source.license = change.license;
    source.retain_raw = change.retain_raw;
    source.retain_derived = change.retain_derived;
    source.publish = change.publish;
    source.cache_hours = change.cache_hours;
    source.check()?;
    tx.execute(
        "UPDATE sources SET details=$2,revision=revision+1,updated_at=now() WHERE id=$1",
        &[&id, &serde_json::to_value(source).map_err(Error::data)?],
    )
    .await?;
    audit(&tx, &actor.subject, "change_source_policy", &id).await?;
    tx.commit().await?;
    Ok(StatusCode::NO_CONTENT)
}
async fn raw(
    State(s): State<Shared>,
    headers: HeaderMap,
    Path(id): Path<String>,
    bytes: Bytes,
) -> WebResult<Json<Value>> {
    let actor = write_access(&s, &headers, "operator").await?;
    if bytes.is_empty() {
        return Err(Error::bad("Select a source artifact."));
    }
    let bucket = s.settings.bucket.as_ref().ok_or_else(|| {
        Error::new(
            StatusCode::SERVICE_UNAVAILABLE,
            "The private evidence bucket is not configured.",
        )
    })?;
    let mut db = s.db.lock().await;
    let tx = db.transaction().await?;
    let row = tx
        .query_opt("SELECT details FROM sources WHERE id=$1 FOR UPDATE", &[&id])
        .await?
        .ok_or_else(|| Error::not_found("Source not found"))?;
    let source: catalog::Source = serde_json::from_value(row.get(0)).map_err(Error::data)?;
    if source.status != "active"
        || !source.retain_raw
        || !matches!(source.mode.as_str(), "Import" | "Manual entry")
    {
        return Err(Error::forbidden(
            "This source does not permit storing original files.",
        ));
    }
    let hash = auth::hash(&bytes);
    if tx
        .query_opt(
            "SELECT 1 FROM raw_artifacts WHERE source_id=$1 AND sha256=$2",
            &[&id, &hash],
        )
        .await?
        .is_some()
    {
        return Ok(Json(json!({"sha256":hash})));
    }
    let object = format!("sources/{id}/{hash}");
    let generation = storage::put(&s, bucket, &object, bytes).await?;
    tx.execute(
        "INSERT INTO raw_artifacts (source_id,sha256,generation,object_name) VALUES ($1,$2,$3,$4)",
        &[&id, &hash, &generation, &object],
    )
    .await?;
    audit(&tx, &actor.subject, "archive_raw", &id).await?;
    tx.commit().await?;
    Ok(Json(json!({"sha256":hash})))
}
pub async fn write_access(s: &Shared, headers: &HeaderMap, role: &str) -> WebResult<auth::Staff> {
    auth::origin(s, headers)?;
    let actor = auth::staff(s, headers).await?;
    actor.require(role)?;
    Ok(actor)
}

async fn start(
    State(s): State<Shared>,
    headers: HeaderMap,
    Json(input): Json<ingest::Start>,
) -> WebResult<Json<Value>> {
    let actor = write_access(&s, &headers, "operator").await?;
    let mut db = s.db.lock().await;
    ingest::start(&mut db, &actor.subject, input)
        .await
        .map(Json)
}
#[derive(Deserialize)]
struct Plan {
    vehicle: String,
    request: String,
    stages: Vec<String>,
    #[serde(default)]
    vin_set: bool,
}
async fn plan(
    State(s): State<Shared>,
    headers: HeaderMap,
    Json(plan): Json<Plan>,
) -> WebResult<Json<Value>> {
    write_access(&s, &headers, "operator").await?;
    if plan.stages.len() > catalog::SEED.stages.len() {
        return Err(Error::bad("Choose only known stages."));
    }
    let (scope, eligible) = {
        let db = s.db.lock().await;
        let scope = catalog::scope(&*db, &plan.vehicle).await?;
        let registry = ingest::source_rows(&*db).await?;
        let eligible: Vec<String> = catalog::SEED
            .stages
            .iter()
            .filter(|s| {
                plan.stages.contains(&s.id) && ingest::can_fetch(s, &scope, &registry, plan.vin_set)
            })
            .map(|s| s.id.clone())
            .collect();
        (scope, eligible)
    };
    let selected = ingest::plan_ai(&s, scope, &plan.request, &eligible).await?;
    Ok(Json(json!({"stages":selected})))
}
async fn cancel(
    State(s): State<Shared>,
    headers: HeaderMap,
    Path((id, stage)): Path<(String, String)>,
) -> WebResult<StatusCode> {
    update_job(s,headers,id,stage,"cancel_stage",
        "UPDATE stage_jobs SET status='canceled',lease=NULL,result=NULL WHERE run_id=$1 AND stage=$2 AND status IN ('queued','running','review','failed')").await
}
async fn retry(
    State(s): State<Shared>,
    headers: HeaderMap,
    Path((id, stage)): Path<(String, String)>,
) -> WebResult<StatusCode> {
    update_job(s,headers,id,stage,"retry_stage",
        "UPDATE stage_jobs SET status='queued',lease=NULL,result=NULL,leased_at=NULL WHERE run_id=$1 AND stage=$2 AND status IN ('failed','canceled') AND (input->>'source_id'<>'vpic' OR length(input->>'vin')=17) AND NOT EXISTS (SELECT 1 FROM releases WHERE run_id=$1)").await
}
async fn update_job(
    s: Shared,
    headers: HeaderMap,
    id: String,
    stage: String,
    kind: &str,
    sql: &str,
) -> WebResult<StatusCode> {
    let actor = write_access(&s, &headers, "operator").await?;
    let mut db = s.db.lock().await;
    let tx = db.transaction().await?;
    if kind == "retry_stage" {
        tx.query_opt("SELECT id FROM runs WHERE id=$1 FOR UPDATE", &[&id])
            .await?;
    }
    if tx.execute(sql, &[&id, &stage]).await? != 1 {
        return Err(Error::conflict(
            "The stage has moved. Refresh its current status.",
        ));
    }
    audit(&tx, &actor.subject, kind, &format!("{id}/{stage}")).await?;
    tx.commit().await?;
    Ok(StatusCode::NO_CONTENT)
}
#[derive(Deserialize)]
struct Review {
    accept: Vec<usize>,
}
async fn review(
    State(s): State<Shared>,
    headers: HeaderMap,
    Path((id, stage)): Path<(String, String)>,
    Json(review): Json<Review>,
) -> WebResult<StatusCode> {
    let actor = write_access(&s, &headers, "reviewer").await?;
    let mut db = s.db.lock().await;
    let tx = db.transaction().await?;
    let row=tx.query_opt("SELECT result,input FROM stage_jobs WHERE run_id=$1 AND stage=$2 AND status='review' FOR UPDATE",&[&id,&stage]).await?
        .ok_or_else(||Error::conflict("The stage is no longer waiting for review."))?;
    let mut result: Value = row.get(0);
    let input: Value = row.get(1);
    let records = result["records"]
        .as_array()
        .ok_or_else(Error::provider_result)?;
    if !review.accept.iter().all(|offset| *offset < records.len()) {
        return Err(Error::bad("One of the selected records is not available."));
    }
    if !review.accept.is_empty() {
        let source_id = input["source_id"]
            .as_str()
            .ok_or_else(Error::provider_result)?;
        let (source, rev) = catalog::source(&tx, source_id).await?;
        if !source.permits_record() || !source.publish || input["source_revision"] != rev {
            return Err(Error::forbidden(
                "The source policy does not permit publishing these records.",
            ));
        }
    }
    result["accepted"] = json!(review.accept);
    result["reviewed_by"] = json!(actor.subject);
    tx.execute(
        "UPDATE stage_jobs SET result=$3 WHERE run_id=$1 AND stage=$2",
        &[&id, &stage, &result],
    )
    .await?;
    audit(
        &tx,
        &actor.subject,
        "review_stage",
        &format!("{id}/{stage}"),
    )
    .await?;
    tx.commit().await?;
    Ok(StatusCode::NO_CONTENT)
}
async fn publish(
    State(s): State<Shared>,
    headers: HeaderMap,
    Path(id): Path<String>,
) -> WebResult<Json<Value>> {
    let actor = write_access(&s, &headers, "reviewer").await?;
    let mut db = s.db.lock().await;
    let tx = db.transaction().await?;
    let run = tx
        .query_opt("SELECT vehicle_id FROM runs WHERE id=$1 FOR UPDATE", &[&id])
        .await?
        .ok_or_else(|| Error::not_found("Run not found"))?;
    let vehicle: String = run.get(0);
    tx.query_one(
        "SELECT id FROM vehicles WHERE id=$1 FOR UPDATE",
        &[&vehicle],
    )
    .await?;
    if let Some(row) = tx
        .query_opt("SELECT seq FROM releases WHERE run_id=$1", &[&id])
        .await?
    {
        return Ok(Json(json!({"release":row.get::<_,i64>(0)})));
    }
    let jobs = tx
        .query(
            "SELECT stage,status,result FROM stage_jobs WHERE run_id=$1 FOR UPDATE",
            &[&id],
        )
        .await?;
    if jobs
        .iter()
        .any(|row| ["queued", "running"].contains(&row.get::<_, String>(1).as_str()))
    {
        return Err(Error::conflict(
            "Wait for running stages or cancel them before publication.",
        ));
    }
    let prior = tx
        .query_opt(
            "SELECT snapshot FROM releases WHERE vehicle_id=$1 ORDER BY seq DESC LIMIT 1",
            &[&vehicle],
        )
        .await?;
    let mut coverage = serde_json::Map::new();
    let mut all = Vec::new();
    if let Some(prior) = prior {
        let snapshot: Value = prior.get(0);
        coverage = snapshot["coverage"]
            .as_object()
            .cloned()
            .unwrap_or_default();
        all = catalog::visible_snapshot(snapshot, &ingest::source_rows(&tx).await?)["records"]
            .as_array()
            .cloned()
            .unwrap_or_default();
    }
    let mut any_reviewed = false;
    for row in &jobs {
        if row.get::<_, String>(1) != "review" {
            continue;
        }
        let stage: String = row.get(0);
        let result: Value = row.get(2);
        let accepted = result["accepted"]
            .as_array()
            .ok_or_else(|| Error::conflict("Review each completed stage before publication."))?;
        let materials = result["records"]
            .as_array()
            .ok_or_else(Error::provider_result)?;
        any_reviewed = true;
        for index in accepted {
            let record = materials
                .get(index.as_u64().ok_or_else(Error::provider_result)? as usize)
                .ok_or_else(Error::provider_result)?;
            let source_id = record["source_id"]
                .as_str()
                .ok_or_else(Error::provider_result)?;
            let locked = tx
                .query_one(
                    "SELECT details,revision FROM sources WHERE id=$1 FOR SHARE",
                    &[&source_id],
                )
                .await?;
            if !catalog::record_perm(&locked.get(0), record)
                || record["source_revision"] != locked.get::<_, i32>(1)
            {
                return Err(Error::forbidden(
                    "A reviewed source changed. Remove its record from the review before publishing.",
                ));
            }
            all.retain(|old| {
                !(old["stage"] == record["stage"]
                    && old["title"] == record["title"]
                    && old["source_id"] == record["source_id"])
            });
            all.push(record.clone());
        }
        coverage.insert(stage, result["gaps"].clone());
    }
    if !any_reviewed {
        return Err(Error::conflict("A release needs a reviewed stage."));
    }
    let snapshot = json!({"records":all,"coverage":coverage});
    let row=tx.query_one("INSERT INTO releases (vehicle_id,run_id,actor,snapshot) VALUES ($1,$2,$3,$4) RETURNING seq",&[&vehicle,&id,&actor.subject,&snapshot]).await?;
    tx.execute(
        "UPDATE stage_jobs SET status='published' WHERE run_id=$1 AND status='review'",
        &[&id],
    )
    .await?;
    audit(&tx, &actor.subject, "publish_release", &id).await?;
    tx.commit().await?;
    Ok(Json(json!({"release":row.get::<_,i64>(0)})))
}
fn consumer_access(s: &Shared, headers: &HeaderMap) -> WebResult<()> {
    let expected = s
        .settings
        .consumer_key
        .as_deref()
        .ok_or_else(Error::unauthorized)?;
    let found = headers
        .get(header::AUTHORIZATION)
        .and_then(|h| h.to_str().ok())
        .and_then(|v| v.strip_prefix("Bearer "))
        .ok_or_else(Error::unauthorized)?;
    let a = Sha256::digest(expected);
    let b = Sha256::digest(found);
    if a.iter().zip(b).fold(0u8, |acc, (x, y)| acc | (x ^ y)) != 0 {
        return Err(Error::unauthorized());
    }
    Ok(())
}
#[derive(Deserialize, Default)]
struct Search {
    q: Option<String>,
    stage: Option<String>,
}
async fn consumer(
    State(s): State<Shared>,
    headers: HeaderMap,
    Path(id): Path<String>,
    Query(query): Query<Search>,
) -> WebResult<Json<Value>> {
    fetch_publication(&s, &headers, &id, query).await
}
#[derive(Deserialize)]
struct SearchScoped {
    id: String,
    q: Option<String>,
    stage: Option<String>,
}
async fn search(
    State(s): State<Shared>,
    headers: HeaderMap,
    Query(query): Query<SearchScoped>,
) -> WebResult<Json<Value>> {
    fetch_publication(
        &s,
        &headers,
        &query.id,
        Search {
            q: query.q,
            stage: query.stage,
        },
    )
    .await
}
async fn fetch_publication(
    s: &Shared,
    headers: &HeaderMap,
    id: &str,
    query: Search,
) -> WebResult<Json<Value>> {
    consumer_access(s, headers)?;
    let db = s.db.lock().await;
    let scope = catalog::scope(&*db, id).await?;
    let Some(row) = db
        .query_opt(
            "SELECT seq,snapshot FROM releases WHERE vehicle_id=$1 ORDER BY seq DESC LIMIT 1",
            &[&id],
        )
        .await?
    else {
        return Err(Error::not_found(
            "No published information for this vehicle.",
        ));
    };
    let snapshot: Value = row.get(1);
    let registry = ingest::source_rows(&*db).await?;
    let visible = catalog::visible_snapshot(snapshot, &registry);
    let q = query.q.unwrap_or_default().to_lowercase();
    if q.len() > 200 {
        return Err(Error::bad("Shorten the search query."));
    }
    let records: Vec<&Value> = visible["records"]
        .as_array()
        .into_iter()
        .flatten()
        .filter(|r| {
            query
                .stage
                .as_ref()
                .is_none_or(|stage| r["stage"] == *stage)
                && q.split_whitespace().all(|term| {
                    ["title", "text"]
                        .iter()
                        .filter_map(|key| r[key].as_str())
                        .chain(
                            r["steps"]
                                .as_array()
                                .into_iter()
                                .flatten()
                                .filter_map(Value::as_str),
                        )
                        .any(|text| text.to_lowercase().contains(term))
                })
        })
        .take(100)
        .collect();
    let coverage = stages_for(&scope, &registry, &visible);
    Ok(Json(
        json!({"vehicle":scope,"release":row.get::<_,i64>(0),"records":records,
        "coverage":coverage.iter().map(|s|json!({"id":s["id"],"coverage":s["coverage"],"gaps":s["gaps"]})).collect::<Vec<_>>()}),
    ))
}
