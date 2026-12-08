//! Consented owner-scoped problem reports; raw evidence and user claims stay distinct.
use super::*;
use axum::extract::{Extension, Path};
use rusqlite::{Connection, OptionalExtension, params};
use serde_json::{Value, json};
use std::{os::unix::fs::PermissionsExt, path::Path as FsPath};

const REPORT_LIMIT: usize = 320 * 1024;
const LIMITS: &str = "A report and its outcomes are owner-supplied evidence for one retained capture only. Live connection, engine/controller identity and reported outcome remain unverified claims. Simulator evidence never establishes physical compatibility. No model-wide, engine-wide or healthy-vehicle claim follows. Outcomes append evidence; they do not modify source definitions or raw captures.";

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
pub(super) struct Claims {
    evidence_origin: String,
    operation: String,
    symptom: String,
    expected: String,
    observed_behavior: String,
    engine: String,
    transmission: String,
    controller: String,
}
#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
pub(super) struct Report {
    schema_version: u8,
    id: String,
    created_at: String,
    claims: Claims,
    reporter_version: phone_diagnostics::Provenance,
    capture: Value,
}
#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
pub(super) struct Outcome {
    schema_version: u8,
    id: String,
    created_at: String,
    result: String,
    note: String,
}
fn unavailable() -> ApiError {
    ApiError::new(
        StatusCode::SERVICE_UNAVAILABLE,
        "problem_report_unavailable",
        "Could not read or save the report. Your local report is retained; try again",
    )
}
fn conflict() -> ApiError {
    ApiError::new(
        StatusCode::CONFLICT,
        "problem_report_conflict",
        "This report or outcome ID already has different content. Keep the saved original and create a new report",
    )
}
fn uuid(id: &str) -> bool {
    Uuid::parse_str(id).is_ok_and(|v| v.to_string() == id)
}
fn text(s: &str, max: usize, required: bool) -> bool {
    (!required || !s.trim().is_empty())
        && s.len() <= max
        && !s.chars().any(|c| c.is_control() && c != '\n' && c != '\t')
}
fn timestamp(s: &str) -> bool {
    s.len() <= 40 && chrono::DateTime::parse_from_rfc3339(s).is_ok()
}
fn hash(bytes: &[u8]) -> String {
    format!("{:x}", Sha256::digest(bytes))
}
pub(super) fn decoder_version() -> Value {
    let mut digest = Sha256::new();
    for bytes in [
        include_bytes!("phone_analysis.rs").as_slice(),
        include_bytes!("elm_capture.rs").as_slice(),
        include_bytes!("core_readings.rs").as_slice(),
        include_bytes!("freeze_frame.rs").as_slice(),
        include_bytes!("faults_readiness.rs").as_slice(),
        include_bytes!("standard_identity.rs").as_slice(),
    ] {
        digest.update((bytes.len() as u64).to_be_bytes());
        digest.update(bytes);
    }
    json!({"id":"native_standard_core_v1", "implementation_sha256":format!("{:x}",digest.finalize()),
        "source_review_sha256":hash(include_bytes!("../../diagnostics/standard-core-reviews.json")),
        "freeze_frame_review_sha256":hash(include_bytes!("../../diagnostics/emission-fault-reviews.json")),
        "readiness_review_sha256":hash(include_bytes!("../../diagnostics/readiness-reviews.json")),
        "meaning":"Exact compiled analysis implementation and bundled source reviews; interpretation is established only by a saved derived review, not by a problem report submission"})
}
pub(super) fn open(root: &FsPath) -> Result<Connection, ApiError> {
    std::fs::create_dir_all(root).map_err(|_| unavailable())?;
    if !std::fs::symlink_metadata(root).is_ok_and(|m| m.is_dir() && !m.file_type().is_symlink()) {
        return Err(unavailable());
    }
    std::fs::set_permissions(root, std::fs::Permissions::from_mode(0o700))
        .map_err(|_| unavailable())?;
    let path = root.join("problem-reports.sqlite3");
    if std::fs::symlink_metadata(&path).is_ok_and(|m| m.file_type().is_symlink()) {
        return Err(unavailable());
    }
    let db = Connection::open(&path).map_err(|_| unavailable())?;
    std::fs::set_permissions(path, std::fs::Permissions::from_mode(0o600))
        .map_err(|_| unavailable())?;
    db.busy_timeout(Duration::from_secs(2))
        .map_err(|_| unavailable())?;
    db.execute_batch("CREATE TABLE IF NOT EXISTS problem_reports(owner TEXT NOT NULL,id TEXT NOT NULL,request_hash TEXT NOT NULL,digest TEXT NOT NULL,document TEXT NOT NULL,PRIMARY KEY(owner,id));
        CREATE TABLE IF NOT EXISTS obd_revision_outcomes(owner TEXT NOT NULL,revision_id TEXT NOT NULL,id TEXT NOT NULL,digest TEXT NOT NULL,document TEXT NOT NULL,PRIMARY KEY(owner,revision_id,id));
        CREATE TABLE IF NOT EXISTS obd_revisions(owner TEXT NOT NULL,id TEXT NOT NULL,capture_id TEXT NOT NULL,request_hash TEXT NOT NULL,digest TEXT NOT NULL,document TEXT NOT NULL,PRIMARY KEY(owner,id));
        CREATE INDEX IF NOT EXISTS obd_revisions_capture ON obd_revisions(owner,capture_id);
        CREATE TABLE IF NOT EXISTS problem_outcomes(owner TEXT NOT NULL,report_id TEXT NOT NULL,id TEXT NOT NULL,digest TEXT NOT NULL,document TEXT NOT NULL,PRIMARY KEY(owner,report_id,id));").map_err(|_| unavailable())?;
    Ok(db)
}
pub(super) fn read_db(root: &FsPath) -> Result<Connection, ApiError> {
    let path = root.join("problem-reports.sqlite3");
    if !std::fs::symlink_metadata(root).is_ok_and(|m| m.is_dir() && !m.file_type().is_symlink())
        || !std::fs::symlink_metadata(&path)
            .is_ok_and(|m| m.is_file() && !m.file_type().is_symlink())
    {
        return Err(unavailable());
    }
    let db = Connection::open_with_flags(path, rusqlite::OpenFlags::SQLITE_OPEN_READ_ONLY)
        .map_err(|_| unavailable())?;
    db.busy_timeout(Duration::from_secs(2))
        .map_err(|_| unavailable())?;
    Ok(db)
}
pub(super) fn checked(raw: String, digest: String, max: usize) -> Result<Value, ApiError> {
    if raw.len() > max || hash(raw.as_bytes()) != digest {
        return Err(unavailable());
    }
    serde_json::from_str(&raw).map_err(|_| unavailable())
}
fn document(db: &Connection, owner: &str, id: &str) -> Result<Option<Value>, ApiError> {
    let row: Option<(String, String)> = db
        .query_row(
            "SELECT document,digest FROM problem_reports WHERE owner=?1 AND id=?2",
            params![owner, id],
            |r| Ok((r.get(0)?, r.get(1)?)),
        )
        .optional()
        .map_err(|_| unavailable())?;
    row.map(|(raw, digest)| checked(raw, digest, REPORT_LIMIT))
        .transpose()
}
fn outcomes(db: &Connection, owner: &str, id: &str) -> Result<Vec<Value>, ApiError> {
    let mut stmt=db.prepare("SELECT document,digest FROM problem_outcomes WHERE owner=?1 AND report_id=?2 ORDER BY rowid LIMIT 100").map_err(|_| unavailable())?;
    let rows = stmt
        .query_map(params![owner, id], |r| {
            Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?))
        })
        .map_err(|_| unavailable())?;
    rows.map(|r| {
        let (raw, digest) = r.map_err(|_| unavailable())?;
        checked(raw, digest, 2048)
    })
    .collect()
}
fn applicability(doc: &Value, outcomes: &[Value]) -> Value {
    json!({"scope":{"report_id":doc["id"],"capture_id":doc["capture_id"],"vehicle_claim":doc["vehicle_claim"],
        "protocol_claim":doc["acquisition_claim"]["protocol"],"ecu_claim":doc["acquisition_claim"]["ecu"],
        "operation_claim":doc["user_claims"]["operation"],"configuration_claim":{"engine":doc["user_claims"]["engine"],"transmission":doc["user_claims"]["transmission"],"controller":doc["user_claims"]["controller"]},"capture_provenance":doc["capture_provenance"],"submission_decoder":doc["submission_decoder"]},
        "status": if outcomes.is_empty() {"awaiting_user_outcome"} else {"user_outcome_recorded_unverified"},
        "latest_outcome":outcomes.last(),"outcome_count":outcomes.len(),"physical_validation":false,"vehicle_binding":"not_established", "limits":LIMITS})
}
fn summary(doc: &Value, outcomes: &[Value]) -> Value {
    json!({"id":doc["id"],"created_at":doc["created_at"],"capture_id":doc["capture_id"],"vehicle_claim":doc["vehicle_claim"],
        "evidence_origin_claim":doc["user_claims"]["evidence_origin"],"operation_claim":doc["user_claims"]["operation"],
        "event_count":doc["event_count"],"setup_event_count":doc["setup_event_count"],"interrupted_claim":doc["acquisition_claim"]["interrupted"],
        "latest_outcome_result":outcomes.last().map(|v|v["user_claim"]["result"].clone()),"outcome_count":outcomes.len(),"physical_validation":false})
}
fn detail(
    root: &FsPath,
    db: &Connection,
    owner: &str,
    id: &str,
) -> Result<Option<Value>, ApiError> {
    let Some(doc) = document(db, owner, id)? else {
        return Ok(None);
    };
    let raw = phone_diagnostics::inspect(
        root,
        owner,
        doc["capture_id"].as_str().ok_or_else(unavailable)?,
    )?
    .ok_or_else(unavailable)?;
    let outcomes = outcomes(db, owner, id)?;
    Ok(Some(
        json!({"report":doc,"raw_evidence":raw,"outcomes":outcomes,"applicability":applicability(&doc,&outcomes),"limits":LIMITS}),
    ))
}
fn retain(
    root: &FsPath,
    owner: &str,
    store: &store::Store,
    report: Report,
) -> Result<Value, ApiError> {
    if report.schema_version != 1
        || !uuid(&report.id)
        || !timestamp(&report.created_at)
        || !["live_user_connection", "simulator", "unknown"]
            .contains(&report.claims.evidence_origin.as_str())
        || !["discovery", "core_readings"].contains(&report.claims.operation.as_str())
        || !text(&report.claims.symptom, 2048, true)
        || !text(&report.claims.expected, 1024, false)
        || !text(&report.claims.observed_behavior, 2048, false)
        || ![
            &report.claims.engine,
            &report.claims.transmission,
            &report.claims.controller,
        ]
        .iter()
        .all(|s| text(s, 128, false))
    {
        return Err(ApiError::invalid());
    }
    let request = serde_json::to_vec(&report).map_err(|_| ApiError::invalid())?;
    if request.len() > REPORT_LIMIT {
        return Err(ApiError::invalid());
    }
    // Validate reporter fingerprints using the same capture validator, without changing capture-time provenance.
    phone_diagnostics::validate_value(&report.capture)?;
    let mut reporter_capture = report.capture.clone();
    reporter_capture["provenance"] = json!(report.reporter_version);
    phone_diagnostics::validate_value(&reporter_capture)?;
    let mut db = open(root)?;
    let request_hash = hash(&request);
    let tx = db
        .transaction_with_behavior(rusqlite::TransactionBehavior::Immediate)
        .map_err(|_| unavailable())?;
    let previous: Option<String> = tx
        .query_row(
            "SELECT request_hash FROM problem_reports WHERE owner=?1 AND id=?2",
            params![owner, report.id],
            |r| r.get(0),
        )
        .optional()
        .map_err(|_| unavailable())?;
    if let Some(previous) = previous {
        if previous != request_hash {
            return Err(conflict());
        }
        let doc = document(&tx, owner, &report.id)?.ok_or_else(unavailable)?;
        phone_diagnostics::inspect(
            root,
            owner,
            doc["capture_id"].as_str().ok_or_else(unavailable)?,
        )?
        .ok_or_else(unavailable)?;
        return Ok(summary(&doc, &outcomes(&tx, owner, &report.id)?));
    }
    let capture = phone_diagnostics::retain_checked(root, owner, store, report.capture.clone())?;
    let doc = json!({"schema_version":1,"id":report.id,"created_at":report.created_at,"user_claims":report.claims,
        "reporter_version_claim":report.reporter_version,"capture_id":capture["capture_id"],"vehicle_claim":report.capture["vehicle"],
        "adapter_claim":report.capture["adapter"],"adapter_capability_evidence":{"profile_description_claim":report.capture["adapter"],"reported_protocols":report.capture["events"].as_array().unwrap().iter().filter_map(|e|e["protocol"].as_u64()).collect::<std::collections::BTreeSet<_>>(),"verified_capabilities":null,"limits":"Adapter descriptions/protocol replies are supplied observations, not proof of hardware or vehicle compatibility"},"acquisition_claim":json!({"protocol":report.capture["acquisition"]["protocol"],"ecu":report.capture["acquisition"]["ecu"],"interrupted":report.capture["acquisition"]["interrupted"]}),
        "event_count":report.capture["events"].as_array().map(Vec::len),"setup_event_count":report.capture["acquisition"]["setup_events"].as_array().map_or(0,Vec::len),
        "capture_provenance":report.capture.get("provenance"),"capture_provenance_status":if report.capture.get("provenance").is_some_and(|v| !v.is_null()){"recorded_at_capture_unverified_claim"}else{"unrecorded_legacy_capture"},
        "submission_decoder":decoder_version(),"raw_evidence_status":"immutable_unparsed_owner_supplied", "limits":LIMITS});
    let raw = doc.to_string();
    tx.execute(
        "INSERT INTO problem_reports VALUES(?1,?2,?3,?4,?5)",
        params![owner, report.id, request_hash, hash(raw.as_bytes()), raw],
    )
    .map_err(|_| unavailable())?;
    tx.commit().map_err(|_| unavailable())?;
    Ok(summary(&doc, &[]))
}
fn append(root: &FsPath, owner: &str, id: &str, outcome: Outcome) -> Result<Value, ApiError> {
    if outcome.schema_version != 1
        || !uuid(id)
        || !uuid(&outcome.id)
        || !timestamp(&outcome.created_at)
        || !["worked", "failed", "inconclusive", "correction"].contains(&outcome.result.as_str())
        || !text(&outcome.note, 512, false)
    {
        return Err(ApiError::invalid());
    }
    let mut db = open(root)?;
    let tx = db
        .transaction_with_behavior(rusqlite::TransactionBehavior::Immediate)
        .map_err(|_| unavailable())?;
    let doc = document(&tx, owner, id)?.ok_or_else(|| {
        ApiError::new(
            StatusCode::NOT_FOUND,
            "problem_report_not_found",
            "Report not found in your account",
        )
    })?;
    phone_diagnostics::inspect(
        root,
        owner,
        doc["capture_id"].as_str().ok_or_else(unavailable)?,
    )?
    .ok_or_else(unavailable)?;
    let raw=json!({"schema_version":1,"user_claim":outcome,"trusted_outcome":false,"scope":"one_report_and_exact_capture_only"}).to_string();
    let old:Option<(String,String)>=tx.query_row("SELECT document,digest FROM problem_outcomes WHERE owner=?1 AND report_id=?2 AND id=?3",params![owner,id,outcome.id],|r|Ok((r.get(0)?,r.get(1)?))).optional().map_err(|_| unavailable())?;
    if let Some((old, digest)) = old {
        checked(old.clone(), digest, 2048)?;
        if old != raw {
            return Err(conflict());
        }
    } else {
        let count: u32 = tx
            .query_row(
                "SELECT COUNT(*) FROM problem_outcomes WHERE owner=?1 AND report_id=?2",
                params![owner, id],
                |r| r.get(0),
            )
            .map_err(|_| unavailable())?;
        if count >= 100 {
            return Err(ApiError::invalid());
        }
        tx.execute(
            "INSERT INTO problem_outcomes VALUES(?1,?2,?3,?4,?5)",
            params![owner, id, outcome.id, hash(raw.as_bytes()), raw],
        )
        .map_err(|_| unavailable())?;
    }
    let result = applicability(&doc, &outcomes(&tx, owner, id)?);
    tx.commit().map_err(|_| unavailable())?;
    Ok(result)
}
fn list(root: &FsPath, owner: &str, dataset: &str, year: &str) -> Result<Value, ApiError> {
    if !root.join("problem-reports.sqlite3").exists() {
        return Ok(json!({"results":[],"limits":LIMITS}));
    }
    let db = read_db(root)?;
    let mut stmt=db.prepare("SELECT document,digest FROM problem_reports WHERE owner=?1 AND (?2='' OR json_extract(document,'$.vehicle_claim.dataset')=?2) AND (?3='' OR json_extract(document,'$.vehicle_claim.year')=CAST(?3 AS INTEGER)) ORDER BY rowid DESC LIMIT 10").map_err(|_| unavailable())?;
    let rows = stmt
        .query_map(params![owner, dataset, year], |r| {
            Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?))
        })
        .map_err(|_| unavailable())?;
    let mut results = vec![];
    for row in rows {
        let (raw, digest) = row.map_err(|_| unavailable())?;
        let doc = checked(raw, digest, REPORT_LIMIT)?;
        results.push(summary(
            &doc,
            &outcomes(&db, owner, doc["id"].as_str().ok_or_else(unavailable)?)?,
        ));
    }
    Ok(
        json!({"available":true,"operation":"problem_reports","results":results,"limits":LIMITS,"live_vehicle_connection":false}),
    )
}
/// Shared exports contain no raw replies, free text, timestamps, owner/car/report IDs, hashes, model labels or adapter identifiers.
fn shared(detail: &Value) -> Value {
    let doc = &detail["report"];
    json!({"schema_version":1,"kind":"redacted_problem_report","event_count":doc["event_count"],"setup_event_count":doc["setup_event_count"],
        "operation":doc["user_claims"]["operation"],"evidence_origin_claim":doc["user_claims"]["evidence_origin"],
        "interrupted_claim":doc["acquisition_claim"]["interrupted"],"outcome_results":detail["outcomes"].as_array().unwrap().iter().map(|v|v["user_claim"]["result"].clone()).collect::<Vec<_>>(),
        "scope":"one_unverified_capture_only","physical_validation":false,"redaction":"All identifying/free-text/raw fields omitted by allowlist. Private original remains owner-scoped.","limits":LIMITS})
}
pub(super) fn query(root: &FsPath, owner: &str, args: &Value) -> Result<Value, ApiError> {
    let query = args["query"].as_str().ok_or_else(ApiError::invalid)?;
    let dataset = args["dataset"].as_str().ok_or_else(ApiError::invalid)?;
    let year = args["year"].as_str().ok_or_else(ApiError::invalid)?;
    if query.is_empty() {
        return list(root, owner, dataset, year);
    }
    if !uuid(query) {
        return Err(ApiError::invalid());
    }
    if !root.join("problem-reports.sqlite3").exists() {
        return Ok(json!({"available":true,"results":[]}));
    }
    let db = read_db(root)?;
    let item = detail(root, &db, owner, query)?;
    let results: Vec<_> = item
        .into_iter()
        .filter(|v| {
            (dataset.is_empty() || v["report"]["vehicle_claim"]["dataset"] == dataset)
                && (year.is_empty()
                    || v["report"]["vehicle_claim"]["year"].as_u64() == year.parse::<u64>().ok())
        })
        .collect();
    Ok(
        json!({"available":true,"operation":"problem_reports","results":results,"live_vehicle_connection":false,"limits":LIMITS}),
    )
}
pub(super) async fn submit(
    State(s): State<AppState>,
    Extension(owner): Extension<conversation::Identity>,
    Json(report): Json<Report>,
) -> Result<Json<Value>, ApiError> {
    tokio::task::spawn_blocking(move || {
        retain(
            &s.config.diagnostics_data_root(),
            &owner.0,
            &s.store,
            report,
        )
    })
    .await
    .map_err(|_| unavailable())?
    .map(Json)
}
pub(super) async fn index(
    State(s): State<AppState>,
    Extension(owner): Extension<conversation::Identity>,
) -> Result<Json<Value>, ApiError> {
    tokio::task::spawn_blocking(move || list(&s.config.diagnostics_data_root(), &owner.0, "", ""))
        .await
        .map_err(|_| unavailable())?
        .map(Json)
}
pub(super) async fn inspect(
    State(s): State<AppState>,
    Extension(owner): Extension<conversation::Identity>,
    Path(id): Path<String>,
) -> Result<Json<Value>, ApiError> {
    tokio::task::spawn_blocking(move || {
        if !uuid(&id) {
            return Err(ApiError::invalid());
        }
        let root = s.config.diagnostics_data_root();
        let db = read_db(&root)?;
        detail(&root, &db, &owner.0, &id)?.ok_or_else(|| {
            ApiError::new(
                StatusCode::NOT_FOUND,
                "problem_report_not_found",
                "Report not found in your account",
            )
        })
    })
    .await
    .map_err(|_| unavailable())?
    .map(Json)
}
pub(super) async fn record_outcome(
    State(s): State<AppState>,
    Extension(owner): Extension<conversation::Identity>,
    Path(id): Path<String>,
    Json(outcome): Json<Outcome>,
) -> Result<Json<Value>, ApiError> {
    tokio::task::spawn_blocking(move || {
        append(&s.config.diagnostics_data_root(), &owner.0, &id, outcome)
    })
    .await
    .map_err(|_| unavailable())?
    .map(Json)
}
pub(super) async fn export(
    State(s): State<AppState>,
    Extension(owner): Extension<conversation::Identity>,
    Path(id): Path<String>,
) -> Result<Json<Value>, ApiError> {
    tokio::task::spawn_blocking(move || {
        if !uuid(&id) {
            return Err(ApiError::invalid());
        }
        let root = s.config.diagnostics_data_root();
        let db = read_db(&root)?;
        let v = detail(&root, &db, &owner.0, &id)?.ok_or_else(|| {
            ApiError::new(
                StatusCode::NOT_FOUND,
                "problem_report_not_found",
                "Report not found in your account",
            )
        })?;
        Ok(Json(shared(&v)))
    })
    .await
    .map_err(|_| unavailable())?
}

#[cfg(test)]
mod tests {
    use super::*;
    fn payload() -> Value {
        json!({"schema_version":1,"id":Uuid::new_v4().to_string(),"created_at":"2026-12-08T12:00:00Z",
            "claims":{"evidence_origin":"live_user_connection","operation":"core_readings","symptom":"VIN 1M8GDM9AXKP042788 failed","expected":"RPM","observed_behavior":"no data","engine":"engine-secret","transmission":"transmission-secret","controller":"controller-secret"},
            "reporter_version":{"app_version":"0.9.0","reader_sha256":"a".repeat(64),"source_review_sha256":"b".repeat(64)},
            "capture":{"schema_version":1,"origin":"local_reader_unverified","vehicle":{"reference":"car-secret","dataset":"Ford-F-150","year":2000},"adapter":"USB serial-secret","events":[{"observed_at":"2026-12-08T12:00:00Z","protocol":6,"request":"010C","text":"NO DATA\r"}]}})
    }
    fn outcome(result: &str) -> Outcome {
        serde_json::from_value(json!({"schema_version":1,"id":Uuid::new_v4().to_string(),"created_at":"2026-12-08T12:10:00Z","result":result,"note":"VIN 1M8GDM9AXKP042788 repaired"})).unwrap()
    }
    fn setup() -> (tempfile::TempDir, store::Store) {
        let dir = tempfile::tempdir().unwrap();
        let store = store::Store::open(&dir.path().join("users.sqlite3"), &[0; 32]).unwrap();
        (dir, store)
    }
    #[test]
    fn reports_retry_exactly_keep_legacy_versions_and_enforce_owner_hash_and_scope() {
        let (dir, store) = setup();
        let root = dir.path().join("private");
        let body = payload();
        let id = body["id"].as_str().unwrap();
        let first = retain(
            &root,
            "alice",
            &store,
            serde_json::from_value(body.clone()).unwrap(),
        )
        .unwrap();
        assert_eq!(
            retain(
                &root,
                "alice",
                &store,
                serde_json::from_value(body.clone()).unwrap()
            )
            .unwrap(),
            first
        );
        let db = read_db(&root).unwrap();
        assert!(detail(&root, &db, "bob", id).unwrap().is_none());
        let original = detail(&root, &db, "alice", id).unwrap().unwrap();
        assert_eq!(original["raw_evidence"]["raw_integrity_verified"], true);
        assert_eq!(
            original["report"]["capture_provenance_status"],
            "unrecorded_legacy_capture"
        );
        assert_eq!(
            original["report"]["submission_decoder"]["implementation_sha256"]
                .as_str()
                .unwrap()
                .len(),
            64
        );
        let mut changed = body.clone();
        changed["claims"]["symptom"] = json!("changed");
        assert!(
            retain(
                &root,
                "alice",
                &store,
                serde_json::from_value(changed).unwrap()
            )
            .is_err()
        );
        let capture = original["report"]["capture_id"].as_str().unwrap();
        std::fs::write(root.join("captures").join(format!("{capture}.json")), b"{}").unwrap();
        assert!(detail(&root, &db, "alice", id).is_err());
        assert!(
            retain(
                &root,
                "alice",
                &store,
                serde_json::from_value(body).unwrap()
            )
            .is_err()
        );
    }
    #[test]
    fn outcomes_append_idempotently_update_only_exact_scope_and_export_omits_identifiers() {
        let (dir, store) = setup();
        let root = dir.path().join("private");
        let body = payload();
        let id = body["id"].as_str().unwrap().to_owned();
        retain(
            &root,
            "alice",
            &store,
            serde_json::from_value(body).unwrap(),
        )
        .unwrap();
        assert!(append(&root, "bob", &id, outcome("worked")).is_err());
        let first = outcome("failed");
        let first_bytes = serde_json::to_value(&first).unwrap();
        let applied = append(&root, "alice", &id, first).unwrap();
        assert_eq!(applied["scope"]["report_id"], id);
        assert_eq!(applied["physical_validation"], false);
        assert_eq!(
            append(
                &root,
                "alice",
                &id,
                serde_json::from_value(first_bytes.clone()).unwrap()
            )
            .unwrap(),
            applied
        );
        let mut changed = first_bytes;
        changed["result"] = json!("worked");
        assert!(
            append(
                &root,
                "alice",
                &id,
                serde_json::from_value(changed).unwrap()
            )
            .is_err()
        );
        append(&root, "alice", &id, outcome("correction")).unwrap();
        let db = read_db(&root).unwrap();
        let detail = detail(&root, &db, "alice", &id).unwrap().unwrap();
        assert_eq!(detail["outcomes"].as_array().unwrap().len(), 2);
        assert_eq!(
            detail["applicability"]["latest_outcome"]["trusted_outcome"],
            false
        );
        let export = shared(&detail).to_string();
        for secret in [
            "1M8GDM9AXKP042788",
            "car-secret",
            "serial-secret",
            "engine-secret",
            "Ford-F-150",
            "alice",
            id.as_str(),
            detail["report"]["capture_id"].as_str().unwrap(),
        ] {
            assert!(!export.contains(secret), "{secret}");
        }
        assert_eq!(
            shared(&detail)["outcome_results"],
            json!(["failed", "correction"])
        );
        let list = list(&root, "alice", "Ford-F-150", "2000").unwrap();
        assert_eq!(list["results"][0]["outcome_count"], 2);
        assert!(list["results"][0].get("user_claims").is_none());
        let unrelated = payload();
        let unrelated_id = unrelated["id"].as_str().unwrap().to_owned();
        retain(
            &root,
            "alice",
            &store,
            serde_json::from_value(unrelated).unwrap(),
        )
        .unwrap();
        assert_eq!(
            super::detail(&root, &db, "alice", &unrelated_id)
                .unwrap()
                .unwrap()["applicability"]["status"],
            "awaiting_user_outcome"
        );
    }
    #[test]
    fn interrupted_setup_simulator_and_provenance_remain_distinct() {
        let (dir, store) = setup();
        let root = dir.path().join("private");
        let mut body = payload();
        body["claims"]["evidence_origin"] = json!("simulator");
        body["claims"]["operation"] = json!("discovery");
        body["capture"]["events"] = json!([]);
        let review: Value =
            serde_json::from_str(include_str!("../../diagnostics/standard-core-reviews.json"))
                .unwrap();
        body["capture"]["acquisition"] = json!({"protocol":null,"ecu":null,"interrupted":true,"failure":"Adapter detached",
            "setup_events":[{"observed_at":"2026-12-08T12:00:00Z","command":"0100","text":"7E8 06 41","complete":false}],
            "results":review["metrics"].as_array().unwrap().iter().map(|v|json!({"request":v["id"],"status":"not_attempted","event_index":null})).collect::<Vec<_>>()});
        body["capture"]["provenance"] = body["reporter_version"].clone();
        body["reporter_version"]["reader_sha256"] = json!("c".repeat(64));
        let id = body["id"].as_str().unwrap().to_owned();
        retain(
            &root,
            "alice",
            &store,
            serde_json::from_value(body.clone()).unwrap(),
        )
        .unwrap();
        let detail = detail(&root, &read_db(&root).unwrap(), "alice", &id)
            .unwrap()
            .unwrap();
        assert_eq!(
            detail["report"]["capture_provenance"]["reader_sha256"],
            "a".repeat(64)
        );
        assert_eq!(
            detail["report"]["reporter_version_claim"]["reader_sha256"],
            "c".repeat(64)
        );
        assert_eq!(
            detail["report"]["user_claims"]["evidence_origin"],
            "simulator"
        );
        assert_eq!(
            detail["raw_evidence"]["capture"]["acquisition"]["setup_events"][0]["text"],
            "7E8 06 41"
        );
        for bad in [Value::Null, json!([]), json!({"schema_version":99})] {
            body["id"] = json!(Uuid::new_v4().to_string());
            body["capture"] = bad;
            assert!(
                retain(
                    &root,
                    "alice",
                    &store,
                    serde_json::from_value(body.clone()).unwrap()
                )
                .is_err()
            );
        }
    }
    #[test]
    fn explicit_null_capture_provenance_is_unrecorded_like_omitted_legacy_provenance() {
        let (dir, store) = setup();
        let root = dir.path().join("private");
        let mut body = payload();
        body["capture"]["provenance"] = Value::Null;
        let id = body["id"].as_str().unwrap().to_owned();
        retain(
            &root,
            "alice",
            &store,
            serde_json::from_value(body).unwrap(),
        )
        .unwrap();
        let detail = detail(&root, &read_db(&root).unwrap(), "alice", &id)
            .unwrap()
            .unwrap();
        assert_eq!(
            detail["report"]["capture_provenance_status"],
            "unrecorded_legacy_capture"
        );
        assert!(detail["report"]["capture_provenance"].is_null());
        assert!(
            detail["raw_evidence"]["capture"]
                .get("provenance")
                .is_none()
        );
        assert_eq!(
            detail["report"]["reporter_version_claim"]["reader_sha256"],
            "a".repeat(64)
        );
    }
    #[test]
    fn corrupted_documents_outcomes_and_symlinks_fail_closed() {
        let (dir, store) = setup();
        let root = dir.path().join("private");
        let body = payload();
        let id = body["id"].as_str().unwrap().to_owned();
        retain(
            &root,
            "alice",
            &store,
            serde_json::from_value(body).unwrap(),
        )
        .unwrap();
        append(&root, "alice", &id, outcome("worked")).unwrap();
        let db = open(&root).unwrap();
        db.execute("UPDATE problem_outcomes SET document='{}'", [])
            .unwrap();
        assert!(outcomes(&db, "alice", &id).is_err());
        db.execute("DELETE FROM problem_outcomes", []).unwrap();
        db.execute("UPDATE problem_reports SET document='{}'", [])
            .unwrap();
        assert!(document(&db, "alice", &id).is_err());
        let external = dir.path().join("external");
        std::fs::create_dir(&external).unwrap();
        let alias = dir.path().join("alias");
        std::os::unix::fs::symlink(&external, &alias).unwrap();
        assert!(open(&alias).is_err());
        assert!(!external.join("problem-reports.sqlite3").exists());
    }
}
