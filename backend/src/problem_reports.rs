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
    #[serde(default, skip_serializing_if = "Option::is_none")]
    module_function: Option<ModuleFunctionClaim>,
}
#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct ModuleFunctionClaim {
    recipe_id: String,
    source_functions_sha256: String,
    source_pack_version: Option<String>,
    event_index: u8,
    protocol: u8,
    transmit_id: String,
    response_ecu: String,
    session_action: String,
}
impl ModuleFunctionClaim {
    fn valid(&self, capture: &Value) -> bool {
        let sha = |value: &str| {
            value.len() == 64
                && value
                    .bytes()
                    .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
        };
        let address = |value: &str| {
            value
                .bytes()
                .all(|b| b.is_ascii_digit() || (b'A'..=b'F').contains(&b))
                && match value.len() {
                    3 => u32::from_str_radix(value, 16).is_ok_and(|id| id <= 0x7ff),
                    8 => u32::from_str_radix(value, 16).is_ok_and(|id| id <= 0x1fff_ffff),
                    _ => false,
                }
        };
        text(&self.recipe_id, 256, true)
            && sha(&self.source_functions_sha256)
            && self.source_pack_version.as_deref().is_none_or(sha)
            && self.event_index < 64
            && capture["events"]
                .as_array()
                .is_some_and(|events| events.get(usize::from(self.event_index)).is_some())
            && (1..=9).contains(&self.protocol)
            && address(&self.transmit_id)
            && address(&self.response_ecu)
            && ["none", "extended", "programming"].contains(&self.session_action.as_str())
    }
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
    #[serde(default, skip_serializing_if = "Option::is_none")]
    investigation: Option<obd_investigations::Target>,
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
        CREATE TABLE IF NOT EXISTS obd_repair_jobs(owner TEXT NOT NULL,case_id TEXT NOT NULL,baseline_source_sha256 TEXT NOT NULL,
            status TEXT NOT NULL DEFAULT 'pending',candidate_sha256 TEXT,candidate BLOB,PRIMARY KEY(owner,case_id));
        CREATE TABLE IF NOT EXISTS obd_trial_definitions(owner TEXT NOT NULL,case_id TEXT NOT NULL,definition_sha256 TEXT NOT NULL,
            artifact_sha256 TEXT NOT NULL,artifact BLOB NOT NULL,PRIMARY KEY(owner,case_id,definition_sha256));
        CREATE TABLE IF NOT EXISTS obd_trial_archives(owner TEXT NOT NULL,case_id TEXT NOT NULL,attempt_id TEXT NOT NULL,
            installation_id TEXT NOT NULL,request_sha256 TEXT NOT NULL,result BLOB NOT NULL,receipt TEXT NOT NULL,
            package BLOB NOT NULL,envelope BLOB NOT NULL,PRIMARY KEY(owner,case_id,attempt_id));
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
    let mut result = json!({"scope":{"report_id":doc["id"],"capture_id":doc["capture_id"],"vehicle_claim":doc["vehicle_claim"],
        "protocol_claim":doc["acquisition_claim"]["protocol"],"ecu_claim":doc["acquisition_claim"]["ecu"],
        "operation_claim":doc["user_claims"]["operation"],"module_function_claim":doc["user_claims"]["module_function"],"configuration_claim":{"engine":doc["user_claims"]["engine"],"transmission":doc["user_claims"]["transmission"],"controller":doc["user_claims"]["controller"]},"capture_provenance":doc["capture_provenance"],"submission_decoder":doc["submission_decoder"]},
        "status": if outcomes.is_empty() {"awaiting_user_outcome"} else {"user_outcome_recorded_unverified"},
        "latest_outcome":outcomes.last(),"outcome_count":outcomes.len(),"physical_validation":false,"vehicle_binding":"not_established", "limits":LIMITS});
    if doc["investigation"].is_object() {
        result["scope"]["investigation_target"] = doc["investigation"]["target"].clone();
        result["scope"]["evidence_sha256"] = doc["investigation"]["evidence_sha256"].clone();
    }
    result
}
fn summary(doc: &Value, outcomes: &[Value]) -> Value {
    json!({"id":doc["id"],"created_at":doc["created_at"],"capture_id":doc["capture_id"],"vehicle_claim":doc["vehicle_claim"],
        "evidence_origin_claim":doc["user_claims"]["evidence_origin"],"operation_claim":doc["user_claims"]["operation"],"module_function_claim":doc["user_claims"]["module_function"],
        "event_count":doc["event_count"],"setup_event_count":doc["setup_event_count"],"interrupted_claim":doc["acquisition_claim"]["interrupted"],
        "latest_outcome_result":outcomes.last().map(|v|v["user_claim"]["result"].clone()),"outcome_count":outcomes.len(),"physical_validation":false})
}
fn detail(
    root: &FsPath,
    db: &Connection,
    owner: &str,
    id: &str,
) -> Result<Option<Value>, ApiError> {
    let Some(mut doc) = document(db, owner, id)? else {
        return Ok(None);
    };
    let raw = evidence(root, owner, &doc)?;
    if doc["investigation"].is_object()
        && let Some(job) = case_job(db, owner, id)?
    {
        doc["investigation"]["repair"] = job;
    }
    let outcomes = outcomes(db, owner, id)?;
    Ok(Some(
        json!({"report":doc,"raw_evidence":raw,"outcomes":outcomes,"applicability":applicability(&doc,&outcomes),"limits":LIMITS}),
    ))
}
fn evidence(root: &FsPath, owner: &str, doc: &Value) -> Result<Value, ApiError> {
    if doc["capture_id"].is_null() && doc["investigation"]["target"].is_object() {
        return Ok(json!({"status":"descriptor_only","capture":null}));
    }
    phone_diagnostics::inspect(
        root,
        owner,
        doc["capture_id"].as_str().ok_or_else(unavailable)?,
    )?
    .ok_or_else(unavailable)
}
fn case_job(db: &Connection, owner: &str, id: &str) -> Result<Option<Value>, ApiError> {
    db.query_row(
        "SELECT status,candidate_sha256 FROM obd_repair_jobs WHERE owner=?1 AND case_id=?2",
        params![owner, id],
        |row| Ok(json!({"status":row.get::<_, String>(0)?,"candidate_sha256":row.get::<_, Option<String>>(1)?})),
    ).optional().map_err(|_| unavailable())
}
fn trial_for_case(
    db: &Connection,
    owner: &str,
    case: &Value,
    raw: &Value,
    catalog: Option<&FsPath>,
) -> Result<Option<Vec<u8>>, ApiError> {
    let Some(id) = case["id"].as_str() else {
        return Ok(None);
    };
    let job = case_job(db, owner, id)?.filter(|job| {
        matches!(
            job["status"].as_str(),
            Some("awaiting_review" | "validated")
        )
    });
    let candidate = job
        .as_ref()
        .and_then(|job| job["candidate_sha256"].as_str());
    let bytes = obd_investigations::trial_bytes(owner, case, candidate);
    if case["target"]["request"].is_null() {
        return Ok(bytes);
    }
    Ok(bytes.filter(|data| {
        obd_investigations::Definition::from_origin(data).is_some_and(|definition| {
            definition.improves(&raw["capture"], &case["target"], catalog)
        })
    }))
}

pub(super) fn trial_definition(
    root: &FsPath,
    owner: &str,
    id: &str,
    digest: &str,
) -> Option<obd_investigations::Definition> {
    if !uuid(id) {
        return None;
    }
    let (artifact, bytes): (String, Vec<u8>) = read_db(root).ok()?.query_row(
        "SELECT artifact_sha256,artifact FROM obd_trial_definitions WHERE owner=?1 AND case_id=?2 AND definition_sha256=?3",
        params![owner,id,digest], |row| Ok((row.get(0)?, row.get(1)?)),
    ).ok()?;
    if bytes.len() > 1024 * 1024 || hash(&bytes) != artifact {
        return None;
    }
    obd_investigations::Definition::from_origin(&bytes)
        .filter(|definition| definition.digest == digest)
}

#[cfg(test)]
fn retain(
    root: &FsPath,
    owner: &str,
    store: &store::Store,
    report: Report,
) -> Result<Value, ApiError> {
    retain_with_catalog(root, owner, store, report, None)
}
fn retain_with_catalog(
    root: &FsPath,
    owner: &str,
    store: &store::Store,
    report: Report,
    catalog: Option<&FsPath>,
) -> Result<Value, ApiError> {
    let guided = report
        .investigation
        .as_ref()
        .is_some_and(|target| target.setup.is_some());
    if (guided
        && (!report.capture.is_null()
            || report.claims.operation != "discovery"
            || report.claims.evidence_origin != "live_user_connection"
            || report.claims.symptom != "Adapter setup"
            || [
                &report.claims.expected,
                &report.claims.observed_behavior,
                &report.claims.engine,
                &report.claims.transmission,
                &report.claims.controller,
            ]
            .iter()
            .any(|s| !s.is_empty())))
        || report.schema_version != 1
        || !uuid(&report.id)
        || !timestamp(&report.created_at)
        || !["live_user_connection", "simulator", "unknown"]
            .contains(&report.claims.evidence_origin.as_str())
        || !["discovery", "core_readings", "module_read"]
            .contains(&report.claims.operation.as_str())
        || match (
            &report.claims.module_function,
            report.claims.operation.as_str(),
        ) {
            (Some(claim), "module_read") => !claim.valid(&report.capture),
            (None, "module_read") | (Some(_), _) => true,
            (None, _) => false,
        }
        || report
            .investigation
            .as_ref()
            .is_some_and(|target| report.claims.module_function.is_some() || !target.validate())
        || (report.capture.is_null()
            && (report.investigation.is_none() || report.claims.operation != "discovery"))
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
        evidence(root, owner, &doc)?;
        return Ok(summary(&doc, &outcomes(&tx, owner, &report.id)?));
    }
    // Retained exact retries remain readable even if a later source version removes a recipe.
    let module_requests = report
        .claims
        .module_function
        .as_ref()
        .map(|claim| module_reads::report_requests(&claim.recipe_id))
        .unwrap_or_default();
    // Validate reporter fingerprints separately from capture-time provenance.
    let validate_capture = |value: &Value| {
        if report.claims.module_function.is_some() {
            phone_diagnostics::validate_module_report_value(value, &module_requests)
        } else {
            phone_diagnostics::validate_value(value)
        }
    };
    let descriptor_only = report.capture.is_null();
    phone_diagnostics::validate_provenance(&report.reporter_version)?;
    if !descriptor_only {
        validate_capture(&report.capture)?;
    }
    let capture = if descriptor_only {
        Value::Null
    } else if report.claims.module_function.is_some() {
        phone_diagnostics::retain_module_report_checked(
            root,
            owner,
            store,
            report.capture.clone(),
            &module_requests,
        )?
    } else {
        phone_diagnostics::retain_checked(root, owner, store, report.capture.clone())?
    };
    let mut doc = json!({"schema_version":1,"id":report.id,"created_at":report.created_at,"user_claims":report.claims,
        "reporter_version_claim":report.reporter_version,"capture_id":capture["capture_id"],"vehicle_claim":report.capture["vehicle"],
        "adapter_claim":report.capture["adapter"],"adapter_capability_evidence":{"profile_description_claim":report.capture["adapter"],"reported_protocols":report.capture["events"].as_array().into_iter().flatten().filter_map(|e|e["protocol"].as_u64()).collect::<std::collections::BTreeSet<_>>(),"verified_capabilities":null,"limits":"Adapter descriptions/protocol replies are supplied observations, not proof of hardware or vehicle compatibility"},"acquisition_claim":json!({"protocol":report.capture["acquisition"]["protocol"],"ecu":report.capture["acquisition"]["ecu"],"interrupted":report.capture["acquisition"]["interrupted"]}),
        "event_count":report.capture["events"].as_array().map_or(0,Vec::len),"setup_event_count":report.capture["acquisition"]["setup_events"].as_array().map_or(0,Vec::len),
        "capture_provenance":report.capture.get("provenance"),"capture_provenance_status":if report.capture.get("provenance").is_some_and(|v| !v.is_null()){"recorded_at_capture_unverified_claim"}else{"unrecorded_legacy_capture"},
        "submission_decoder":decoder_version(),"raw_evidence_status":"immutable_unparsed_owner_supplied", "limits":LIMITS});
    if let Some(target) = &report.investigation {
        let evidence_digest = if descriptor_only {
            json!(hash(
                &serde_json::to_vec(target).map_err(|_| unavailable())?
            ))
        } else {
            capture["capture_id"].clone()
        };
        doc["investigation"] = json!({"id":report.id,"state":"analyzed","analysis_version":1,
            "evidence_sha256":evidence_digest,"target":target,
            "finding":obd_investigations::analyze(target, &report.capture, catalog)});
    }
    let raw = doc.to_string();
    if raw.len() > REPORT_LIMIT {
        return Err(ApiError::invalid());
    }
    tx.execute(
        "INSERT INTO problem_reports VALUES(?1,?2,?3,?4,?5)",
        params![owner, report.id, request_hash, hash(raw.as_bytes()), raw],
    )
    .map_err(|_| unavailable())?;
    if let Some(source) = obd_investigations::repair_baseline(&doc, &report.capture) {
        tx.execute(
            "INSERT INTO obd_repair_jobs(owner,case_id,baseline_source_sha256) VALUES(?1,?2,?3)",
            params![owner, report.id, source],
        )
        .map_err(|_| unavailable())?;
    }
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
    if doc["investigation"]["target"]["setup"].is_object() {
        return Err(ApiError::new(
            StatusCode::UNPROCESSABLE_ENTITY,
            "typed_trial_result_required",
            "Send the comparison from the selected adapter’s setup",
        ));
    }
    evidence(root, owner, &doc)?;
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
        retain_with_catalog(
            &s.config.diagnostics_data_root(),
            &owner.0,
            &s.store,
            report,
            s.config.diagnostics_root.as_deref(),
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
pub(super) async fn investigation(
    State(s): State<AppState>,
    Extension(owner): Extension<conversation::Identity>,
    Path(id): Path<String>,
) -> Result<Json<Value>, ApiError> {
    tokio::task::spawn_blocking(move || {
        if !uuid(&id) {
            return Err(ApiError::invalid());
        }
        let root = s.config.diagnostics_data_root();
        if root.join("problem-reports.sqlite3").exists() {
            let db = read_db(&root)?;
            if let Some(doc) = document(&db, &owner.0, &id)?
                && doc["investigation"].is_object()
            {
                let raw = evidence(&root, &owner.0, &doc)?;
                let mut case = doc["investigation"].clone();
                case["owner_sha256"] = json!(hash(owner.0.as_bytes()));
                if let Some(services) = case["target"]["setup"]["attempt"].get("ble_services") {
                    case["ble_services"] = services.clone();
                    case["guided_setup"] = json!(true);
                }
                // The phone already has the consented report. It only needs the
                // binding digest and the next action when polling.
                case["target"]
                    .as_object_mut()
                    .ok_or_else(unavailable)?
                    .remove("setup");
                let trial = trial_for_case(
                    &db,
                    &owner.0,
                    &case,
                    &raw,
                    s.config.diagnostics_root.as_deref(),
                )?;
                case["trial_available"] = json!(trial.is_some());
                case["trial_sha256"] = json!(trial.as_ref().map(|bytes| hash(bytes)));
                if let Some(job) = case_job(&db, &owner.0, &id)? {
                    if case["guided_setup"] == true
                        && trial.is_none()
                        && job["status"] == "validated"
                        && obd_investigations::trial_expired(
                            &owner.0,
                            &case,
                            job["candidate_sha256"].as_str(),
                        )
                    {
                        case["trial_expired"] = json!(true);
                    }
                    case["repair"] = job;
                }
                return Ok(Json(case));
            }
        }
        Err(ApiError::new(
            StatusCode::NOT_FOUND,
            "investigation_not_found",
            "Investigation not found in your account",
        ))
    })
    .await
    .map_err(|_| unavailable())?
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub(super) struct TrialQuery {
    installation_id: Uuid,
}

pub(super) async fn trial(
    State(s): State<AppState>,
    Extension(owner): Extension<conversation::Identity>,
    Path(id): Path<String>,
    axum::extract::Query(query): axum::extract::Query<TrialQuery>,
) -> Result<impl IntoResponse, ApiError> {
    tokio::task::spawn_blocking(move || {
        if !uuid(&id) {
            return Err(ApiError::invalid());
        }
        let root = s.config.diagnostics_data_root();
        if root.join("problem-reports.sqlite3").exists() {
            let db = read_db(&root)?;
            if let Some(doc) = document(&db, &owner.0, &id)? {
                let case = &doc["investigation"];
                if case["target"]["installation_id"] == query.installation_id.to_string() {
                    let raw = evidence(&root, &owner.0, &doc)?;
                    if let Some(bytes) = trial_for_case(
                        &db,
                        &owner.0,
                        case,
                        &raw,
                        s.config.diagnostics_root.as_deref(),
                    )? {
                        if case["target"]["request"].is_string() {
                            let definition = obd_investigations::Definition::from_origin(&bytes).ok_or_else(unavailable)?;
                            open(&root)?.execute(
                                "INSERT OR IGNORE INTO obd_trial_definitions(owner,case_id,definition_sha256,artifact_sha256,artifact) VALUES(?1,?2,?3,?4,?5)",
                                params![owner.0,id,definition.digest,hash(&bytes), bytes],
                            ).map_err(|_| unavailable())?;
                        }
                        return Ok((
                            [
                                (axum::http::header::CONTENT_TYPE, "application/json"),
                                (axum::http::header::CACHE_CONTROL, "private, no-store"),
                            ],
                            bytes,
                        ));
                    }
                }
            }
        }
        Err(ApiError::new(
            StatusCode::NOT_FOUND,
            "trial_unavailable",
            "Trial unavailable for this investigation and installation",
        ))
    })
    .await
    .map_err(|_| unavailable())?
}
fn archive_readback(
    db: &Connection,
    owner: &str,
    case: &str,
    installation: Uuid,
    attempt: Uuid,
) -> Result<Option<Value>, ApiError> {
    let row = db
        .query_row(
            "SELECT request_sha256,result,receipt,package,envelope FROM obd_trial_archives
         WHERE owner=?1 AND case_id=?2 AND installation_id=?3 AND attempt_id=?4",
            params![owner, case, installation.to_string(), attempt.to_string()],
            |r| {
                Ok((
                    r.get::<_, String>(0)?,
                    r.get::<_, Vec<u8>>(1)?,
                    r.get::<_, String>(2)?,
                    r.get::<_, Vec<u8>>(3)?,
                    r.get::<_, Vec<u8>>(4)?,
                ))
            },
        )
        .optional()
        .map_err(|_| unavailable())?;
    row.map(|(digest, result, receipt, package, envelope)| {
        let receipt: Value = serde_json::from_str(&receipt).map_err(|_| unavailable())?;
        if hash(&result) != digest
            || receipt["result_sha256"] != digest
            || receipt["package_sha256"] != hash(&package)
            || receipt["envelope_sha256"] != hash(&envelope)
            || receipt["case_id"] != case
            || receipt["attempt_id"] != attempt.to_string()
        {
            return Err(unavailable());
        }
        Ok(receipt)
    })
    .transpose()
}

fn archive_result(
    root: &FsPath,
    owner: &str,
    id: &str,
    result: obd_adapter_setup::TrialResult,
) -> Result<Value, ApiError> {
    use base64::Engine as _;
    let invalid = || {
        ApiError::new(
            StatusCode::UNPROCESSABLE_ENTITY,
            "trial_inconclusive",
            "The retained comparison did not reproduce the baseline failure and verify the candidate reading. Start a fresh test",
        )
    };
    if !uuid(id) {
        return Err(ApiError::invalid());
    }
    let request = serde_json::to_vec(&result).map_err(|_| ApiError::invalid())?;
    let digest = hash(&request);
    let mut db = open(root)?;
    let tx = db
        .transaction_with_behavior(rusqlite::TransactionBehavior::Immediate)
        .map_err(|_| unavailable())?;
    if let Some(receipt) = archive_readback(&tx, owner, id, result.installation_id, result.id)? {
        return if receipt["result_sha256"] == digest {
            Ok(receipt)
        } else {
            Err(conflict())
        };
    }
    let not_found = || {
        ApiError::new(
            StatusCode::NOT_FOUND,
            "trial_unavailable",
            "The selected adapter’s trial is unavailable or expired",
        )
    };
    let doc = document(&tx, owner, id)?.ok_or_else(not_found)?;
    let case = &doc["investigation"];
    let job = case_job(&tx, owner, id)?
        .filter(|job| job["status"] == "validated")
        .ok_or_else(not_found)?;
    let candidate = job["candidate_sha256"].as_str().ok_or_else(unavailable)?;
    let protocol = result
        .verify(&case["target"], candidate)
        .ok_or_else(invalid)?;
    let envelope = obd_investigations::trial_bytes(owner, case, Some(candidate))
        .filter(|bytes| hash(bytes) == result.envelope_sha256)
        .ok_or_else(not_found)?;
    let decode = |v: &Value| {
        base64::engine::general_purpose::STANDARD.decode(v.as_str().unwrap_or_default())
    };
    let signed: Value = serde_json::from_slice(&envelope).map_err(|_| unavailable())?;
    let grant: Value =
        serde_json::from_slice(&decode(&signed["payload"]).map_err(|_| unavailable())?)
            .map_err(|_| unavailable())?;
    let package = decode(&grant["candidate"]).map_err(|_| unavailable())?;
    let count: u32 = tx
        .query_row(
            "SELECT COUNT(*) FROM obd_trial_archives WHERE owner=?1 AND case_id=?2",
            params![owner, id],
            |row| row.get(0),
        )
        .map_err(|_| unavailable())?;
    if count >= 16 {
        return Err(ApiError::new(
            StatusCode::CONFLICT,
            "trial_archive_full",
            "This case has reached its comparison limit. Collect fresh adapter evidence",
        ));
    }
    let receipt = json!({"status":"archived","case_id":id,"attempt_id":result.id,"package_sha256":candidate,
        "envelope_sha256":result.envelope_sha256,"result_sha256":digest,"evidence_sha256":case["evidence_sha256"],
        "archived_at":chrono::DateTime::<chrono::Utc>::from(std::time::SystemTime::now()).to_rfc3339(),"compatibility":{"transport":case["target"]["transport"],
            "ble_services":case["target"]["setup"]["attempt"]["ble_services"],"usb_descriptor":case["target"]["usb_descriptor"],
            "protocol":protocol,"verification":"owner_supplied_comparison_verified_from_wire_evidence"}});
    tx.execute(
        "INSERT INTO obd_trial_archives VALUES (?1,?2,?3,?4,?5,?6,?7,?8,?9)",
        params![
            owner,
            id,
            result.id.to_string(),
            result.installation_id.to_string(),
            digest,
            request,
            receipt.to_string(),
            package,
            envelope
        ],
    )
    .map_err(|_| unavailable())?;
    let readback = archive_readback(&tx, owner, id, result.installation_id, result.id)?
        .ok_or_else(unavailable)?;
    tx.commit().map_err(|_| unavailable())?;
    Ok(readback)
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub(super) struct ArchiveQuery {
    installation_id: Uuid,
    attempt_id: Uuid,
}

pub(super) async fn trial_archive(
    State(s): State<AppState>,
    Extension(owner): Extension<conversation::Identity>,
    Path(id): Path<String>,
    axum::extract::Query(query): axum::extract::Query<ArchiveQuery>,
) -> Result<Json<Value>, ApiError> {
    tokio::task::spawn_blocking(move || {
        if !uuid(&id) {
            return Err(ApiError::invalid());
        }
        let root = s.config.diagnostics_data_root();
        if root.join("problem-reports.sqlite3").exists()
            && read_db(&root)?
                .query_row(
                    "SELECT 1 FROM sqlite_master WHERE name='obd_trial_archives'",
                    [],
                    |_| Ok(()),
                )
                .optional()
                .map_err(|_| unavailable())?
                .is_some()
            && let Some(receipt) = archive_readback(
                &read_db(&root)?,
                &owner.0,
                &id,
                query.installation_id,
                query.attempt_id,
            )?
        {
            return Ok(Json(receipt));
        }
        Err(ApiError::new(
            StatusCode::NOT_FOUND,
            "archive_not_found",
            "No comparison archive for this case and installation",
        ))
    })
    .await
    .map_err(|_| unavailable())?
}

pub(super) async fn record_trial_result(
    State(s): State<AppState>,
    Extension(owner): Extension<conversation::Identity>,
    Path(id): Path<String>,
    Json(result): Json<obd_adapter_setup::TrialResult>,
) -> Result<Json<Value>, ApiError> {
    tokio::task::spawn_blocking(move || {
        archive_result(&s.config.diagnostics_data_root(), &owner.0, &id, result)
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
    fn descriptor_cases_are_private_idempotent_and_export_only_summary() {
        let (dir, store) = setup();
        let root = dir.path();
        let mut body = payload();
        body["capture"] = Value::Null;
        body["claims"]["operation"] = json!("discovery");
        body["investigation"] = json!({"installation_id":Uuid::new_v4(),"adapter_sha256":"a".repeat(64),
            "transport":"usb","access":"unidentified","adapter":"Private USB attachment"});
        let submit =
            |body: Value| retain(root, "alice", &store, serde_json::from_value(body).unwrap());
        let id = body["id"].as_str().unwrap();
        assert_eq!(submit(body.clone()).unwrap()["capture_id"], Value::Null);
        assert_eq!(submit(body.clone()).unwrap()["id"], id);
        let db = read_db(root).unwrap();
        assert!(detail(root, &db, "bob", id).unwrap().is_none());
        let retained = detail(root, &db, "alice", id).unwrap().unwrap();
        assert_eq!(retained["raw_evidence"]["status"], "descriptor_only");
        assert_eq!(
            retained["report"]["investigation"]["finding"]["status"],
            "no_adapter_exchange"
        );
        assert!(
            !shared(&retained)
                .to_string()
                .contains("Private USB attachment")
        );
        assert!(append(root, "alice", id, outcome("inconclusive")).is_ok());
        body["investigation"]["access"] = json!("granted");
        assert!(submit(body).is_err());
    }
    fn module_payload() -> Value {
        let mut body = payload();
        body["claims"]["operation"] = json!("module_read");
        body["claims"]["module_function"] = json!({
            "recipe_id":"honda_vcan_cansrs_dtcs", "source_functions_sha256":"c".repeat(64),
            "source_pack_version":"d".repeat(64), "event_index":0, "protocol":7,
            "transmit_id":"18DA53F1", "response_ecu":"18DAF153", "session_action":"none"});
        body["capture"]["events"][0]["protocol"] = json!(7);
        body["capture"]["events"][0]["request"] = json!("1902FF");
        body["capture"]["events"][0]["text"] = json!("18DAF153 03 7F 19 33\r>");
        body
    }
    #[test]
    fn legacy_claim_serialization_preserves_existing_request_hashes() {
        let original = r#"{"evidence_origin":"simulator","operation":"core_readings","symptom":"failed","expected":"RPM","observed_behavior":"no data","engine":"","transmission":"","controller":""}"#;
        let claims: Claims = serde_json::from_str(original).unwrap();
        assert_eq!(serde_json::to_string(&claims).unwrap(), original);
        assert_eq!(
            hash(original.as_bytes()),
            hash(&serde_json::to_vec(&claims).unwrap())
        );
    }
    #[test]
    fn named_module_reports_retain_exact_source_and_raw_scope_without_trust_promotion() {
        let (dir, store) = setup();
        let root = dir.path().join("private");
        let body = module_payload();
        let id = body["id"].as_str().unwrap();
        let claim = body["claims"]["module_function"].clone();
        assert!(phone_diagnostics::validate_value(&body["capture"]).is_err());
        let first = retain(
            &root,
            "alice",
            &store,
            serde_json::from_value(body.clone()).unwrap(),
        )
        .unwrap();
        assert_eq!(first["module_function_claim"], claim);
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
        append(&root, "alice", id, outcome("worked")).unwrap();
        let db = read_db(&root).unwrap();
        let saved = detail(&root, &db, "alice", id).unwrap().unwrap();
        assert_eq!(saved["report"]["user_claims"]["module_function"], claim);
        assert_eq!(
            saved["raw_evidence"]["capture"]["events"][0]["request"],
            "1902FF"
        );
        assert_eq!(
            saved["raw_evidence"]["capture"]["events"][0]["text"],
            body["capture"]["events"][0]["text"]
        );
        assert_eq!(saved["raw_evidence"]["raw_integrity_verified"], true);
        assert_eq!(
            saved["applicability"]["scope"]["module_function_claim"],
            claim
        );
        assert_eq!(
            saved["applicability"]["scope"]["capture_id"],
            first["capture_id"]
        );
        assert_eq!(saved["applicability"]["physical_validation"], false);
        assert_eq!(saved["applicability"]["vehicle_binding"], "not_established");
        assert_eq!(saved["outcomes"][0]["trusted_outcome"], false);
        assert!(detail(&root, &db, "bob", id).unwrap().is_none());
        let mut later = body.clone();
        later["id"] = json!(Uuid::new_v4().to_string());
        later["claims"]["module_function"]["source_functions_sha256"] = json!("e".repeat(64));
        let other = retain(
            &root,
            "alice",
            &store,
            serde_json::from_value(later).unwrap(),
        )
        .unwrap();
        assert_eq!(other["capture_id"], first["capture_id"]);
        assert_eq!(other["outcome_count"], 0);
        assert_eq!(
            detail(&root, &db, "alice", id).unwrap().unwrap()["report"]["user_claims"]["module_function"],
            claim
        );
        let exported = shared(&saved);
        assert_eq!(exported["operation"], "module_read");
        let text = exported.to_string();
        for secret in [
            "honda_vcan_cansrs_dtcs",
            "18DA53F1",
            "18DAF153",
            "module_function",
            "1902FF",
            claim["source_functions_sha256"].as_str().unwrap(),
            first["capture_id"].as_str().unwrap(),
        ] {
            assert!(!text.contains(secret), "leaked {secret}");
        }
    }
    #[test]
    fn named_module_claims_and_retained_requests_are_bounded_and_explicit() {
        let (dir, store) = setup();
        let root = dir.path().join("private");
        for (field, value) in [
            ("recipe_id", json!("")),
            ("source_functions_sha256", json!("A".repeat(64))),
            ("source_pack_version", json!("x")),
            ("event_index", json!(1)),
            ("protocol", json!(0)),
            ("transmit_id", json!("800")),
            ("response_ecu", json!("20000000")),
            ("session_action", json!("unlock")),
        ] {
            let mut body = module_payload();
            body["claims"]["module_function"][field] = value;
            assert!(
                retain(
                    &root,
                    "alice",
                    &store,
                    serde_json::from_value(body).unwrap()
                )
                .is_err(),
                "accepted {field}"
            );
        }
        for request in ["22FFFF", "228001", "14FFFFFF", "2701", "2F800000"] {
            let mut body = module_payload();
            body["capture"]["events"][0]["request"] = json!(request);
            assert!(
                retain(
                    &root,
                    "alice",
                    &store,
                    serde_json::from_value(body).unwrap()
                )
                .is_err(),
                "accepted {request}"
            );
        }
        let mut missing = module_payload();
        missing["claims"]
            .as_object_mut()
            .unwrap()
            .remove("module_function");
        assert!(
            retain(
                &root,
                "alice",
                &store,
                serde_json::from_value(missing).unwrap()
            )
            .is_err()
        );
        let mut unrelated = module_payload();
        unrelated["claims"]["operation"] = json!("core_readings");
        assert!(
            retain(
                &root,
                "alice",
                &store,
                serde_json::from_value(unrelated).unwrap()
            )
            .is_err()
        );
        let mut extra = module_payload();
        extra["claims"]["module_function"]["trusted"] = json!(true);
        assert!(serde_json::from_value::<Report>(extra).is_err());
    }
    #[test]
    fn retained_module_retry_survives_removal_of_its_source_recipe() {
        let (dir, store) = setup();
        let root = dir.path().join("private");
        let mut body = module_payload();
        let id = body["id"].as_str().unwrap().to_owned();
        retain(
            &root,
            "alice",
            &store,
            serde_json::from_value(body.clone()).unwrap(),
        )
        .unwrap();
        // Seed a prior-version immutable report whose recipe is absent from this binary.
        // The raw receipt is unchanged; only the historical report fixture is replaced.
        body["claims"]["module_function"]["recipe_id"] = json!("retired-source-recipe");
        let request: Report = serde_json::from_value(body).unwrap();
        assert!(module_reads::report_requests("retired-source-recipe").is_empty());
        let db = open(&root).unwrap();
        let mut historical = document(&db, "alice", &id).unwrap().unwrap();
        historical["user_claims"] = serde_json::to_value(&request.claims).unwrap();
        let raw = historical.to_string();
        db.execute("UPDATE problem_reports SET request_hash=?1,digest=?2,document=?3 WHERE owner='alice' AND id=?4",
            params![hash(&serde_json::to_vec(&request).unwrap()), hash(raw.as_bytes()), raw, id]).unwrap();
        let retried = retain(&root, "alice", &store, request).unwrap();
        assert_eq!(
            retried["module_function_claim"]["recipe_id"],
            "retired-source-recipe"
        );
        let saved = detail(&root, &db, "alice", &id).unwrap().unwrap();
        assert_eq!(saved["raw_evidence"]["raw_integrity_verified"], true);
        assert_eq!(
            saved["raw_evidence"]["capture"]["events"][0]["request"],
            "1902FF"
        );
        assert_eq!(saved["applicability"]["physical_validation"], false);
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
