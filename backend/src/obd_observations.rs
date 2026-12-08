//! Explicitly reviewed, append-only interpretations of immutable owner capture receipts.
use super::*;
use axum::extract::{Extension, Path};
use rusqlite::{Connection, OptionalExtension, params};
use serde_json::{Value, json};
use std::path::Path as FsPath;

const MAX_DOCUMENT: usize = 1024 * 1024;
const MAX_OUTCOME_DOCUMENT: usize = 8 * 1024;
const LIMITS: &str = "Numerical candidates, selected values and support are source-derived interpretations, not trusted physical measurements. ECU/vehicle/origin and outcomes are user claims. No trusted physical outcome is established by saving or by a successful user report. Raw receipts and earlier revisions are immutable. Export contains private raw replies and identifiers; share only with explicit consent.";
#[derive(Deserialize, Serialize, Clone)]
#[serde(deny_unknown_fields)]
pub(super) struct Selection {
    capture_id: String,
    event_index: u8,
    message_offset: u32,
    selected_ecu: Option<String>,
}
#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
pub(super) struct UserClaims {
    evidence_origin: String,
    outcome: String,
    note: String,
}
#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
pub(super) struct Save {
    schema_version: u8,
    id: String,
    parent_revision_id: Option<String>,
    selection: Selection,
    review_sha256: String,
    consent: bool,
    user_claims: UserClaims,
}
#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
pub(super) struct Outcome {
    id: String,
    consent: bool,
    user_claims: UserClaims,
}
fn outcomes(db: &Connection, owner: &str, id: &str) -> Result<Vec<Value>, ApiError> {
    let mut stmt=db.prepare("SELECT document,digest FROM obd_revision_outcomes WHERE owner=?1 AND revision_id=?2 ORDER BY rowid").map_err(|_|unavailable())?;
    stmt.query_map(params![owner, id], |r| {
        Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?))
    })
    .map_err(|_| unavailable())?
    .map(|row| {
        let (s, d) = row.map_err(|_| unavailable())?;
        problem_reports::checked(s, d, MAX_OUTCOME_DOCUMENT)
    })
    .collect()
}
fn append_outcome(
    data: &FsPath,
    owner: &str,
    id: &str,
    request: Outcome,
) -> Result<Value, ApiError> {
    if !uuid(id)
        || !uuid(&request.id)
        || !request.consent
        || !["unknown", "simulator", "live_user_connection"]
            .contains(&request.user_claims.evidence_origin.as_str())
        || !["worked", "failed", "inconclusive", "correction"]
            .contains(&request.user_claims.outcome.as_str())
        || request.user_claims.note.len() > 2048
        || request
            .user_claims
            .note
            .chars()
            .any(|c| c.is_control() && c != '\n' && c != '\t')
    {
        return Err(ApiError::invalid());
    }
    let mut db = problem_reports::open(data)?;
    let tx = db
        .transaction_with_behavior(rusqlite::TransactionBehavior::Immediate)
        .map_err(|_| unavailable())?;
    let revision = document(&tx, owner, id)?.ok_or_else(missing)?;
    raw(
        data,
        owner,
        revision["capture_id"].as_str().ok_or_else(unavailable)?,
    )?;
    let doc = json!({"id":request.id,"revision_id":id,"capture_id":revision["capture_id"],"review_sha256":revision["review_sha256"],"user_claims":request.user_claims,"consent_recorded":true,"trusted_outcome":false,"physical_validation":false});
    let serialized = doc.to_string();
    if serialized.len() > MAX_OUTCOME_DOCUMENT {
        return Err(ApiError::invalid());
    }
    let old:Option<(String,String)>=tx.query_row("SELECT document,digest FROM obd_revision_outcomes WHERE owner=?1 AND revision_id=?2 AND id=?3",params![owner,id,request.id],|r|Ok((r.get(0)?,r.get(1)?))).optional().map_err(|_|unavailable())?;
    if let Some((old, digest)) = old {
        problem_reports::checked(old.clone(), digest, MAX_OUTCOME_DOCUMENT)?;
        if old != serialized {
            return Err(conflict());
        }
    } else {
        let count: u32 = tx
            .query_row(
                "SELECT COUNT(*) FROM obd_revision_outcomes WHERE owner=?1 AND revision_id=?2",
                params![owner, id],
                |r| r.get(0),
            )
            .map_err(|_| unavailable())?;
        if count >= 100 {
            return Err(ApiError::invalid());
        }
        tx.execute(
            "INSERT INTO obd_revision_outcomes VALUES(?1,?2,?3,?4,?5)",
            params![
                owner,
                id,
                request.id,
                hash(serialized.as_bytes()),
                serialized
            ],
        )
        .map_err(|_| unavailable())?;
    }
    tx.commit().map_err(|_| unavailable())?;
    Ok(doc)
}
fn hash(bytes: &[u8]) -> String {
    format!("{:x}", Sha256::digest(bytes))
}
fn uuid(s: &str) -> bool {
    Uuid::parse_str(s).is_ok_and(|u| u.to_string() == s)
}
fn capture_id(s: &str) -> bool {
    s.len() == 64
        && s.bytes()
            .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
}
fn unavailable() -> ApiError {
    ApiError::new(
        StatusCode::SERVICE_UNAVAILABLE,
        "observation_unavailable",
        "Observation evidence is unavailable or corrupt. Keep your saved review and retry explicitly",
    )
}
fn missing() -> ApiError {
    ApiError::new(
        StatusCode::NOT_FOUND,
        "observation_not_found",
        "Observation or capture not found in your account",
    )
}
fn conflict() -> ApiError {
    ApiError::new(
        StatusCode::CONFLICT,
        "observation_conflict",
        "The review, revision ID or history has changed. Review again before saving a new revision",
    )
}
fn raw(root: &FsPath, owner: &str, id: &str) -> Result<Value, ApiError> {
    if !capture_id(id) {
        return Err(ApiError::invalid());
    }
    phone_diagnostics::inspect(root, owner, id)?.ok_or_else(missing)
}
fn preview(
    catalog: Option<&FsPath>,
    data: &FsPath,
    owner: &str,
    selection: &Selection,
) -> Result<Value, ApiError> {
    let evidence = raw(data, owner, &selection.capture_id)?;
    let analysis = phone_analysis::query_with_roots(
        catalog,
        data,
        &json!({"capture_id":selection.capture_id,"event_index":selection.event_index,"message_offset":selection.message_offset}),
        owner,
    )?;
    if analysis["available"] != true || analysis["capture_id"] != selection.capture_id {
        return Err(unavailable());
    }
    if let Some(ecu) = &selection.selected_ecu
        && (ecu.len() > 16
            || !analysis["results"]
                .as_array()
                .is_some_and(|rows| rows.iter().any(|r| r["reply"]["ecu"] == *ecu)))
    {
        return Err(ApiError::invalid());
    }
    let mut candidates = vec![];
    let mut selected = vec![];
    let mut support = vec![];
    for row in analysis["results"].as_array().into_iter().flatten() {
        let attribution = json!({"message_index":row["message_index"],"ecu":row["reply"]["ecu"],"protocol":analysis["protocol"],"status":row["status"]});
        if row["interpretation"]["value"].is_number() {
            candidates
                .push(json!({"attribution":attribution,"interpretation":row["interpretation"]}));
        }
        support.push(json!({"attribution":attribution,"support":row["support"],"cause":row["cause"],"source_integrity_verified":row["source_integrity_verified"]}));
        if selection
            .selected_ecu
            .as_ref()
            .is_some_and(|ecu| row["reply"]["ecu"] == *ecu)
            && !row["selected_value"].is_null()
        {
            selected.push(json!({"attribution":attribution,"value":row["selected_value"],"interpretation":row["interpretation"]}));
        }
    }
    let doc = json!({"schema_version":1,"selection":selection,"raw_evidence":{"capture_id":selection.capture_id,"sha256":selection.capture_id,"integrity_verified":evidence["raw_integrity_verified"]},
        "decoder_version":problem_reports::decoder_version(),"vehicle_claim":evidence["capture"]["vehicle"],"capture_origin_claim":evidence["capture"]["origin"],"capture_provenance_claim":evidence["capture"]["provenance"],
        "numerical_candidates":candidates,"selected_values":selected,"support_evidence":support,"analysis":analysis,"trusted_outcomes":[],"physical_validation":false,"limits":LIMITS});
    if doc.to_string().len() > MAX_DOCUMENT {
        return Err(ApiError::invalid());
    }
    let history = query(
        data,
        owner,
        &json!({"query":selection.capture_id,"dataset":"","year":""}),
    )?;
    let parent = history["results"]
        .as_array()
        .and_then(|r| r.first())
        .map(|r| r["id"].clone());
    Ok(
        json!({"review_sha256":hash(doc.to_string().as_bytes()),"review":doc,"parent_revision_id":parent,"requires_explicit_consent":true}),
    )
}
fn document(db: &Connection, owner: &str, id: &str) -> Result<Option<Value>, ApiError> {
    let row: Option<(String, String)> = db
        .query_row(
            "SELECT document,digest FROM obd_revisions WHERE owner=?1 AND id=?2",
            params![owner, id],
            |r| Ok((r.get(0)?, r.get(1)?)),
        )
        .optional()
        .map_err(|_| unavailable())?;
    row.map(|(s, d)| problem_reports::checked(s, d, MAX_DOCUMENT + 8192))
        .transpose()
}
fn retain(
    catalog: Option<&FsPath>,
    data: &FsPath,
    owner: &str,
    request: Save,
) -> Result<Value, ApiError> {
    if request.schema_version != 1
        || !request.consent
        || !uuid(&request.id)
        || request
            .parent_revision_id
            .as_ref()
            .is_some_and(|s| !uuid(s))
        || !["unknown", "simulator", "live_user_connection"]
            .contains(&request.user_claims.evidence_origin.as_str())
        || ![
            "unreported",
            "worked",
            "failed",
            "inconclusive",
            "correction",
        ]
        .contains(&request.user_claims.outcome.as_str())
        || request.user_claims.note.len() > 2048
        || request
            .user_claims
            .note
            .chars()
            .any(|c| c.is_control() && c != '\n' && c != '\t')
    {
        return Err(ApiError::invalid());
    }
    raw(data, owner, &request.selection.capture_id)?;
    let request_hash = hash(
        serde_json::to_vec(&request)
            .map_err(|_| ApiError::invalid())?
            .as_slice(),
    );
    let mut db = problem_reports::open(data)?;
    let tx = db
        .transaction_with_behavior(rusqlite::TransactionBehavior::Immediate)
        .map_err(|_| unavailable())?;
    let old: Option<String> = tx
        .query_row(
            "SELECT request_hash FROM obd_revisions WHERE owner=?1 AND id=?2",
            params![owner, request.id],
            |r| r.get(0),
        )
        .optional()
        .map_err(|_| unavailable())?;
    if let Some(old) = old {
        if old != request_hash {
            return Err(conflict());
        }
        return document(&tx, owner, &request.id)?.ok_or_else(unavailable);
    }
    let latest: Option<String>=tx.query_row("SELECT id FROM obd_revisions WHERE owner=?1 AND capture_id=?2 ORDER BY rowid DESC LIMIT 1",params![owner,request.selection.capture_id],|r|r.get(0)).optional().map_err(|_|unavailable())?;
    if latest != request.parent_revision_id {
        return Err(conflict());
    }
    let count: u32 = tx
        .query_row(
            "SELECT COUNT(*) FROM obd_revisions WHERE owner=?1 AND capture_id=?2",
            params![owner, request.selection.capture_id],
            |r| r.get(0),
        )
        .map_err(|_| unavailable())?;
    if count >= 100 {
        return Err(ApiError::invalid());
    }
    if let Some(id) = &latest {
        document(&tx, owner, id)?.ok_or_else(unavailable)?;
    }
    let preview = preview(catalog, data, owner, &request.selection)?;
    if preview["review_sha256"] != request.review_sha256 {
        return Err(conflict());
    }
    let doc = json!({"schema_version":1,"id":request.id,"revision":count+1,"parent_revision_id":latest,"capture_id":request.selection.capture_id,"review_sha256":request.review_sha256,"review":preview["review"],"user_claims":request.user_claims,"consent_recorded":true,"trusted_outcomes":[],"physical_validation":false});
    let serialized = doc.to_string();
    tx.execute(
        "INSERT INTO obd_revisions VALUES(?1,?2,?3,?4,?5,?6)",
        params![
            owner,
            request.id,
            request.selection.capture_id,
            request_hash,
            hash(serialized.as_bytes()),
            serialized
        ],
    )
    .map_err(|_| unavailable())?;
    tx.commit().map_err(|_| unavailable())?;
    Ok(doc)
}
fn detail(data: &FsPath, owner: &str, id: &str) -> Result<Value, ApiError> {
    if !uuid(id) {
        return Err(ApiError::invalid());
    }
    let db = problem_reports::read_db(data)?;
    let doc = document(&db, owner, id)?.ok_or_else(missing)?;
    let evidence = raw(
        data,
        owner,
        doc["capture_id"].as_str().ok_or_else(unavailable)?,
    )?;
    Ok(
        json!({"revision":doc,"outcomes":outcomes(&db,owner,id)?,"raw_evidence":evidence,"export_scope":"private_owner_only","limits":LIMITS}),
    )
}
pub(super) fn query(data: &FsPath, owner: &str, args: &Value) -> Result<Value, ApiError> {
    let key = args["query"].as_str().ok_or_else(ApiError::invalid)?;
    if !key.is_empty() && !capture_id(key) && !uuid(key) {
        return Err(ApiError::invalid());
    }
    if !data.join("problem-reports.sqlite3").exists() {
        return Ok(json!({"available":true,"results":[]}));
    }
    if uuid(key) {
        let item = detail(data, owner, key)?;
        let vehicle = &item["revision"]["review"]["vehicle_claim"];
        let matches = (args["dataset"].as_str().unwrap_or("").is_empty()
            || vehicle["dataset"] == args["dataset"])
            && (args["year"].as_str().unwrap_or("").is_empty()
                || vehicle["year"].as_u64() == args["year"].as_str().and_then(|s| s.parse().ok()));
        return Ok(json!({"available":true,"results":if matches{vec![item]}else{vec![]}}));
    }
    let db = problem_reports::read_db(data)?;
    // Existing report databases may predate observation persistence; reads never migrate them.
    let exists:bool=db.query_row("SELECT EXISTS(SELECT 1 FROM sqlite_master WHERE type='table' AND name='obd_revisions')",[],|r|r.get(0)).map_err(|_|unavailable())?;
    if !exists {
        return Ok(json!({"available":true,"results":[]}));
    }
    let mut stmt=db.prepare("SELECT document,digest FROM obd_revisions WHERE owner=?1 AND (?2='' OR capture_id=?2) ORDER BY rowid DESC LIMIT 100").map_err(|_|unavailable())?;
    let rows = stmt
        .query_map(params![owner, key], |r| {
            Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?))
        })
        .map_err(|_| unavailable())?;
    let mut results = vec![];
    for row in rows {
        let (s, d) = row.map_err(|_| unavailable())?;
        let doc = problem_reports::checked(s, d, MAX_DOCUMENT + 8192)?;
        let vehicle = &doc["review"]["vehicle_claim"];
        if (!args["dataset"].as_str().unwrap_or("").is_empty()
            && vehicle["dataset"] != args["dataset"])
            || (!args["year"].as_str().unwrap_or("").is_empty()
                && vehicle["year"].as_u64() != args["year"].as_str().and_then(|s| s.parse().ok()))
        {
            continue;
        }
        results.push(json!({"id":doc["id"],"capture_id":doc["capture_id"],"revision":doc["revision"],"parent_revision_id":doc["parent_revision_id"],"selection":doc["review"]["selection"],"user_claims":doc["user_claims"],"physical_validation":false}));
    }
    Ok(
        json!({"available":true,"operation":"obd_observations","results":results,"limits":LIMITS,"live_vehicle_connection":false}),
    )
}
pub(super) async fn record_outcome(
    State(s): State<AppState>,
    Extension(owner): Extension<conversation::Identity>,
    Path(id): Path<String>,
    Json(request): Json<Outcome>,
) -> Result<Json<Value>, ApiError> {
    tokio::task::spawn_blocking(move || {
        append_outcome(&s.config.diagnostics_data_root(), &owner.0, &id, request)
    })
    .await
    .map_err(|_| unavailable())?
    .map(Json)
}
pub(super) async fn history(
    State(s): State<AppState>,
    Extension(owner): Extension<conversation::Identity>,
    Path(id): Path<String>,
) -> Result<Json<Value>, ApiError> {
    tokio::task::spawn_blocking(move || {
        raw(&s.config.diagnostics_data_root(), &owner.0, &id)?;
        query(
            &s.config.diagnostics_data_root(),
            &owner.0,
            &json!({"query":id,"dataset":"","year":""}),
        )
    })
    .await
    .map_err(|_| unavailable())?
    .map(Json)
}
pub(super) async fn review(
    State(s): State<AppState>,
    Extension(owner): Extension<conversation::Identity>,
    Json(selection): Json<Selection>,
) -> Result<Json<Value>, ApiError> {
    tokio::task::spawn_blocking(move || {
        preview(
            s.config.diagnostics_root.as_deref(),
            &s.config.diagnostics_data_root(),
            &owner.0,
            &selection,
        )
    })
    .await
    .map_err(|_| unavailable())?
    .map(Json)
}
pub(super) async fn save(
    State(s): State<AppState>,
    Extension(owner): Extension<conversation::Identity>,
    Json(request): Json<Save>,
) -> Result<Json<Value>, ApiError> {
    tokio::task::spawn_blocking(move || {
        retain(
            s.config.diagnostics_root.as_deref(),
            &s.config.diagnostics_data_root(),
            &owner.0,
            request,
        )
    })
    .await
    .map_err(|_| unavailable())?
    .map(Json)
}
pub(super) async fn inspect(
    State(s): State<AppState>,
    Extension(owner): Extension<conversation::Identity>,
    Path(id): Path<String>,
) -> Result<Json<Value>, ApiError> {
    tokio::task::spawn_blocking(move || detail(&s.config.diagnostics_data_root(), &owner.0, &id))
        .await
        .map_err(|_| unavailable())?
        .map(Json)
}

#[cfg(test)]
mod tests {
    use super::*;
    fn setup(text: &str, request: &str) -> (tempfile::TempDir, Selection) {
        let dir = tempfile::tempdir().unwrap();
        let store = store::Store::open(&dir.path().join("users.sqlite3"), &[1; 32]).unwrap();
        let capture = json!({"schema_version":1,"origin":"local_reader_unverified","vehicle":{"reference":"private","dataset":"Ford-F-150","year":2000},"adapter":"simulator","events":[
            {"observed_at":"2026-12-08T12:00:00Z","protocol":6,"request":"0100","text":"7E8 06 41 00 00 10 00 00\r"},
            {"observed_at":"2026-12-08T12:00:01Z","protocol":6,"request":request,"text":text}]});
        let receipt =
            phone_diagnostics::retain_checked(dir.path(), "alice", &store, capture).unwrap();
        let selection = Selection {
            capture_id: receipt["capture_id"].as_str().unwrap().into(),
            event_index: 1,
            message_offset: 0,
            selected_ecu: if text.starts_with("7E8") {
                Some("7E8".into())
            } else {
                None
            },
        };
        (dir, selection)
    }
    fn save_request(preview: &Value, selection: &Selection) -> Save {
        serde_json::from_value(json!({"schema_version":1,"id":Uuid::new_v4().to_string(),"parent_revision_id":preview["parent_revision_id"],"selection":selection,"review_sha256":preview["review_sha256"],"consent":true,"user_claims":{"evidence_origin":"simulator","outcome":"failed","note":"retained test"}})).unwrap()
    }
    #[test]
    fn explicit_review_duplicates_stale_parents_claims_and_immutable_raw() {
        let (dir, selection) = setup("NO DATA\r", "010C");
        let root = dir.path();
        let review = preview(Some(root), root, "alice", &selection).unwrap();
        assert_eq!(review["review"]["selected_values"], json!([]));
        let request = save_request(&review, &selection);
        let request_value = serde_json::to_value(&request).unwrap();
        let first = retain(Some(root), root, "alice", request).unwrap();
        let id = first["id"].as_str().unwrap();
        assert_eq!(
            retain(
                None,
                root,
                "alice",
                serde_json::from_value(request_value.clone()).unwrap()
            )
            .unwrap(),
            first,
            "lost response retry must survive missing sources"
        );
        let mut changed = request_value.clone();
        changed["user_claims"]["note"] = json!("changed");
        assert_eq!(
            retain(
                Some(root),
                root,
                "alice",
                serde_json::from_value(changed).unwrap()
            )
            .unwrap_err()
            .status,
            StatusCode::CONFLICT
        );
        assert_eq!(
            retain(Some(root), root, "alice", save_request(&review, &selection))
                .unwrap_err()
                .status,
            StatusCode::CONFLICT
        );
        let review2 = preview(Some(root), root, "alice", &selection).unwrap();
        let mut correction = save_request(&review2, &selection);
        correction.user_claims.outcome = "correction".into();
        let second = retain(Some(root), root, "alice", correction).unwrap();
        assert_eq!(second["parent_revision_id"], id);
        assert_eq!(second["revision"], 2);
        assert_eq!(detail(root, "alice", id).unwrap()["revision"], first);
        assert_eq!(second["trusted_outcomes"], json!([]));
        assert_eq!(second["physical_validation"], false);
        assert!(detail(root, "bob", id).is_err());
        assert!(preview(Some(root), root, "bob", &selection).is_err());
        assert_eq!(
            raw(root, "alice", &selection.capture_id).unwrap()["status"],
            "raw_pending_decode"
        );
        let mut denied = save_request(&review2, &selection);
        denied.consent = false;
        assert!(retain(Some(root), root, "alice", denied).is_err());
        let mut unsupported = save_request(&review2, &selection);
        unsupported.user_claims.outcome = "trusted".into();
        assert!(retain(Some(root), root, "alice", unsupported).is_err());
    }
    #[test]
    fn review_digest_ecu_schema_and_revision_corruption_fail_closed() {
        let (dir, selection) = setup("7E8 06 41 00 00 00 00 00\r", "0100");
        let root = dir.path();
        let review = preview(Some(root), root, "alice", &selection).unwrap();
        assert_eq!(review["review"]["selected_values"], json!([]));
        let mut bad = save_request(&review, &selection);
        bad.review_sha256 = "0".repeat(64);
        assert!(retain(Some(root), root, "alice", bad).is_err());
        let mut ecu = selection.clone();
        ecu.selected_ecu = Some("7E9".into());
        assert!(preview(Some(root), root, "alice", &ecu).is_err());
        let first = retain(Some(root), root, "alice", save_request(&review, &selection)).unwrap();
        let db = problem_reports::open(root).unwrap();
        db.execute("UPDATE obd_revisions SET document='{}'", [])
            .unwrap();
        assert!(detail(root, "alice", first["id"].as_str().unwrap()).is_err());
        assert!(
            query(
                root,
                "alice",
                &json!({"query":selection.capture_id,"dataset":"","year":""})
            )
            .is_err()
        );
    }
    #[test]
    fn later_outcome_conflicts_corruption_and_raw_tampering_are_explicit() {
        let (dir, selection) = setup("NO DATA\r", "010C");
        let root = dir.path();
        let review = preview(Some(root), root, "alice", &selection).unwrap();
        let first = retain(Some(root), root, "alice", save_request(&review, &selection)).unwrap();
        let id = first["id"].as_str().unwrap();
        let request = json!({"id":Uuid::new_v4().to_string(),"consent":true,"user_claims":{"evidence_origin":"live_user_connection","outcome":"correction","note":"live correction"}});
        let saved = append_outcome(
            root,
            "alice",
            id,
            serde_json::from_value(request.clone()).unwrap(),
        )
        .unwrap();
        assert_eq!(
            append_outcome(
                root,
                "alice",
                id,
                serde_json::from_value(request.clone()).unwrap()
            )
            .unwrap(),
            saved
        );
        let mut changed = request.clone();
        changed["user_claims"]["outcome"] = json!("worked");
        assert_eq!(
            append_outcome(root, "alice", id, serde_json::from_value(changed).unwrap())
                .unwrap_err()
                .status,
            StatusCode::CONFLICT
        );
        assert!(
            append_outcome(
                root,
                "bob",
                id,
                serde_json::from_value(request.clone()).unwrap()
            )
            .is_err()
        );
        assert_eq!(
            detail(root, "alice", id).unwrap()["outcomes"][0]["trusted_outcome"],
            false
        );
        let db = problem_reports::open(root).unwrap();
        db.execute("UPDATE obd_revision_outcomes SET document='{}'", [])
            .unwrap();
        assert!(detail(root, "alice", id).is_err());
        std::fs::write(
            root.join("captures")
                .join(format!("{}.json", selection.capture_id)),
            b"{}",
        )
        .unwrap();
        assert!(preview(Some(root), root, "alice", &selection).is_err());
        assert!(
            append_outcome(root, "alice", id, serde_json::from_value(request).unwrap()).is_err()
        );
    }
    #[test]
    #[ignore = "requires retained source catalog via GARAGEAID_TEST_CATALOG"]
    fn source_changes_require_fresh_review_and_leave_historical_export_intact() {
        let catalog = std::env::var("GARAGEAID_TEST_CATALOG").unwrap();
        let catalog = FsPath::new(&catalog);
        let (dir, selection) = setup("7E8 04 41 0C 1A F8\r", "010C");
        let root = dir.path();
        let reviewed = preview(Some(catalog), root, "alice", &selection).unwrap();
        assert_eq!(reviewed["review"]["selected_values"][0]["value"], 1726.0);
        assert!(
            !reviewed["review"]["numerical_candidates"][0]["interpretation"]["source"].is_null()
        );
        let first = retain(
            Some(catalog),
            root,
            "alice",
            save_request(&reviewed, &selection),
        )
        .unwrap();
        let changed_catalog = tempfile::tempdir().unwrap();
        let changed = changed_catalog.path();
        let review: Value = serde_json::from_slice(include_bytes!(
            "../../diagnostics/standard-core-reviews.json"
        ))
        .unwrap();
        for (name, folder) in [
            ("obdb", "sources/SAEJ1979"),
            ("python_obd", "references/brendan-w--python-OBD"),
        ] {
            for file in review["sources"][name]["hashes"]
                .as_object()
                .unwrap()
                .keys()
            {
                let target = changed.join(folder).join(file);
                std::fs::create_dir_all(target.parent().unwrap()).unwrap();
                std::fs::copy(catalog.join(folder).join(file), target).unwrap();
            }
        }
        std::fs::copy(
            catalog.join("sources/SAEJ1979/provenance.json"),
            changed.join("sources/SAEJ1979/provenance.json"),
        )
        .unwrap();
        std::fs::copy(
            catalog.join("catalog.sqlite3"),
            changed.join("catalog.sqlite3"),
        )
        .unwrap();
        let file = changed.join("sources/SAEJ1979/default.json");
        let original = std::fs::read(&file).unwrap();
        std::fs::write(&file, [original.as_slice(), b"changed source"].concat()).unwrap();
        assert!(preview(Some(changed), root, "alice", &selection).is_err());
        assert_eq!(
            detail(root, "alice", first["id"].as_str().unwrap()).unwrap()["revision"],
            first
        );
        std::fs::write(&file, original).unwrap();
        assert!(preview(Some(changed), root, "alice", &selection).is_ok());
        let missing = tempfile::tempdir().unwrap();
        assert!(preview(Some(missing.path()), root, "alice", &selection).is_err());
        assert!(
            retain(
                Some(missing.path()),
                root,
                "alice",
                save_request(
                    &preview(Some(catalog), root, "alice", &selection).unwrap(),
                    &selection
                )
            )
            .is_err()
        );
        assert_eq!(
            detail(root, "alice", first["id"].as_str().unwrap()).unwrap()["revision"],
            first
        );
        let restored = preview(Some(catalog), root, "alice", &selection).unwrap();
        let second = retain(
            Some(catalog),
            root,
            "alice",
            save_request(&restored, &selection),
        )
        .unwrap();
        assert_eq!(second["revision"], 2);
        assert_eq!(second["parent_revision_id"], first["id"]);
    }
}
