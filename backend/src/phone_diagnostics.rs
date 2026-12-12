//! Authenticated retention of unparsed phone replies, separate from compiled observations.
use super::*;
use axum::extract::{Extension, Path as AxumPath, Query};
use base64::Engine;
use rusqlite::{Connection, OptionalExtension, params};
use serde_json::{Value, json};
use std::{
    io::{Read, Write},
    os::unix::fs::PermissionsExt,
    path::Path,
};

const CAPTURE_LIMIT: usize = 256 * 1024;

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
pub(super) struct Vehicle {
    reference: String,
    dataset: String,
    year: u16,
}
#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
pub(super) struct Event {
    observed_at: String,
    protocol: u8,
    request: String,
    text: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    adapter_evidence: Option<AdapterEvidence>,
}
#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
pub(super) struct Capture {
    schema_version: u8,
    origin: String,
    vehicle: Vehicle,
    adapter: String,
    events: Vec<Event>,
    #[serde(default)]
    acquisition: Option<Acquisition>,
    #[serde(default)]
    provenance: Option<Provenance>,
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
pub(super) struct Provenance {
    app_version: String,
    reader_sha256: String,
    source_review_sha256: String,
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
pub(super) struct Acquisition {
    protocol: Option<u8>,
    ecu: Option<String>,
    interrupted: bool,
    results: Vec<AcquisitionResult>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    setup_events: Vec<SetupEvent>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    failure: Option<String>,
}
#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct SetupEvent {
    observed_at: String,
    command: String,
    text: String,
    complete: bool,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    adapter_evidence: Option<AdapterEvidence>,
}
// Adapter normalization is retained as a claim, separately from physical bytes.
#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct AdapterEvidence {
    package_sha256: String,
    source_sha256: String,
    host_sha256: String,
    bridge_major: u8,
    rhino: String,
    normalized: bool,
    write_may_have_been_accepted: bool,
    write_completed: bool,
    wire_reply_base64: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    wire_command_base64: Option<String>,
}
impl AdapterEvidence {
    fn valid(&self) -> bool {
        fn encoded(value: &str, limit: usize) -> bool {
            value.len() <= limit.div_ceil(3) * 4
                && base64::engine::general_purpose::STANDARD
                    .decode(value)
                    .is_ok_and(|bytes| {
                        bytes.len() <= limit
                            && base64::engine::general_purpose::STANDARD.encode(bytes) == value
                    })
        }
        self.bridge_major == 1
            && self.rhino == "1.9.2"
            && [&self.package_sha256, &self.source_sha256, &self.host_sha256]
                .iter()
                .all(|s| {
                    s.len() == 64
                        && s.bytes()
                            .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
                })
            && (!self.write_completed || self.write_may_have_been_accepted)
            && encoded(&self.wire_reply_base64, 65536)
            && self
                .wire_command_base64
                .as_ref()
                .is_none_or(|s| encoded(s, 4096))
    }
}
#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct AcquisitionResult {
    request: String,
    status: String,
    event_index: Option<usize>,
}

fn unavailable() -> ApiError {
    ApiError::new(
        StatusCode::SERVICE_UNAVAILABLE,
        "phone_capture_unavailable",
        "Could not read or save the OBD capture. The local copy remains on your phone",
    )
}
fn safe_directory(path: &Path) -> Result<(), ApiError> {
    std::fs::create_dir_all(path).map_err(|_| unavailable())?;
    let meta = std::fs::symlink_metadata(path).map_err(|_| unavailable())?;
    if !meta.is_dir() || meta.file_type().is_symlink() {
        return Err(unavailable());
    }
    Ok(())
}
pub(super) fn validate_provenance(p: &Provenance) -> Result<(), ApiError> {
    if p.app_version.is_empty()
        || p.app_version.len() > 32
        || p.app_version.chars().any(char::is_control)
        || ![&p.reader_sha256, &p.source_review_sha256].iter().all(|s| {
            s.len() == 64
                && s.bytes()
                    .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
        })
    {
        return Err(ApiError::invalid());
    }
    Ok(())
}

fn validate(c: &Capture) -> Result<(), ApiError> {
    validate_with_module_requests(c, &[])
}

fn validate_with_module_requests(c: &Capture, module_requests: &[String]) -> Result<(), ApiError> {
    if c.schema_version != 1
        || c.origin != "local_reader_unverified"
        || c.vehicle.reference.trim().is_empty()
        || c.vehicle.reference.len() > 64
        || c.vehicle.reference.chars().any(char::is_control)
        || c.vehicle.dataset.is_empty()
        || c.vehicle.dataset.len() > 128
        || !c
            .vehicle
            .dataset
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b"_.-".contains(&b))
        || if c.vehicle.reference == "unassigned" {
            c.vehicle.dataset != "unassigned" || c.vehicle.year != 0
        } else {
            !(1886..=2099).contains(&c.vehicle.year)
        }
        || c.adapter.trim().is_empty()
        || c.adapter.len() > 256
        || c.adapter.chars().any(char::is_control)
        || (c.events.is_empty()
            && c.acquisition
                .as_ref()
                .is_none_or(|p| (p.ecu.is_some() && !p.interrupted) || p.setup_events.is_empty()))
        || c.events.len() > 64
    {
        return Err(ApiError::invalid());
    }
    if let Some(provenance) = &c.provenance {
        validate_provenance(provenance)?;
    }
    if let Some(plan) = &c.acquisition {
        if plan.setup_events.len() > 32
            || plan
                .failure
                .as_ref()
                .is_some_and(|s| s.len() > 512 || s.chars().any(char::is_control))
        {
            return Err(ApiError::invalid());
        }
        let mut previous_setup = None;
        for event in &plan.setup_events {
            let time = chrono::DateTime::parse_from_rfc3339(&event.observed_at)
                .map_err(|_| ApiError::invalid())?;
            if event.observed_at.len() > 40
                || (event.adapter_evidence.is_none()
                    && ![
                        "ATD", "ATZ", "ATE0", "ATL0", "ATS1", "ATH1", "ATCAF1", "ATCFC1", "ATSP0",
                        "ATSP1", "ATSP2", "ATSP3", "ATSP4", "ATSP5", "ATSP6", "ATSP7", "ATSP8",
                        "ATSP9", "0100", "ATDPN",
                    ]
                    .contains(&event.command.as_str()))
                || event.command.is_empty()
                || event.command.len() > 64
                || !event.command.bytes().all(|b| (32..=126).contains(&b))
                || event.adapter_evidence.as_ref().is_some_and(|e| !e.valid())
                || event.text.len() > 8192
                || !event
                    .text
                    .bytes()
                    .all(|b| (9..=13).contains(&b) || (32..=126).contains(&b))
                || previous_setup.is_some_and(|p| time < p)
            {
                return Err(ApiError::invalid());
            }
            previous_setup = Some(time);
        }
        if plan.results.len() != 24 || plan.protocol.is_some_and(|p| !(1..=9).contains(&p)) {
            return Err(ApiError::invalid());
        }
        if let Some(ecu) = &plan.ecu {
            let width = match plan.protocol {
                Some(1..=5) => 6,
                Some(6 | 8) => 3,
                Some(7 | 9) => 8,
                _ => return Err(ApiError::invalid()),
            };
            let address = u32::from_str_radix(ecu, 16).map_err(|_| ApiError::invalid())?;
            if !ecu.bytes().all(|b| b.is_ascii_hexdigit())
                || ecu.len() != width
                || *ecu != ecu.to_ascii_uppercase()
                || (width == 3 && address > 0x7FF)
                || (width == 8 && address > 0x1FFFFFFF)
            {
                return Err(ApiError::invalid());
            }
        } else if plan.setup_events.is_empty()
            || plan
                .results
                .iter()
                .any(|r| r.status != "not_attempted" || r.event_index.is_some())
        {
            return Err(ApiError::invalid());
        }
        let mut seen = std::collections::HashSet::new();
        for row in &plan.results {
            if !core_readings::Snapshot::selected(&row.request)
                || !seen.insert(&row.request)
                || ![
                    "not_attempted",
                    "interrupted",
                    "unsupported",
                    "support_unknown",
                    "no_data",
                    "missing_or_malformed_selected_reply",
                    "ambiguous_selected_reply",
                    "response_pending",
                    "negative_response",
                    "reply_retained_unverified",
                    "malformed_selected_reply",
                ]
                .contains(&row.status.as_str())
                || row.event_index.is_some_and(|index| {
                    c.events.get(index).is_none_or(|e| {
                        e.request != row.request || Some(e.protocol) != plan.protocol
                    })
                })
                || (matches!(
                    row.status.as_str(),
                    "reply_retained_unverified"
                        | "negative_response"
                        | "response_pending"
                        | "no_data"
                        | "interrupted"
                ) && row.event_index.is_none())
            {
                return Err(ApiError::invalid());
            }
        }
    }
    let mut previous = None;
    for event in &c.events {
        if event.observed_at.len() > 40
            || event.adapter_evidence.as_ref().is_some_and(|e| !e.valid())
        {
            return Err(ApiError::invalid());
        }
        let timestamp = chrono::DateTime::parse_from_rfc3339(&event.observed_at)
            .map_err(|_| ApiError::invalid())?;
        let valid_request = [
            "0100", "0101", "0105", "010C", "010D", "010F", "0110", "0111", "0120", "0140", "0160",
            "0900", "0901", "0902", "0903", "0904", "0905", "0906", "03", "07", "0A", "020200",
            "020500", "020C00", "020D00",
        ]
        .contains(&event.request.as_str())
            || core_readings::Snapshot::selected(&event.request)
            || freeze_frame::selected(&event.request)
            || module_requests.contains(&event.request);
        if !(1..=9).contains(&event.protocol)
            || !valid_request
            || event.text.len() > 8192
            || !event
                .text
                .bytes()
                .all(|b| (9..=13).contains(&b) || (32..=126).contains(&b))
            || previous.is_some_and(|p| timestamp < p)
        {
            return Err(ApiError::invalid());
        }
        previous = Some(timestamp);
    }
    Ok(())
}

fn retain(root: &Path, owner: &str, capture: Capture) -> Result<Value, ApiError> {
    retain_with_module_requests(root, owner, capture, &[])
}

fn retain_with_module_requests(
    root: &Path,
    owner: &str,
    capture: Capture,
    module_requests: &[String],
) -> Result<Value, ApiError> {
    validate_with_module_requests(&capture, module_requests)?;
    let mut doc = json!({"schema_version":1,"owner":owner,"origin":capture.origin,
        "vehicle":capture.vehicle,"adapter":capture.adapter,"events":capture.events});
    if let Some(plan) = &capture.acquisition {
        doc["acquisition"] = json!(plan);
    }
    if let Some(p) = &capture.provenance {
        doc["provenance"] = json!(p);
    }
    let raw = serde_json::to_vec(&doc).map_err(|_| unavailable())?;
    if raw.len() > CAPTURE_LIMIT {
        return Err(ApiError::invalid());
    }
    let id = format!("{:x}", Sha256::digest(&raw));
    safe_directory(root)?;
    // Shared with the offline importer, which can compile this exact schema/hash later.
    let folder = root.join("captures");
    safe_directory(&folder)?;
    std::fs::set_permissions(root, std::fs::Permissions::from_mode(0o700))
        .map_err(|_| unavailable())?;
    std::fs::set_permissions(&folder, std::fs::Permissions::from_mode(0o700))
        .map_err(|_| unavailable())?;
    let path = folder.join(format!("{id}.json"));
    let mut temp = tempfile::NamedTempFile::new_in(&folder).map_err(|_| unavailable())?;
    temp.write_all(&raw)
        .and_then(|_| temp.as_file().sync_all())
        .map_err(|_| unavailable())?;
    match temp.persist_noclobber(&path) {
        Ok(_) => (),
        Err(error) if error.error.kind() == std::io::ErrorKind::AlreadyExists => {
            if read_raw(&path)? != raw {
                return Err(unavailable());
            }
        }
        Err(_) => return Err(unavailable()),
    }
    let db_path = root.join("phone-captures.sqlite3");
    if std::fs::symlink_metadata(&db_path).is_ok_and(|m| m.file_type().is_symlink()) {
        return Err(unavailable());
    }
    let db = Connection::open(&db_path).map_err(|_| unavailable())?;
    std::fs::set_permissions(&db_path, std::fs::Permissions::from_mode(0o600))
        .map_err(|_| unavailable())?;
    db.busy_timeout(Duration::from_secs(2))
        .map_err(|_| unavailable())?;
    db.execute_batch("CREATE TABLE IF NOT EXISTS phone_captures(capture_id TEXT PRIMARY KEY, owner TEXT NOT NULL, dataset TEXT NOT NULL, year INTEGER NOT NULL, search_text TEXT NOT NULL, summary TEXT NOT NULL);
        CREATE INDEX IF NOT EXISTS phone_captures_owner ON phone_captures(owner,dataset,year);").map_err(|_| unavailable())?;
    let first = capture
        .events
        .first()
        .map(|e| &e.observed_at)
        .or_else(|| {
            capture
                .acquisition
                .as_ref()?
                .setup_events
                .first()
                .map(|e| &e.observed_at)
        })
        .unwrap();
    let last = capture
        .events
        .last()
        .map(|e| &e.observed_at)
        .or_else(|| {
            capture
                .acquisition
                .as_ref()?
                .setup_events
                .last()
                .map(|e| &e.observed_at)
        })
        .unwrap();
    let mut summary = json!({"capture_id":id,"vehicle_claim":doc["vehicle"],"origin":doc["origin"],
        "adapter_claim":doc["adapter"],"event_count":capture.events.len(),"first_observed_at":first,
        "last_observed_at":last,"status":"raw_pending_decode",
        "physical_validation":false,"vehicle_binding":"unknown","healthy_assessment":null});
    if let Some(plan) = &capture.acquisition {
        let mut claim = json!(plan);
        if !plan.setup_events.is_empty() {
            claim.as_object_mut().unwrap().remove("setup_events");
            claim["setup_event_count"] = json!(plan.setup_events.len());
        }
        summary["acquisition_claim"] = claim;
    }
    db.execute(
        "INSERT OR IGNORE INTO phone_captures VALUES(?1,?2,?3,?4,?5,?6)",
        params![
            id,
            owner,
            capture.vehicle.dataset,
            capture.vehicle.year,
            format!(
                "{id} {} {}",
                capture.vehicle.dataset, capture.vehicle.reference
            ),
            summary.to_string()
        ],
    )
    .map_err(|_| unavailable())?;
    Ok(summary)
}

fn read_raw(path: &Path) -> Result<Vec<u8>, ApiError> {
    let meta = std::fs::symlink_metadata(path).map_err(|_| unavailable())?;
    if !meta.is_file() || meta.file_type().is_symlink() || meta.len() > CAPTURE_LIMIT as u64 {
        return Err(unavailable());
    }
    let mut raw = Vec::new();
    std::fs::File::open(path)
        .and_then(|f| f.take(CAPTURE_LIMIT as u64 + 1).read_to_end(&mut raw))
        .map_err(|_| unavailable())?;
    if raw.len() > CAPTURE_LIMIT {
        return Err(unavailable());
    }
    Ok(raw)
}

pub(super) fn inspect(root: &Path, owner: &str, id: &str) -> Result<Option<Value>, ApiError> {
    if id.len() != 64
        || !id
            .bytes()
            .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
    {
        return Err(ApiError::invalid());
    }
    let db = Connection::open_with_flags(
        root.join("phone-captures.sqlite3"),
        rusqlite::OpenFlags::SQLITE_OPEN_READ_ONLY,
    )
    .map_err(|_| unavailable())?;
    let exists: Option<String> = db
        .query_row(
            "SELECT capture_id FROM phone_captures WHERE owner=?1 AND capture_id=?2",
            params![owner, id],
            |r| r.get(0),
        )
        .optional()
        .map_err(|_| unavailable())?;
    if exists.is_none() {
        return Ok(None);
    }
    let raw = read_raw(&root.join("captures").join(format!("{id}.json")))?;
    if format!("{:x}", Sha256::digest(&raw)) != id {
        return Err(unavailable());
    }
    let doc: Value = serde_json::from_slice(&raw).map_err(|_| unavailable())?;
    if doc["owner"] != owner {
        return Err(unavailable());
    }
    Ok(Some(
        json!({"capture_id":id,"raw_integrity_verified":true,"status":"raw_pending_decode","capture":doc,
        "limits":"Unparsed owner-supplied replies and vehicle claims. A reported protocol is not a verified capability. No ECU/metric binding, complete DTC list or healthy verdict. Inspect or decode with the owner-scoped offline tools."}),
    ))
}

pub(super) fn validate_value(value: &Value) -> Result<(), ApiError> {
    let capture: Capture =
        serde_json::from_value(value.clone()).map_err(|_| ApiError::invalid())?;
    validate(&capture)
}

pub(super) fn retain_checked(
    root: &Path,
    owner: &str,
    store: &store::Store,
    value: Value,
) -> Result<Value, ApiError> {
    let capture: Capture = serde_json::from_value(value).map_err(|_| ApiError::invalid())?;
    vehicles::check_capture(
        store,
        owner,
        &capture.vehicle.reference,
        &capture.vehicle.dataset,
        capture.vehicle.year,
    )?;
    retain(root, owner, capture)
}

pub(super) fn validate_module_report_value(
    value: &Value,
    module_requests: &[String],
) -> Result<(), ApiError> {
    let capture: Capture =
        serde_json::from_value(value.clone()).map_err(|_| ApiError::invalid())?;
    validate_with_module_requests(&capture, module_requests)
}

pub(super) fn retain_module_report_checked(
    root: &Path,
    owner: &str,
    store: &store::Store,
    value: Value,
    module_requests: &[String],
) -> Result<Value, ApiError> {
    let capture: Capture = serde_json::from_value(value).map_err(|_| ApiError::invalid())?;
    vehicles::check_capture(
        store,
        owner,
        &capture.vehicle.reference,
        &capture.vehicle.dataset,
        capture.vehicle.year,
    )?;
    retain_with_module_requests(root, owner, capture, module_requests)
}

#[derive(Default, Deserialize)]
pub(super) struct UploadQuery {
    upload_id: Option<uuid::Uuid>,
}

pub(super) async fn upload_status(
    State(s): State<AppState>,
    Extension(identity): Extension<conversation::Identity>,
    AxumPath(id): AxumPath<uuid::Uuid>,
) -> Result<Json<Value>, ApiError> {
    let db = s.store.0.lock().map_err(|_| unavailable())?;
    let receipt: Option<Option<String>> = db
        .query_row(
            "SELECT receipt FROM capture_uploads WHERE owner=?1 AND id=?2",
            params![identity.0, id.to_string()],
            |row| row.get(0),
        )
        .optional()
        .map_err(|_| unavailable())?;
    Ok(Json(match receipt {
        Some(Some(raw)) => {
            json!({"status":"complete","receipt":serde_json::from_str::<Value>(&raw).map_err(|_| unavailable())?})
        }
        Some(None) => json!({"status":"unknown"}),
        None => json!({"status":"not_found"}),
    }))
}

pub(super) async fn upload(
    State(s): State<AppState>,
    Extension(identity): Extension<conversation::Identity>,
    Query(query): Query<UploadQuery>,
    Json(capture): Json<Capture>,
) -> Result<Json<Value>, ApiError> {
    vehicles::check_capture(
        &s.store,
        &identity.0,
        &capture.vehicle.reference,
        &capture.vehicle.dataset,
        capture.vehicle.year,
    )?;
    validate(&capture)?;
    if let Some(id) = query.upload_id {
        let fingerprint = format!(
            "{:x}",
            Sha256::digest(serde_json::to_vec(&capture).map_err(|_| unavailable())?)
        );
        let db = s.store.0.lock().map_err(|_| unavailable())?;
        let inserted = db
            .execute(
                "INSERT OR IGNORE INTO capture_uploads(owner,id,fingerprint) VALUES(?1,?2,?3)",
                params![identity.0, id.to_string(), fingerprint],
            )
            .map_err(|_| unavailable())?;
        if inserted == 0 {
            let (prior, receipt): (String, Option<String>) = db
                .query_row(
                    "SELECT fingerprint,receipt FROM capture_uploads WHERE owner=?1 AND id=?2",
                    params![identity.0, id.to_string()],
                    |row| Ok((row.get(0)?, row.get(1)?)),
                )
                .map_err(|_| unavailable())?;
            if prior != fingerprint {
                return Err(ApiError::invalid());
            }
            return match receipt {
                Some(raw) => Ok(Json(serde_json::from_str(&raw).map_err(|_| unavailable())?)),
                None => Err(ApiError::new(
                    StatusCode::CONFLICT,
                    "upload_outcome_unknown",
                    "Check the existing upload status before another attempt",
                )),
            };
        }
    }
    let root = s.config.diagnostics_data_root();
    // This blocking job owns both retention and its receipt even if the HTTP client disconnects.
    tokio::task::spawn_blocking(move || {
        let receipt = match retain(&root, &identity.0, capture) {
            Ok(receipt) => receipt,
            Err(error) => {
                // Retention is content-addressed and idempotent. A failed attempt
                // can safely retry, including after a partial file publication.
                if let Some(id) = query.upload_id {
                    s.store.0.lock().map_err(|_| unavailable())?.execute(
                        "DELETE FROM capture_uploads WHERE owner=?1 AND id=?2 AND receipt IS NULL",
                        params![identity.0, id.to_string()],
                    ).map_err(|_| unavailable())?;
                }
                return Err(error);
            }
        };
        if let Some(id) = query.upload_id {
            let db = s.store.0.lock().map_err(|_| unavailable())?;
            db.execute(
                "UPDATE capture_uploads SET receipt=?3 WHERE owner=?1 AND id=?2",
                params![identity.0, id.to_string(), receipt.to_string()],
            )
            .map_err(|_| unavailable())?;
        }
        Ok(receipt)
    })
    .await
    .map_err(|_| unavailable())?
    .map(Json)
}

#[cfg(test)]
pub(super) fn retain_test(root: &Path, owner: &str, capture: Capture) -> Result<Value, ApiError> {
    retain(root, owner, capture)
}

#[cfg(test)]
mod tests {
    use super::*;
    fn payload() -> Value {
        json!({"schema_version":1,"origin":"local_reader_unverified","vehicle":{"reference":"car","dataset":"Ford-F-150","year":2000},"adapter":"ELM TCP, unverified","events":[{"observed_at":"2026-12-07T12:00:00Z","protocol":2,"request":"010C","text":"NO DATA\r"}]})
    }
    #[test]
    fn unassigned_capture_has_explicit_absent_identity() {
        let mut doc = payload();
        doc["vehicle"] = json!({"reference":"unassigned","dataset":"unassigned","year":0});
        validate_value(&doc).unwrap();
        let root = tempfile::tempdir().unwrap();
        let retained = retain(
            root.path(),
            "owner",
            serde_json::from_value(doc.clone()).unwrap(),
        )
        .unwrap();
        assert_eq!(retained["vehicle_claim"], doc["vehicle"]);
        doc["vehicle"]["dataset"] = json!("Ford-Explorer");
        assert!(validate_value(&doc).is_err());
        doc["vehicle"] = json!({"reference":"vehicle:123","dataset":"Ford-Explorer","year":0});
        assert!(validate_value(&doc).is_err());
    }

    #[test]
    fn adapter_wire_evidence_is_bounded_and_retained_without_verification_claims() {
        let mut doc = payload();
        let evidence = json!({"package_sha256":"a".repeat(64),"source_sha256":"b".repeat(64),
            "host_sha256":"c".repeat(64),"bridge_major":1,"rhino":"1.9.2","normalized":true,
            "write_may_have_been_accepted":true,"write_completed":true,"wire_reply_base64":"AAEC"});
        doc["events"][0]["adapter_evidence"] = evidence;
        let parsed: Capture = serde_json::from_value(doc.clone()).unwrap();
        assert!(validate(&parsed).is_ok());
        assert_eq!(
            serde_json::to_value(parsed).unwrap()["events"][0]["adapter_evidence"]["wire_reply_base64"],
            "AAEC"
        );
        for (field, value) in [
            ("wire_reply_base64", json!("!")),
            ("wire_reply_base64", json!("A".repeat(90000))),
            ("source_sha256", json!("bad")),
            ("write_may_have_been_accepted", json!(false)),
            ("bridge_major", json!(2)),
        ] {
            let mut bad = doc.clone();
            bad["events"][0]["adapter_evidence"][field] = value;
            assert!(
                validate(&serde_json::from_value(bad).unwrap()).is_err(),
                "{field}"
            );
        }
        doc["events"][0]["adapter_evidence"]["vehicle_verified"] = json!(true);
        assert!(serde_json::from_value::<Capture>(doc).is_err());
    }

    #[test]
    fn retention_is_owner_scoped_idempotent_private_and_hash_checked() {
        let root = tempfile::tempdir().unwrap();
        let owner = Uuid::new_v4().to_string();
        let receipt = retain(
            root.path(),
            &owner,
            serde_json::from_value(payload()).unwrap(),
        )
        .unwrap();
        assert_eq!(receipt["status"], "raw_pending_decode");
        assert_eq!(receipt["healthy_assessment"], Value::Null);
        let id = receipt["capture_id"].as_str().unwrap();
        assert_eq!(
            receipt,
            retain(
                root.path(),
                &owner,
                serde_json::from_value(payload()).unwrap()
            )
            .unwrap()
        );
        assert!(inspect(root.path(), "another-owner", id).unwrap().is_none());
        let args = json!({"operation":"phone_captures","query":id,"dataset":"","year":""});
        assert_eq!(
            diagnostics::query_for_owner(Some(root.path()), &args, "another-owner").unwrap()["results"],
            json!([])
        );
        let detail = inspect(root.path(), &owner, id).unwrap().unwrap();
        assert_eq!(detail["capture"]["owner"], owner);
        assert_eq!(detail["capture"]["events"][0]["text"], "NO DATA\r");
        let file = root.path().join("captures").join(format!("{id}.json"));
        assert_eq!(
            std::fs::metadata(&file).unwrap().permissions().mode() & 0o777,
            0o600
        );
        std::fs::write(file, b"{}").unwrap();
        assert!(inspect(root.path(), &owner, id).is_err());
    }
    #[test]
    fn nonstandard_requests_bad_claims_and_unknown_fields_are_rejected() {
        for field in ["owner", "path", "transmit_id"] {
            let mut value = payload();
            value[field] = json!("injected");
            assert!(serde_json::from_value::<Capture>(value).is_err());
        }
        for request in ["04", "08", "1003", "2701", "2EF19000", "ATZ", "010C\r04"] {
            let mut value = payload();
            value["events"][0]["request"] = json!(request);
            assert!(validate(&serde_json::from_value(value).unwrap()).is_err());
        }
        for (path, value) in [
            ("protocol", json!(10)),
            ("text", json!("\u{1b}")),
            ("observed_at", json!("yesterday")),
            ("text", json!("x".repeat(8193))),
        ] {
            let mut doc = payload();
            doc["events"][0][path] = value;
            assert!(validate(&serde_json::from_value(doc).unwrap()).is_err());
        }
    }
    #[test]
    fn selected_24_core_requests_can_be_retained_without_source_files_or_verified_fitment() {
        let review: Value =
            serde_json::from_str(include_str!("../../diagnostics/standard-core-reviews.json"))
                .unwrap();
        for row in review["metrics"].as_array().unwrap() {
            let mut value = payload();
            value["events"][0]["request"] = row["id"].clone();
            assert!(
                validate(&serde_json::from_value(value).unwrap()).is_ok(),
                "{}",
                row["id"]
            );
        }
        for request in ["015C", "0102", "0141", "02050000"] {
            let mut value = payload();
            value["events"][0]["request"] = json!(request);
            assert!(
                validate(&serde_json::from_value(value).unwrap()).is_err(),
                "{request}"
            );
        }
    }
    #[test]
    fn full_plan_and_partial_results_survive_retention_with_valid_event_references() {
        let mut doc = payload();
        let review: Value =
            serde_json::from_str(include_str!("../../diagnostics/standard-core-reviews.json"))
                .unwrap();
        let mut rows = vec![];
        doc["events"] = json!(
            (0..39)
                .map(|_| doc["events"][0].clone())
                .collect::<Vec<_>>()
        );
        for metric in review["metrics"].as_array().unwrap() {
            rows.push(
                json!({"request":metric["id"],"status":"support_unknown","event_index":null}),
            );
        }
        rows[0] = json!({"request":"010C","status":"interrupted","event_index":38});
        doc["acquisition"] = json!({"protocol":2,"ecu":"486B10","interrupted":true,"results":rows});
        let root = tempfile::tempdir().unwrap();
        let receipt = retain(
            root.path(),
            "owner",
            serde_json::from_value(doc.clone()).unwrap(),
        )
        .unwrap();
        assert_eq!(receipt["event_count"], 39);
        assert_eq!(receipt["acquisition_claim"], doc["acquisition"]);
        let id = receipt["capture_id"].as_str().unwrap();
        assert_eq!(
            inspect(root.path(), "owner", id).unwrap().unwrap()["capture"]["acquisition"],
            doc["acquisition"]
        );
        for index in [39, 64] {
            let mut invalid = doc.clone();
            invalid["acquisition"]["results"][0]["event_index"] = json!(index);
            assert!(validate(&serde_json::from_value(invalid).unwrap()).is_err());
        }
        doc["events"] = json!(
            (0..65)
                .map(|_| doc["events"][0].clone())
                .collect::<Vec<_>>()
        );
        assert!(validate(&serde_json::from_value(doc).unwrap()).is_err());
    }
    #[test]
    fn interrupted_setup_without_confirmed_protocol_retains_bounded_raw_attempts() {
        let mut doc = payload();
        let review: Value =
            serde_json::from_str(include_str!("../../diagnostics/standard-core-reviews.json"))
                .unwrap();
        let rows: Vec<_> = review["metrics"]
            .as_array()
            .unwrap()
            .iter()
            .map(|r| json!({"request":r["id"],"status":"not_attempted","event_index":null}))
            .collect();
        doc["events"] = json!([]);
        doc["acquisition"] = json!({"protocol":6,"ecu":"7E8","interrupted":true,"results":rows,
            "failure":"Vehicle protocol could not be identified","setup_events":[
                {"observed_at":"2026-12-07T12:00:00Z","command":"0100","text":"7E8 06 41 00 00 10 00 00\r","complete":true},
                {"observed_at":"2026-12-07T12:00:01Z","command":"ATDPN","text":"A","complete":false}]});
        let root = tempfile::tempdir().unwrap();
        let receipt = retain(
            root.path(),
            "owner",
            serde_json::from_value(doc.clone()).unwrap(),
        )
        .unwrap();
        assert_eq!(receipt["event_count"], 0);
        assert_eq!(receipt["first_observed_at"], "2026-12-07T12:00:00Z");
        assert_eq!(receipt["last_observed_at"], "2026-12-07T12:00:01Z");
        let id = receipt["capture_id"].as_str().unwrap();
        assert_eq!(
            inspect(root.path(), "owner", id).unwrap().unwrap()["capture"]["acquisition"],
            doc["acquisition"]
        );
        doc["acquisition"]["setup_events"][0]["command"] = json!("ATZ");
        doc["acquisition"]["setup_events"][0]["text"] = json!("ELM327 v1.5\r");
        assert!(validate(&serde_json::from_value(doc.clone()).unwrap()).is_ok());
        doc["acquisition"]["setup_events"][0]["command"] = json!("04");
        assert!(validate(&serde_json::from_value(doc).unwrap()).is_err());
    }
    #[test]
    fn discovery_claims_keep_quantities_unselected_and_listing_summaries_bounded() {
        let review: Value =
            serde_json::from_str(include_str!("../../diagnostics/standard-core-reviews.json"))
                .unwrap();
        let rows: Vec<_> = review["metrics"]
            .as_array()
            .unwrap()
            .iter()
            .map(|r| json!({"request":r["id"],"status":"not_attempted","event_index":null}))
            .collect();
        let mut doc = payload();
        doc["events"] = json!([]);
        doc["acquisition"] = json!({"protocol":null,"ecu":null,"interrupted":true,"results":rows,
            "setup_events":[{"observed_at":"2026-12-07T12:00:00Z","command":"ATD","text":"\u{000b}".repeat(8190)+"OK","complete":true},
                {"observed_at":"2026-12-07T12:00:00Z","command":"ATE0","text":"\u{000b}".repeat(8190)+"OK","complete":true},
                {"observed_at":"2026-12-07T12:00:00Z","command":"ATL0","text":"","complete":false}]});
        let root = tempfile::tempdir().unwrap();
        let mut id = String::new();
        for second in 0..6 {
            doc["vehicle"]["reference"] = json!(format!("attempt{second}"));
            let receipt = retain(
                root.path(),
                "owner",
                serde_json::from_value(doc.clone()).unwrap(),
            )
            .unwrap();
            id = receipt["capture_id"].as_str().unwrap().to_owned();
            assert_eq!(receipt["acquisition_claim"]["setup_event_count"], 3);
            assert!(receipt["acquisition_claim"].get("setup_events").is_none());
        }
        let listing = diagnostics::query_for_owner(
            Some(root.path()),
            &json!({"operation":"phone_captures","query":"","dataset":"","year":""}),
            "owner",
        )
        .unwrap();
        assert_eq!(listing["results"].as_array().unwrap().len(), 6);
        assert!(listing.to_string().len() < 64 * 1024);
        let detail = inspect(root.path(), "owner", &id).unwrap().unwrap();
        assert_eq!(
            detail["capture"]["acquisition"]["setup_events"][0]["text"],
            doc["acquisition"]["setup_events"][0]["text"]
        );
        doc["acquisition"]["interrupted"] = json!(false);
        doc["acquisition"]["protocol"] = json!(6);
        assert!(validate(&serde_json::from_value(doc.clone()).unwrap()).is_ok());
        doc["acquisition"]["results"][0]["status"] = json!("unsupported");
        assert!(validate(&serde_json::from_value(doc).unwrap()).is_err());
    }
    #[test]
    fn symlink_destinations_never_receive_capture_data() {
        let root = tempfile::tempdir().unwrap();
        let target = tempfile::tempdir().unwrap();
        std::os::unix::fs::symlink(target.path(), root.path().join("captures")).unwrap();
        assert!(
            retain(
                root.path(),
                "owner",
                serde_json::from_value(payload()).unwrap()
            )
            .is_err()
        );
        assert_eq!(std::fs::read_dir(target.path()).unwrap().count(), 0);
    }
}
