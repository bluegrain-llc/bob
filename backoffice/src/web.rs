use crate::{Shared, auth, catalog, ingest, repair_import, source_api, storage};
use axum::{
    Json, Router,
    body::Bytes,
    extract::{DefaultBodyLimit, Path, Query, Request, State},
    http::{HeaderMap, StatusCode, header},
    middleware::{self, Next},
    response::{IntoResponse, Response},
    routing::{get, post},
};
use garageaid_backoffice::procedure::{Delivery, MAX_PROCEDURE_JSON_BYTES};
use garageaid_backoffice::repair_document::{self, Document, MAX_DOCUMENT_JSON_BYTES};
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
        .route(
            "/api/repair-imports",
            post(repair_import::start).layer(DefaultBodyLimit::max(MAX_DOCUMENT_JSON_BYTES)),
        )
        .route(
            "/api/vehicles/{id}/documents/{run}/assets/{index}",
            get(staff_asset),
        )
        .route("/api/ai/plan", post(plan))
        .route("/api/runs/{id}/stages/{stage}/cancel", post(cancel))
        .route("/api/runs/{id}/stages/{stage}/retry", post(retry))
        .route(
            "/api/runs/{id}/stages/{stage}/review",
            get(review_details).post(review),
        )
        .route("/api/runs/{id}/publish", post(publish))
        .route("/v1/vehicle-information/{id}", get(consumer))
        .route(
            "/v1/vehicle-information/{id}/documents/{run}/assets/{index}",
            get(consumer_asset),
        )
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
    let runs = onboarding_runs(&s, &*db, None, &raw_registry, &staff).await?;
    let readiness = source_api::readiness(&s, &*db, &raw_registry).await?;
    Ok(Json(
        json!({"staff":staff,"sources":registry_payload(&s, &raw_registry, &readiness),"vehicles":vehicles,"runs":runs,
        "ai_configured":s.settings.gemini_key.is_some(),"raw_configured":storage::raw_bucket(&s).is_ok(),
        "repair_upload_limit":MAX_PROCEDURE_JSON_BYTES,"document_upload_limit":MAX_DOCUMENT_JSON_BYTES}),
    ))
}
fn registry_payload(
    s: &Shared,
    registry: &[(String, catalog::Source, i32)],
    readiness: &std::collections::BTreeMap<String, Value>,
) -> Value {
    Value::Object(
        registry
            .iter()
            .map(|(id, source, rev)| {
                let mut data = serde_json::to_value(source).expect("source is serializable");
                data.as_object_mut()
                    .expect("source object")
                    .remove("procedure_connector");
                let [file_granted, api_granted] = repair_import::routes(s, id, source);
                let raw_ready = repair_import::raw_ready(s, source);
                let [file, api] = [file_granted && raw_ready, api_granted && raw_ready];
                if source.mode == "Import"
                    && source
                        .stage
                        .as_deref()
                        .is_some_and(repair_document::supports_stage)
                {
                    data["repair_routes"] = json!({"file":file,"api":api});
                    if source.procedure_api && !api_granted {
                        data["repair_connector_configured"] =
                            json!(source_api::repair_connector_key(s, id, source).is_some());
                    }
                }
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
    let staff = auth::staff(&s, &headers).await?;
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
    let runs = onboarding_runs(&s, &*db, Some(&id), &registry, &staff).await?;
    let readiness = source_api::readiness(&s, &*db, &registry).await?;
    Ok(Json(json!({
        "vehicle": id, "runs": runs, "release": release, "sources": registry_payload(&s, &registry, &readiness),
        "stages": stages_for(&scope, &registry, &snapshot),
        "documents": snapshot["records"].as_array().into_iter().flatten()
            .filter(|record| record["document"].is_object()).collect::<Vec<_>>()
    })))
}

async fn onboarding_runs(
    s: &Shared,
    db: &impl GenericClient,
    vehicle: Option<&str>,
    registry: &[(String, catalog::Source, i32)],
    staff: &auth::Staff,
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
                'operation',j.input#>>'{repair_import,operation}',
                'repair_delivery',j.input#>'{repair_import,delivery}',
                'owned_raw_file',r.actor=$2 AND j.input#>'{repair_import,raw_file}'='true'::jsonb,
                'repair_gaps',coalesce(j.result#>'{repair,gaps}' <> '[]'::jsonb,false),
                'result',CASE WHEN $1 IS NULL AND NOT j.input ? 'repair_import' THEN j.result ELSE
                    jsonb_strip_nulls(jsonb_build_object('accepted',j.result->'accepted','error',j.result->'error',
                      'duplicate',j.result->'duplicate','original_required',j.result->'original_required',
                      'document_id',j.result#>'{repair,document_id}','document_revision',j.result#>'{repair,revision}')) END,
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
        &[&vehicle,&staff.subject],
    ).await?;
    Ok(rows
        .into_iter()
        .map(|row| {
            json!({
                "id":row.get::<_, String>(0), "vehicle":row.get::<_, String>(1),
                "method":row.get::<_, String>(2), "created":row.get::<_, String>(3),
                "jobs":review_payload(s, row.get(4), registry, staff.require("operator").is_ok())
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
    let mut result: Option<Value> = row.get(1);
    let editable = status == "review";
    let saved_gaps = status == "published"
        && result.as_ref().is_some_and(|result| {
            result["repair"]["gaps"]
                .as_array()
                .is_some_and(|gaps| !gaps.is_empty())
        });
    if !(editable || saved_gaps) {
        return Err(Error::conflict(
            "This stage is no longer waiting for review.",
        ));
    }
    let id: Option<String> = row.get(2);
    let revision: Option<Value> = row.get(3);
    let registry = ingest::source_rows(&*db).await?;
    let usable = registry.iter().find(|(key, source, rev)| {
        id.as_ref() == Some(key)
            && revision.as_ref() == Some(&json!(rev))
            && source.permits_record()
    });
    if saved_gaps && usable.is_none() {
        return Err(Error::forbidden(
            "Source permissions changed. Start a new import with an approved source.",
        ));
    }
    if usable.is_none()
        && let Some(value) = result.as_mut()
    {
        *value = unavailable_evidence(value);
    }
    Ok(Json(
        json!({"result":result,"editable":editable,"can_publish":editable && usable.is_some_and(|(_,source,_)| source.publish)}),
    ))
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

fn review_payload(
    s: &Shared,
    jobs: Value,
    registry: &[(String, catalog::Source, i32)],
    operator: bool,
) -> Value {
    let mut jobs = jobs.as_array().cloned().unwrap_or_default();
    for job in &mut jobs {
        let source = registry.iter().find(|(id, source, rev)| {
            job["source_id"] == *id && job["source_revision"] == *rev && source.permits_record()
        });
        let usable = source.is_some();
        let current_route = match Delivery::deserialize(&job["repair_delivery"]) {
            Ok(delivery) => source
                .is_some_and(|(id, source, _)| repair_import::route_open(s, id, source, delivery)),
            Err(_) => job["repair_delivery"].is_null(),
        };
        let input_ready = job["input_ready"] == true;
        let run_released = job["run_released"] == true;
        let manual_file_action = job["result"]["original_required"] == true;
        let duplicate = job["result"]["duplicate"] == true;
        if operator
            && job["owned_raw_file"] == true
            && job["status"] == "failed"
            && current_route
            && !run_released
            && !duplicate
            && manual_file_action
        {
            job["can_resume_original"] = json!(true);
        }
        job["retryable"] = json!(
            usable
                && current_route
                && input_ready
                && !run_released
                && !duplicate
                && !manual_file_action
        );
        job["restart_reason"] = if duplicate || manual_file_action {
            Value::Null
        } else if run_released {
            json!("This run already has a release. Start a new run to publish this stage.")
        } else if !usable {
            json!("Source permissions changed. Start a new run with an approved source.")
        } else if !current_route {
            json!(
                "Check the source's repair delivery approval and configuration, then start a new import."
            )
        } else if !input_ready {
            json!("The VIN is no longer available. Start a new run and enter it again.")
        } else {
            Value::Null
        };
        if !job["result"].is_null()
            && !usable
            && (job["status"] != "failed" || !job["operation"].is_null())
        {
            job["result"] = unavailable_evidence(&job["result"]);
        }
        if !usable {
            job["repair_gaps"] = json!(false);
        }
        let object = job.as_object_mut().expect("job object");
        object.remove("source_revision");
        object.remove("input_ready");
        object.remove("run_released");
        object.remove("repair_delivery");
        object.remove("owned_raw_file");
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
        if gaps == stage.gaps && !stage.operation_gaps.is_empty() {
            for gap in &stage.operation_gaps {
                let covered = published["records"].as_array().into_iter().flatten().any(|record|
                    record["stage"] == stage.id && record["procedure"].is_object() && record["operation"] == gap.operation
                );
                if covered {
                    gaps.retain(|label| label != &gap.label);
                }
            }
            if gaps.is_empty() {
                gaps.push("Additional repair procedures have not been reviewed for this vehicle.".into());
            }
        }
        if evidence.is_empty() && gaps.is_empty(){gaps.push("No reviewed information is published for this vehicle.".into());}
        let coverage=if evidence.is_empty(){"missing"}else if gaps.is_empty(){"verified"}else{"partial"};
        json!({"id":stage.id,"name":stage.name,"icon":stage.icon,"detail":stage.detail,"priority":stage.priority,
            "sources":source_ids,"manual_sources":manual_sources,"access":access,"coverage":coverage,
            "gaps":gaps,"verified":evidence,"can_import":repair_document::supports_stage(&stage.id),
            "can_fetch":ingest::can_fetch(stage,scope,registry,true)})
    }).collect()
}

async fn add_vehicle(
    State(s): State<Shared>,
    headers: HeaderMap,
    Json(mut vehicle): Json<catalog::RegisteredVehicle>,
) -> WebResult<Response> {
    let actor = write_access(&s, &headers, "operator").await?;
    vehicle.scope.id = Uuid::new_v4().simple().to_string();
    if !vehicle.valid() {
        return Err(Error::bad(
            "Enter a valid vehicle scope, confirmed variant codes and build date.",
        ));
    }
    let mut db = s.db.lock().await;
    let tx = db.transaction().await?;
    let value = serde_json::to_value(&vehicle).map_err(Error::data)?;
    let fitment = vehicle
        .repair_variant
        .as_ref()
        .map(|_| vehicle.fitment_key());
    if fitment.is_none()
        && tx
            .query_opt(
                "SELECT id FROM vehicles WHERE scope-'id'=$1::jsonb-'id'",
                &[&value],
            )
            .await?
            .is_some()
    {
        return Err(Error::conflict("That vehicle scope is already registered."));
    }
    if tx.execute(
        "INSERT INTO vehicles (id,scope,repair_fitment_key) VALUES ($1,$2,$3) ON CONFLICT (repair_fitment_key) DO NOTHING",
        &[&vehicle.scope.id, &value, &fitment],
    ).await? == 0 {
        let registered: String = tx.query_one(
            "SELECT id FROM vehicles WHERE repair_fitment_key=$1", &[&fitment],
        ).await?.get(0);
        return Ok((StatusCode::CONFLICT, Json(json!({
            "error":"This exact vehicle is already registered. Open its record to continue.",
            "vehicle":registered,
        }))).into_response());
    }
    audit(&tx, &actor.subject, "add_vehicle", &vehicle.scope.id).await?;
    tx.commit().await?;
    Ok(Json(json!({"id":vehicle.scope.id})).into_response())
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
    source.procedure_file = false;
    source.procedure_api = false;
    source.procedure_connector = None;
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
    procedure_file: Option<bool>,
    procedure_api: Option<bool>,
    #[serde(default)]
    approve_repair_api_connector: bool,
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
    lock_nowait(
        &tx,
        "SELECT 1 FROM sources WHERE id=$1 FOR NO KEY UPDATE NOWAIT",
        &[&id],
    )
    .await?;
    let (mut source, revision) = catalog::source(&tx, &id).await?;
    let already_granted = source.procedure_api;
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
    let active = source.status == "active";
    source.procedure_file = active
        && change
            .procedure_file
            .unwrap_or(source.procedure_file && source.retain_derived);
    source.procedure_api = active
        && change
            .procedure_api
            .unwrap_or(source.procedure_api && source.retain_derived);
    source.procedure_connector = if !source.procedure_api {
        None
    } else if !already_granted || change.approve_repair_api_connector {
        Some(
            source_api::repair_connector_key(&s, &id, &source).ok_or_else(|| {
                Error::bad("Install a canonical repair API connector before approving API imports.")
            })?,
        )
    } else {
        source.procedure_connector
    };
    source.check()?;
    if tx.execute(
        "UPDATE sources SET details=$2,revision=revision+1,updated_at=now() WHERE id=$1 AND revision=$3",
        &[&id, &serde_json::to_value(source).map_err(Error::data)?, &revision],
    ).await? != 1 {
        return Err(Error::conflict("Source permissions changed. Reload the source."));
    }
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
    let mut db = s.db.lock().await;
    let tx = db.transaction().await?;
    let (source, _) = catalog::lock_source(&tx, &id).await?;
    if source.status != "active"
        || !source.retain_raw
        || !matches!(source.mode.as_str(), "Import" | "Manual entry")
    {
        return Err(Error::forbidden(
            "This source does not permit storing original files.",
        ));
    }
    let hash = storage::archive_raw(&s, &tx, &actor.subject, &id, bytes).await?;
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
        "UPDATE stage_jobs SET status='canceled',lease=NULL,result=NULL WHERE run_id=$1 AND stage=$2
         AND status IN ('queued','running','review','failed') AND coalesce(result->>'duplicate','false')<>'true'").await
}
async fn retry(
    State(s): State<Shared>,
    headers: HeaderMap,
    Path((id, stage)): Path<(String, String)>,
) -> WebResult<StatusCode> {
    update_job(
        s,
        headers,
        id,
        stage,
        "retry_stage",
        "UPDATE stage_jobs j SET status='queued',lease=NULL,result=NULL,leased_at=NULL
         WHERE j.run_id=$1 AND j.stage=$2 AND j.status IN ('failed','canceled')
         AND (input->>'source_id'<>'vpic' OR length(input->>'vin')=17)
         AND coalesce(j.result->>'duplicate','false') <> 'true'
         AND coalesce(j.result->>'original_required','false') <> 'true'
         AND NOT EXISTS (SELECT 1 FROM releases WHERE run_id=$1)",
    )
    .await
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
        lock_nowait(
            &tx,
            "SELECT 1 FROM runs WHERE id=$1 FOR UPDATE NOWAIT",
            &[&id],
        )
        .await?;
    }
    lock_nowait(
        &tx,
        "SELECT 1 FROM stage_jobs WHERE run_id=$1 AND stage=$2 FOR UPDATE NOWAIT",
        &[&id, &stage],
    )
    .await?;
    if kind == "retry_stage" && let Some(row) = tx.query_opt(
            "SELECT input->>'source_id',input->'source_revision',input#>'{repair_import,delivery}'
             FROM stage_jobs WHERE run_id=$1 AND stage=$2 AND status IN ('failed','canceled')
             AND input ? 'repair_import' FOR UPDATE",
            &[&id,&stage],
        ).await? {
            let source_id: String = row.get(0);
            let expected: Value = row.get(1);
            let delivery = Delivery::deserialize(&row.get::<_, Value>(2)).map_err(Error::data)?;
            let (source, revision) = catalog::lock_source(&tx, &source_id).await?;
            if expected != revision || !repair_import::route_open(&s, &source_id, &source, delivery) {
                return Err(Error::conflict("Check the source's repair delivery approval and configuration, then start a new import."));
            }
    }
    if tx.execute(sql, &[&id, &stage]).await? != 1 {
        return Err(Error::conflict(
            "The stage has moved. Refresh its current status.",
        ));
    }
    if kind == "cancel_stage" && repair_document::supports_stage(&stage) {
        tx.execute(
            "DELETE FROM repair_import_candidates WHERE run_id=$1",
            &[&id],
        )
        .await?;
    }
    audit(&tx, &actor.subject, kind, &format!("{id}/{stage}")).await?;
    tx.commit().await?;
    Ok(StatusCode::NO_CONTENT)
}
async fn lock_nowait(
    db: &impl GenericClient,
    statement: &str,
    params: &[&(dyn tokio_postgres::types::ToSql + Sync)],
) -> WebResult<()> {
    db.query_opt(statement, params).await.map_err(lock_error)?;
    Ok(())
}

fn lock_error(error: tokio_postgres::Error) -> Error {
    if error.code() == Some(&tokio_postgres::error::SqlState::LOCK_NOT_AVAILABLE) {
        Error::conflict("A request is using this source or stage. Try again in a moment.")
    } else {
        error.into()
    }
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
    let row=tx.query_opt("SELECT result,input FROM stage_jobs WHERE run_id=$1 AND stage=$2 AND status='review' FOR UPDATE NOWAIT",&[&id,&stage]).await.map_err(lock_error)?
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
        .query_opt(
            "SELECT vehicle_id FROM runs WHERE id=$1 FOR UPDATE NOWAIT",
            &[&id],
        )
        .await
        .map_err(lock_error)?
        .ok_or_else(|| Error::not_found("Run not found"))?;
    let vehicle: String = run.get(0);
    tx.query_one(
        "SELECT id FROM vehicles WHERE id=$1 FOR UPDATE NOWAIT",
        &[&vehicle],
    )
    .await
    .map_err(lock_error)?;
    if let Some(row) = tx
        .query_opt("SELECT seq FROM releases WHERE run_id=$1", &[&id])
        .await?
    {
        return Ok(Json(json!({"release":row.get::<_,i64>(0)})));
    }
    let jobs = tx
        .query(
            "SELECT stage,status,result,input ? 'repair_import' FROM stage_jobs WHERE run_id=$1 FOR UPDATE NOWAIT",
            &[&id],
        )
        .await
        .map_err(lock_error)?;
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
            all.retain(|old| !repair_import::same_record(old, record));
            all.push(record.clone());
        }
        // Import diagnostics include unapproved provider evidence. Keep the
        // existing public stage coverage separate from those staff diagnostics.
        if !row.get::<_, bool>(3) {
            coverage.insert(stage, result["gaps"].clone());
        } else if accepted.is_empty() {
            tx.execute(
                "DELETE FROM repair_import_candidates WHERE run_id=$1",
                &[&id],
            )
            .await?;
        }
    }
    if !any_reviewed {
        return Err(Error::conflict("A release needs a reviewed stage."));
    }
    let snapshot = json!({"records":all,"coverage":coverage});
    let row=tx.query_one("INSERT INTO releases (vehicle_id,run_id,actor,snapshot) VALUES ($1,$2,$3,$4) RETURNING seq",&[&vehicle,&id,&actor.subject,&snapshot]).await?;
    tx.execute(
        "UPDATE stage_jobs SET status='published',input=input #- '{repair_import,normalized}' #- '{repair_import,projected}' WHERE run_id=$1 AND status='review'",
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
                    ["title", "text", "operation"]
                        .iter()
                        .filter_map(|key| r[key].as_str())
                        .chain(
                            r["steps"]
                                .as_array()
                                .into_iter()
                                .flatten()
                                .filter_map(Value::as_str),
                        )
                        .chain(document_search_fields(&r["document"]))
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

fn document_search_fields(document: &Value) -> impl Iterator<Item = &str> {
    const SEARCH_FIELDS: &[(&str, &[&str])] = &[
        ("sections", &["title", "text"]),
        ("pins", &["connector", "terminal", "function", "wire_color"]),
        (
            "diagnostic_tests",
            &["instruction", "conditions", "expected_result"],
        ),
        ("tightening", &["fastener", "location", "application"]),
        ("assets", &["title"]),
    ];
    document["kind"]
        .as_str()
        .into_iter()
        .chain(SEARCH_FIELDS.iter().flat_map(|(name, fields)| {
            document[*name]
                .as_array()
                .into_iter()
                .flatten()
                .flat_map(move |entry| fields.iter().filter_map(|field| entry[*field].as_str()))
        }))
}

async fn staff_asset(
    State(s): State<Shared>,
    headers: HeaderMap,
    Path((vehicle, run, index)): Path<(String, String, usize)>,
) -> WebResult<Response> {
    auth::staff(&s, &headers).await?;
    document_asset(&s, &vehicle, &run, index, true).await
}

async fn consumer_asset(
    State(s): State<Shared>,
    headers: HeaderMap,
    Path((vehicle, run, index)): Path<(String, String, usize)>,
) -> WebResult<Response> {
    consumer_access(&s, &headers)?;
    document_asset(&s, &vehicle, &run, index, false).await
}

async fn asset_grant(
    s: &Shared,
    vehicle: &str,
    run: &str,
    index: usize,
    staff: bool,
) -> WebResult<(String, String)> {
    let missing = || Error::not_found("The requested repair file is unavailable.");
    let db = s.db.lock().await;
    let row = db
        .query_opt(
            "SELECT j.status,j.result,s.id,s.details,s.revision
         FROM stage_jobs j JOIN sources s ON s.id=j.input->>'source_id'
         WHERE j.run_id=$1 AND j.vehicle_id=$2 AND j.input ? 'repair_import'",
            &[&run, &vehicle],
        )
        .await?
        .ok_or_else(missing)?;
    let status: String = row.get(0);
    let result: Option<Value> = row.get(1);
    let source_id: String = row.get(2);
    let source: catalog::Source = serde_json::from_value(row.get(3)).map_err(Error::data)?;
    let revision: i32 = row.get(4);
    let result = result.ok_or_else(missing)?;
    if !source.retain_raw || !source.permits_record() {
        return Err(missing());
    }
    let visible = if staff && status == "review" {
        result["records"].clone()
    } else if status == "published" && source.publish {
        db.query_opt(
            "SELECT snapshot->'records' FROM releases WHERE vehicle_id=$1 ORDER BY seq DESC LIMIT 1",
            &[&vehicle],
        ).await?.ok_or_else(missing)?.get(0)
    } else {
        return Err(missing());
    };
    if !visible.as_array().into_iter().flatten().any(|record| {
        record["document_run"] == run
            && record["source_id"] == source_id
            && record["source_revision"] == revision
            && record["document"]["assets"][index]["download"].is_string()
    }) {
        return Err(missing());
    }
    let hash = result["repair"]["asset_archive"]
        .as_str()
        .ok_or_else(missing)?;
    Ok((source_id, hash.into()))
}

async fn document_asset(
    s: &Shared,
    vehicle: &str,
    run: &str,
    index: usize,
    staff: bool,
) -> WebResult<Response> {
    let (source, hash) = asset_grant(s, vehicle, run, index, staff).await?;
    let (bucket, object, generation) = {
        let db = s.db.lock().await;
        repair_import::raw_location(s, &*db, &source, &hash).await?
    };
    let object = storage::get(s, &bucket, &object, &generation).await?;
    let bytes = storage::read_bounded(object, MAX_DOCUMENT_JSON_BYTES).await?;
    if auth::hash(&bytes) != hash {
        return Err(Error::provider_result());
    }
    let document = Document::decode(&bytes).map_err(|_| Error::provider_result())?;
    let asset = document
        .assets
        .get(index)
        .ok_or_else(Error::provider_result)?;
    let bytes = asset.decode().ok_or_else(Error::provider_result)?;
    if asset_grant(s, vehicle, run, index, staff).await? != (source, hash) {
        return Err(Error::not_found(
            "The requested repair file is unavailable.",
        ));
    }
    Ok((
        [
            (
                header::CONTENT_TYPE,
                asset.media_type.content_type().to_owned(),
            ),
            (
                header::CONTENT_DISPOSITION,
                format!(
                    "attachment; filename=\"repair-document.{}\"",
                    asset.media_type.extension()
                ),
            ),
            (header::CACHE_CONTROL, "private, no-store".into()),
            (header::X_CONTENT_TYPE_OPTIONS, "nosniff".into()),
        ],
        bytes,
    )
        .into_response())
}
