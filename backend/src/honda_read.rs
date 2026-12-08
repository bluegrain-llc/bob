//! Independently expressed selected Honda numeric facts. No adapter or OEM corpus.
use super::*;
use axum::extract::{Extension, Path as HttpPath};
use rusqlite::{Connection, OptionalExtension, params};
use serde_json::{Value, json};
use std::{os::unix::fs::PermissionsExt, path::Path};

const LEGACY: &[u8] = include_bytes!("../../diagnostics/honda-legacy-reviews.json");
const SUITE: &[u8] = include_bytes!("../../diagnostics/honda-evidence/selected-suite-facts.json");
const SUITE_REVIEW: &[u8] = include_bytes!("../../diagnostics/honda-suite-reviews.json");
const LIMITS: &str = "Bundled selected source facts over supplied bytes only. Legacy uses bundled facts; HDS rechecks local pinned source integrity. No source-code execution, vehicle connection, transport/session verification, installed engine/ECU/transmission binding, health verdict or AVR compiler equivalence. Request/reply association is a caller claim. Generic emissions access does not establish CVT access.";

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct Reading {
    recipe_id: String,
    request_hex: String,
    reply_hex: String,
    rpm_variant: Option<String>,
    protocol: Option<u8>,
    converter_id: Option<u64>,
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Query {
    recipe_id: Option<String>,
    request_hex: Option<String>,
    reply_hex: Option<String>,
    rpm_variant: Option<String>,
    protocol: Option<u8>,
    capture_id: Option<String>,
    converter_id: Option<u64>,
}
#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct VehicleClaim {
    reference: String,
    dataset: String,
    year: u16,
    engine: String,
    controller: String,
    transmission: String,
}
#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
pub(super) struct Capture {
    schema_version: u8,
    id: String,
    observed_at: String,
    origin: String,
    vehicle_claim: VehicleClaim,
    reading: Reading,
}
fn unavailable() -> ApiError {
    ApiError::new(
        StatusCode::SERVICE_UNAVAILABLE,
        "honda_capture_unavailable",
        "Honda capture could not be read or retained. Keep the original and retry",
    )
}
fn hash(value: &[u8]) -> String {
    format!("{:x}", Sha256::digest(value))
}
fn hex(value: &[u8]) -> String {
    value.iter().map(|b| format!("{b:02X}")).collect()
}
#[cfg(test)]
pub(super) fn test_bytes(value: &str) -> Vec<u8> {
    bytes(value, 4096).unwrap()
}
fn bytes(value: &str, max: usize) -> Result<Vec<u8>, ApiError> {
    if value.is_empty()
        || !value.len().is_multiple_of(2)
        || value.len() > max * 2
        || !value.bytes().all(|b| b.is_ascii_hexdigit())
    {
        return Err(ApiError::invalid());
    }
    (0..value.len())
        .step_by(2)
        .map(|i| u8::from_str_radix(&value[i..i + 2], 16).map_err(|_| ApiError::invalid()))
        .collect()
}
fn calculate(eq: &str, raw: u32) -> Result<f64, ApiError> {
    let x = i128::from(raw);
    let n = match eq {
        "identity" => raw as f64,
        "word_div4" => (raw / 4) as f64,
        "reciprocal_1875000" => (1875000 / (raw + 1)) as f64,
        "temperature_polynomial" => {
            // Exact decimal coefficients with common 10^16 denominator; truncate toward zero.
            let coefficients = [
                1550414900000000000_i128,
                -30414878000000000,
                395218500000000,
                -2938391300000,
                10792568000,
                -15618437,
            ];
            (coefficients.iter().rev().fold(0_i128, |v, c| v * x + c) / 10000000000000000) as f64
        }
        "pressure_0716_minus5" => ((716 * x - 5000) / 1000) as f64,
        "minus24_div2" => ((x - 24) / 2) as f64,
        "div51_3" => (raw as f64) * 10.0 / 513.0,
        "div10_45" => (raw as f64) * 100.0 / 1045.0,
        "integer_trim" => ((x / 128 - 1) * 100) as f64,
        "word_div250" => (raw / 250) as f64,
        "minus24_div4" => ((x - 24) / 4) as f64,
        "div2_55_trunc" => ((100 * x) / 255) as f64,
        "integer_div51" => (raw / 51) as f64,
        _ => return Err(unavailable()),
    };
    Ok(n)
}
fn inspect(source_root: Option<&Path>, q: &Reading) -> Result<Value, ApiError> {
    if q.recipe_id.len() > honda_suite_read::MAX_RECIPE_BYTES {
        return Err(ApiError::invalid());
    }
    let request = bytes(&q.request_hex, 5)?;
    let reply = bytes(&q.reply_hex, 4096)?;
    let legacy: Value = serde_json::from_slice(LEGACY).map_err(|_| unavailable())?;

    let mut result = json!({"recipe_id":q.recipe_id,"request_hex":hex(&request),"reply_hex":hex(&reply),
        "status":"raw_reply_held","metrics":[],"blocked_reasons":[],"selected_value":null,
        "installed_identity_binding":null,"healthy_assessment":null,"live_vehicle_connection":false,
        "request_response_association":"caller_claim","limits":LIMITS,
        "decoder":{"id":"native_honda_selected_v1","implementation_sha256":hash(include_bytes!("honda_read.rs")),
          "suite_implementation_sha256":hash(include_bytes!("honda_suite_read.rs")),"legacy_review_sha256":hash(LEGACY),"suite_facts_sha256":hash(SUITE),"suite_review_sha256":hash(SUITE_REVIEW)}});
    if let Some(row) = q.recipe_id.strip_prefix("proprietary9600:") {
        let row: u8 = row.parse().map_err(|_| ApiError::invalid())?;
        if ![0, 16, 32, 48].contains(&row)
            || q.recipe_id != format!("proprietary9600:{row}")
            || q.protocol.is_some()
            || q.converter_id.is_some()
            || !matches!(
                q.rpm_variant.as_deref(),
                Some("source_obd1" | "source_obd2")
            )
        {
            return Err(ApiError::invalid());
        }
        if request.len() != 5
            || request[..4] != [32, 5, row, 16]
            || request.iter().map(|v| *v as u32).sum::<u32>() % 256 != 0
        {
            return Err(ApiError::invalid());
        }
        if reply.len() > 19 {
            return Err(ApiError::invalid());
        }
        result["source"] = json!({"repository":legacy["repository"],"commit":legacy["commit"],"source_hashes":legacy["hashes"],"reuse":legacy["reuse"]});
        result["family"] = json!("proprietary9600");
        result["rpm_variant"] = json!(q.rpm_variant);
        result["arithmetic_model"] =
            json!("exact_rational_source_integer_steps_with_f64_fraction_output_not_AVR_emulation");
        let mut blocked = vec![];
        if reply.len() != 19 {
            blocked.push("reply_length_mismatch");
        }
        if reply.get(..2) != Some(&[0, 19][..]) {
            blocked.push("reply_header_or_declared_length_mismatch");
        }
        if reply.iter().map(|v| *v as u32).sum::<u32>() % 256 != 0 {
            blocked.push("reply_checksum_mismatch");
        }
        result["blocked_reasons"] = json!(blocked);
        if !blocked.is_empty() {
            return Ok(result);
        }
        let mut metrics = vec![];
        for m in legacy["metrics"].as_array().ok_or_else(unavailable)? {
            if m["row"] != row
                || (!m["rpm_variant"].is_null()
                    && m["rpm_variant"].as_str() != q.rpm_variant.as_deref())
            {
                continue;
            }
            let offset = m["data_offset"].as_u64().ok_or_else(unavailable)? as usize + 2;
            let width = m["width"].as_u64().ok_or_else(unavailable)? as usize;
            let raw_bytes = reply.get(offset..offset + width).ok_or_else(unavailable)?;
            let raw = raw_bytes
                .iter()
                .fold(0_u32, |v, b| (v << 8) | u32::from(*b));
            let eq = m["equation"].as_str().ok_or_else(unavailable)?;
            let mut held = vec![];
            if width == 2 && raw > 32767 {
                held.push("avr16_signed_intermediate_overflow_not_emulated");
            }
            if eq == "reciprocal_1875000" && (raw == 32767 || 1875000 / (raw + 1) > 32767) {
                held.push("avr16_reciprocal_intermediate_or_result_overflow_not_emulated");
            }
            if m["unit"].is_null() {
                held.push("missing_engineering_unit");
            }
            let value = if held.is_empty() {
                json!({"value":calculate(eq,raw)?,"unit":m["unit"]})
            } else {
                Value::Null
            };
            metrics.push(json!({"id":m["id"],"raw_hex":hex(raw_bytes),"raw_integer":raw,"equation":eq,"value_candidate":value,
                "source_issues":m["source_issues"],"blocked_reasons":held,"status":if value.is_null(){"raw_channel_held"}else{"source_numeric_candidate"}}));
        }
        result["metrics"] = json!(metrics);
        result["status"] = json!("source_row_interpreted");
    } else {
        if q.rpm_variant.is_some() {
            return Err(ApiError::invalid());
        }
        let suite = honda_suite_read::inspect(
            source_root,
            &q.recipe_id,
            q.protocol.ok_or_else(ApiError::invalid)?,
            &request,
            &reply,
            q.converter_id,
        )?;
        result["source"] = suite["source"].clone();
        result["family"] = suite["family"].clone();
        result["status"] = suite["status"].clone();
        result["blocked_reasons"] = suite["blocked_reasons"].clone();
        if suite.get("negative_response_code").is_some() {
            result["negative_response_code"] = suite["negative_response_code"].clone();
        }
        if suite.get("raw").is_some() {
            result["metrics"] = json!([{"id":suite["symbol"],"raw_integer":suite["raw"],"layout":suite["layout"],"conversion":suite["conversion"],
                "value_candidate":suite["decoded"],"blocked_reasons":suite["blocked_reasons"],"status":suite["status"]}]);
        }
        result["suite_interpretation"] = suite;
    }

    Ok(result)
}
fn valid_id(id: &str) -> bool {
    Uuid::parse_str(id).is_ok_and(|u| u.to_string() == id)
}
fn label(s: &str, max: usize) -> bool {
    !s.trim().is_empty() && s.len() <= max && !s.chars().any(char::is_control)
}
fn open(root: &Path, write: bool) -> Result<Connection, ApiError> {
    if write {
        std::fs::create_dir_all(root).map_err(|_| unavailable())?;
    }
    // Reject symlink ancestors as well as the immediate file/directory.
    if root
        .ancestors()
        .any(|p| std::fs::symlink_metadata(p).is_ok_and(|m| m.file_type().is_symlink()))
    {
        return Err(unavailable());
    }
    let path = root.join("honda-captures.sqlite3");
    if std::fs::symlink_metadata(&path).is_ok_and(|m| m.file_type().is_symlink()) {
        return Err(unavailable());
    }
    let db = if write {
        std::fs::set_permissions(root, std::fs::Permissions::from_mode(0o700))
            .map_err(|_| unavailable())?;
        let db = Connection::open(&path).map_err(|_| unavailable())?;
        std::fs::set_permissions(&path, std::fs::Permissions::from_mode(0o600))
            .map_err(|_| unavailable())?;
        db.execute_batch("CREATE TABLE IF NOT EXISTS honda_captures(owner TEXT NOT NULL,id TEXT NOT NULL,digest TEXT NOT NULL,document TEXT NOT NULL,PRIMARY KEY(owner,id))").map_err(|_|unavailable())?;
        db
    } else {
        Connection::open_with_flags(path, rusqlite::OpenFlags::SQLITE_OPEN_READ_ONLY)
            .map_err(|_| unavailable())?
    };
    db.busy_timeout(Duration::from_secs(2))
        .map_err(|_| unavailable())?;
    Ok(db)
}
fn capture(
    source_root: Option<&Path>,
    root: &Path,
    owner: &str,
    id: &str,
) -> Result<Value, ApiError> {
    if !valid_id(id) {
        return Err(ApiError::invalid());
    }
    let db = open(root, false)?;
    let item: Option<(String, String)> = db
        .query_row(
            "SELECT document,digest FROM honda_captures WHERE owner=? AND id=?",
            params![owner, id],
            |r| Ok((r.get(0)?, r.get(1)?)),
        )
        .optional()
        .map_err(|_| unavailable())?;
    let (raw, digest) = item.ok_or_else(|| {
        ApiError::new(
            StatusCode::NOT_FOUND,
            "honda_capture_not_found",
            "Honda capture not found",
        )
    })?;
    if raw.len() > 16384 || hash(raw.as_bytes()) != digest {
        return Err(unavailable());
    }
    let c: Capture = serde_json::from_str(&raw).map_err(|_| unavailable())?;
    Ok(
        json!({"capture":serde_json::to_value(&c).map_err(|_|unavailable())?,"capture_sha256":digest,"interpretation":inspect(source_root, &c.reading)?,"vehicle_claim_verified":false,"limits":LIMITS}),
    )
}
pub(super) fn query(
    source_root: Option<&Path>,
    root: &Path,
    owner: &str,
    args: &Value,
) -> Result<Value, ApiError> {
    let fields = args.as_object().ok_or_else(ApiError::invalid)?;
    if fields.len() != 7
        || [
            "recipe_id",
            "request_hex",
            "reply_hex",
            "rpm_variant",
            "protocol",
            "capture_id",
            "converter_id",
        ]
        .iter()
        .any(|k| !fields.contains_key(*k))
    {
        return Err(ApiError::invalid());
    }
    if args["recipe_id"]
        .as_str()
        .is_some_and(|r| r.len() > honda_suite_read::MAX_RECIPE_BYTES)
    {
        return Err(ApiError::invalid());
    }
    let q: Query = serde_json::from_value(args.clone()).map_err(|_| ApiError::invalid())?;
    if let Some(id) = q.capture_id {
        if q.recipe_id.is_some()
            || q.request_hex.is_some()
            || q.reply_hex.is_some()
            || q.rpm_variant.is_some()
            || q.protocol.is_some()
            || q.converter_id.is_some()
        {
            return Err(ApiError::invalid());
        }
        return capture(source_root, root, owner, &id);
    }
    inspect(
        source_root,
        &Reading {
            recipe_id: q.recipe_id.ok_or_else(ApiError::invalid)?,
            request_hex: q.request_hex.ok_or_else(ApiError::invalid)?,
            reply_hex: q.reply_hex.ok_or_else(ApiError::invalid)?,
            rpm_variant: q.rpm_variant,
            protocol: q.protocol,
            converter_id: q.converter_id,
        },
    )
}
fn retain(
    source_root: Option<&Path>,
    root: &Path,
    owner: &str,
    c: Capture,
) -> Result<Value, ApiError> {
    let v = &c.vehicle_claim;
    if c.schema_version != 1
        || !valid_id(&c.id)
        || c.observed_at.len() > 40
        || chrono::DateTime::parse_from_rfc3339(&c.observed_at).is_err()
        || !matches!(c.origin.as_str(), "generated" | "owner_supplied_unverified")
        || !["Honda-Civic", "Honda-CR-V"].contains(&v.dataset.as_str())
        || !(2000..=2026).contains(&v.year)
        || !label(&v.reference, 64)
        || [&v.engine, &v.controller, &v.transmission]
            .iter()
            .any(|s| !label(s, 128))
    {
        return Err(ApiError::invalid());
    }
    inspect(source_root, &c.reading)?;
    let raw = serde_json::to_string(&c).map_err(|_| ApiError::invalid())?;
    if raw.len() > 16384 {
        return Err(ApiError::invalid());
    }
    let db = open(root, true)?;
    let digest = hash(raw.as_bytes());
    db.execute(
        "INSERT INTO honda_captures VALUES(?,?,?,?) ON CONFLICT(owner,id) DO NOTHING",
        params![owner, c.id, digest, raw],
    )
    .map_err(|_| unavailable())?;
    let existing: String = db
        .query_row(
            "SELECT digest FROM honda_captures WHERE owner=? AND id=?",
            params![owner, c.id],
            |r| r.get(0),
        )
        .map_err(|_| unavailable())?;
    if existing != digest {
        return Err(ApiError::new(
            StatusCode::CONFLICT,
            "honda_capture_conflict",
            "This capture ID already has different evidence. Keep the original and use a new ID",
        ));
    }
    capture(source_root, root, owner, &c.id)
}
pub(super) async fn submit(
    State(s): State<AppState>,
    Extension(auth): Extension<conversation::Identity>,
    Json(c): Json<Capture>,
) -> Result<Json<Value>, ApiError> {
    tokio::task::spawn_blocking(move || {
        retain(
            s.config.diagnostics_root.as_deref(),
            &s.config.diagnostics_data_root(),
            &auth.0,
            c,
        )
    })
    .await
    .map_err(|_| unavailable())?
    .map(Json)
}
pub(super) async fn get(
    State(s): State<AppState>,
    Extension(auth): Extension<conversation::Identity>,
    HttpPath(id): HttpPath<String>,
) -> Result<Json<Value>, ApiError> {
    tokio::task::spawn_blocking(move || {
        capture(
            s.config.diagnostics_root.as_deref(),
            &s.config.diagnostics_data_root(),
            &auth.0,
            &id,
        )
    })
    .await
    .map_err(|_| unavailable())?
    .map(Json)
}

#[cfg(test)]
mod tests {
    use super::*;
    fn inspect(q: &Reading) -> Result<Value, ApiError> {
        super::inspect(None, q)
    }
    fn retain(root: &Path, owner: &str, c: Capture) -> Result<Value, ApiError> {
        super::retain(None, root, owner, c)
    }
    fn capture(root: &Path, owner: &str, id: &str) -> Result<Value, ApiError> {
        super::capture(None, root, owner, id)
    }
    fn query(root: &Path, owner: &str, args: &Value) -> Result<Value, ApiError> {
        super::query(None, root, owner, args)
    }
    fn legacy(row: u8, data: [u8; 16], variant: &str) -> Reading {
        let mut request = vec![32, 5, row, 16];
        request.push(0_u8.wrapping_sub(request.iter().fold(0_u8, |v, b| v.wrapping_add(*b))));
        let mut reply = vec![0, 19];
        reply.extend(data);
        reply.push(0_u8.wrapping_sub(reply.iter().fold(0_u8, |v, b| v.wrapping_add(*b))));
        Reading {
            recipe_id: format!("proprietary9600:{row}"),
            request_hex: hex(&request),
            reply_hex: hex(&reply),
            rpm_variant: Some(variant.into()),
            protocol: None,
            converter_id: None,
        }
    }
    fn capture_payload() -> Value {
        json!({"schema_version":1,"id":"06af77ec-8842-4b47-9ec3-f9041747f365","observed_at":"2026-12-08T01:00:00Z","origin":"generated",
            "vehicle_claim":{"reference":"test-car","dataset":"Honda-Civic","year":2000,"engine":"unknown","controller":"unknown","transmission":"unknown"},
            "reading":serde_json::to_value(legacy(32,[127;16],"source_obd2")).unwrap()})
    }
    #[test]
    fn every_temperature_byte_matches_independent_decimal_oracle_and_integer_bugs_remain() {
        let oracle: Value = serde_json::from_slice(include_bytes!(
            "../../diagnostics/honda-evidence/temperature-oracle.json"
        ))
        .unwrap();
        for x in 0..=255 {
            assert_eq!(
                calculate("temperature_polynomial", x).unwrap(),
                oracle["values"][x as usize].as_f64().unwrap()
            );
            assert_eq!(
                calculate("integer_trim", x).unwrap(),
                if x < 128 { -100.0 } else { 0.0 }
            );
            let out = inspect(&legacy(32, [x as u8; 16], "source_obd2")).unwrap();
            assert_eq!(
                out["metrics"][0]["value_candidate"]["value"],
                calculate("integer_trim", x).unwrap()
            );
        }
        assert_eq!(calculate("minus24_div2", 23).unwrap(), 0.0);
        assert_eq!(calculate("pressure_0716_minus5", 0).unwrap(), -5.0);
        assert_eq!(calculate("div2_55_trunc", 255).unwrap(), 100.0);
    }
    #[test]
    fn exact_legacy_frames_rpm_overflow_missing_units_and_unknown_association_stay_visible() {
        let mut data = [0; 16];
        data[..3].copy_from_slice(&[0x1a, 0xf8, 42]);
        for (variant, rpm) in [("source_obd1", 271), ("source_obd2", 1726)] {
            let out = inspect(&legacy(0, data, variant)).unwrap();
            assert_eq!(
                out["metrics"][0]["value_candidate"]["value"]
                    .as_f64()
                    .unwrap(),
                f64::from(rpm)
            );
            assert_eq!(
                out["metrics"][1]["value_candidate"]["value"]
                    .as_f64()
                    .unwrap(),
                42.0
            );
            assert!(out["selected_value"].is_null());
            assert!(out["installed_identity_binding"].is_null());
        }
        for word in [0_u16, 32767, 32768, 65535] {
            data[..2].copy_from_slice(&word.to_be_bytes());
            assert!(
                inspect(&legacy(0, data, "source_obd1")).unwrap()["metrics"][0]["value_candidate"]
                    .is_null()
            );
        }
        assert!(inspect(&legacy(48,[255;16],"source_obd2")).unwrap()["metrics"][0]["value_candidate"].is_null());
        let mut q = legacy(16, [0; 16], "source_obd2");
        q.reply_hex = "0013".into();
        let out = inspect(&q).unwrap();
        assert_eq!(out["metrics"], json!([]));
        assert_ne!(out["blocked_reasons"], json!([]));
        for reply in [
            "011300000000000000000000000000000000EC",
            "001200000000000000000000000000000000EE",
            "00130000000000000000000000000000000000",
        ] {
            q.reply_hex = reply.into();
            assert_eq!(inspect(&q).unwrap()["status"], "raw_reply_held");
        }
        for command in ["2108", "2208", "2408", "2005401090", "20051010AA"] {
            q.request_hex = command.into();
            assert!(inspect(&q).is_err());
        }
    }
    #[test]
    fn owner_captures_retry_immutably_keep_raw_and_reject_tampering_and_foreign_queries() {
        let dir = tempfile::tempdir().unwrap();
        let payload = capture_payload();
        let first = retain(
            dir.path(),
            "alice",
            serde_json::from_value(payload.clone()).unwrap(),
        )
        .unwrap();
        assert_eq!(
            first,
            retain(
                dir.path(),
                "alice",
                serde_json::from_value(payload.clone()).unwrap()
            )
            .unwrap()
        );
        assert_eq!(first["capture"], payload);
        assert_eq!(first["vehicle_claim_verified"], false);
        let id = payload["id"].as_str().unwrap();
        assert!(capture(dir.path(), "bob", id).is_err());
        let mut changed = payload.clone();
        changed["vehicle_claim"]["engine"] = json!("different");
        assert!(
            retain(
                dir.path(),
                "alice",
                serde_json::from_value(changed).unwrap()
            )
            .is_err()
        );
        let mut args = json!({"recipe_id":null,"request_hex":null,"reply_hex":null,"rpm_variant":null,"protocol":null,"converter_id":null,"capture_id":id});
        assert_eq!(query(dir.path(), "alice", &args).unwrap(), first);
        args["owner"] = json!("alice");
        assert!(query(dir.path(), "bob", &args).is_err());
        let db = open(dir.path(), true).unwrap();
        db.execute("UPDATE honda_captures SET document='{}'", [])
            .unwrap();
        assert!(capture(dir.path(), "alice", id).is_err());
    }
    #[test]
    fn capture_and_tool_schemas_never_accept_implicit_source_or_effects() {
        let dir = tempfile::tempdir().unwrap();
        let q = legacy(0, [0; 16], "source_obd2");
        let mut args = serde_json::to_value(q).unwrap();
        args["capture_id"] = Value::Null;
        assert!(query(dir.path(), "alice", &args).is_ok());
        for (key, value) in [
            ("rpm_variant", json!(null)),
            ("protocol", json!(6)),
            ("recipe_id", json!("proprietary9600:00")),
            ("execute", json!(true)),
            ("capture_id", json!("../bad")),
        ] {
            let mut bad = args.clone();
            bad[key] = value;
            assert!(query(dir.path(), "alice", &bad).is_err());
        }
        let mut c = capture_payload();
        c["vehicle_claim"]["year"] = json!(1999);
        assert!(retain(dir.path(), "alice", serde_json::from_value(c).unwrap()).is_err());
        let target = tempfile::tempdir().unwrap();
        let link = dir.path().join("link");
        std::os::unix::fs::symlink(target.path(), &link).unwrap();
        assert!(
            retain(
                &link,
                "alice",
                serde_json::from_value(capture_payload()).unwrap()
            )
            .is_err()
        );
    }
}
