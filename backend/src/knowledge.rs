//! Immutable car-knowledge objects and private, idempotent package issue reports.
use super::*;
use axum::extract::{Extension, Path};
use rusqlite::{OptionalExtension, params};
use serde_json::{Value, json};
use std::path::Path as FsPath;

const OBJECT_LIMIT: u64 = 8 * 1024 * 1024;
const REPORT_LIMIT: usize = 16 * 1024;

fn unavailable() -> ApiError {
    ApiError::new(
        StatusCode::SERVICE_UNAVAILABLE,
        "knowledge_unavailable",
        "Car knowledge is unavailable or failed verification. Saved knowledge remains available on your phone",
    )
}
pub(super) fn hash(bytes: &[u8]) -> String {
    format!("{:x}", Sha256::digest(bytes))
}
fn digest(value: &str) -> bool {
    value.len() == 64
        && value
            .bytes()
            .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
}
pub(super) fn storage_root(config: &Config) -> PathBuf {
    config.work_root.with_extension("knowledge")
}
fn root(s: &AppState) -> Result<PathBuf, ApiError> {
    Ok(storage_root(&s.config))
}
fn save(path: &FsPath, bytes: &[u8]) -> Result<(), ApiError> {
    use std::io::Write;
    let parent = path.parent().ok_or_else(unavailable)?;
    std::fs::create_dir_all(parent).map_err(|_| unavailable())?;
    let mut temporary = tempfile::NamedTempFile::new_in(parent).map_err(|_| unavailable())?;
    temporary.write_all(bytes).map_err(|_| unavailable())?;
    temporary.as_file().sync_all().map_err(|_| unavailable())?;
    temporary.persist(path).map_err(|_| unavailable())?;
    Ok(())
}
// A stable publication registry survives immutable catalog releases. Sequence
// numbers belong to this deployment, rather than resetting in each source pack.
fn publish(config: &Config) -> Result<PathBuf, ApiError> {
    static PUBLISH: std::sync::Mutex<()> = std::sync::Mutex::new(());
    let _guard = PUBLISH.lock().map_err(|_| unavailable())?;
    let target = storage_root(config);
    let Some(source) = config
        .diagnostics_root
        .as_ref()
        .map(|p| p.join("knowledge"))
    else {
        return Ok(target);
    };
    if !source.join("catalog.json").exists() {
        return Ok(target);
    }
    let bytes = core_readings::read(&source.join("catalog.json"), None, 2 * 1024 * 1024)?;
    let doc: Value = serde_json::from_slice(&bytes).map_err(|_| unavailable())?;
    let entries = doc["packages"]
        .as_array()
        .filter(|rows| !rows.is_empty() && rows.len() <= 50000)
        .ok_or_else(unavailable)?;
    if doc["schema_version"] != 1 {
        return Err(unavailable());
    }
    let old: Value = if target.join("catalog.json").exists() {
        serde_json::from_slice(&core_readings::read(
            &target.join("catalog.json"),
            None,
            2 * 1024 * 1024,
        )?)
        .map_err(|_| unavailable())?
    } else {
        Value::Null
    };
    if old["packages"] == doc["packages"] {
        return Ok(target);
    }
    let mut copied = std::collections::HashSet::new();
    let mut selectors = std::collections::HashSet::new();
    for entry in entries {
        let sha = entry["sha256"]
            .as_str()
            .filter(|s| digest(s))
            .ok_or_else(unavailable)?;
        let m = manifest(&source, sha)?;
        if m["dataset"] != entry["dataset"]
            || m["year"] != entry["year"]
            || !selectors.insert((m["dataset"].to_string(), m["year"].to_string()))
        {
            return Err(unavailable());
        }
        let mut members = vec![entry];
        members.extend(m["components"].as_array().unwrap());
        let mut total = 0u64;
        let mut measured = std::collections::HashSet::new();
        for member in members {
            let sha = member["sha256"]
                .as_str()
                .filter(|s| digest(s))
                .ok_or_else(unavailable)?;
            let length = member["bytes"]
                .as_u64()
                .filter(|n| (1..=OBJECT_LIMIT).contains(n))
                .ok_or_else(unavailable)?;
            if measured.insert(sha) {
                total += length;
            }
            if total > 64 * 1024 * 1024 {
                return Err(unavailable());
            }
            if copied.insert(sha.to_owned()) {
                let data = core_readings::read(
                    &source.join("objects").join(format!("{sha}.json")),
                    Some(sha),
                    OBJECT_LIMIT,
                )?;
                if data.len() as u64 != length {
                    return Err(unavailable());
                }
                save(&target.join("objects").join(format!("{sha}.json")), &data)?;
            }
        }
    }
    if core_readings::read(&source.join("catalog.json"), None, 2 * 1024 * 1024)? != bytes {
        return Err(unavailable());
    }
    let sequence = old["sequence"]
        .as_u64()
        .unwrap_or(0)
        .checked_add(1)
        .ok_or_else(unavailable)?;
    let published = json!({"schema_version":1,"sequence":sequence,"packages":entries});
    save(
        &target.join("catalog.json"),
        &serde_json::to_vec(&published).map_err(|_| unavailable())?,
    )?;
    Ok(target)
}
pub(super) fn object(root: &FsPath, sha: &str) -> Result<Value, ApiError> {
    if !digest(sha) {
        return Err(ApiError::invalid());
    }
    let bytes = core_readings::read(
        &root.join("objects").join(format!("{sha}.json")),
        Some(sha),
        OBJECT_LIMIT,
    )?;
    serde_json::from_slice(&bytes).map_err(|_| unavailable())
}
pub(super) fn manifest(root: &FsPath, sha: &str) -> Result<Value, ApiError> {
    let doc = object(root, sha)?;
    if doc["schema_version"] != 1
        || doc["kind"] != "car_manifest"
        || doc["reader_version"] != 1
        || !doc["dataset"].as_str().is_some_and(vehicles::valid_dataset)
        || !doc["year"]
            .as_u64()
            .is_some_and(|y| (2000..=2099).contains(&y))
        || !doc["components"]
            .as_array()
            .is_some_and(|rows| !rows.is_empty() && rows.len() <= 256)
    {
        return Err(unavailable());
    }
    Ok(doc)
}
pub(super) fn core(root: &FsPath, package: &str) -> Result<Value, ApiError> {
    let m = manifest(root, package)?;
    let rows: Vec<_> = m["components"]
        .as_array()
        .unwrap()
        .iter()
        .filter(|r| r["kind"] == "standard_core")
        .collect();
    if rows.len() != 1 {
        return Err(unavailable());
    }
    let doc = object(root, rows[0]["sha256"].as_str().ok_or_else(unavailable)?)?;
    if doc["kind"] != "standard_core" {
        return Err(unavailable());
    }
    Ok(doc["data"].clone())
}
pub(super) fn interpret(core: &Value, request: &str, payload: &[u8]) -> Result<Value, ApiError> {
    let review_text = core["review_json"].as_str().ok_or_else(unavailable)?;
    let source_text = core["source_json"].as_str().ok_or_else(unavailable)?;
    let review: Value = serde_json::from_str(review_text).map_err(|_| unavailable())?;
    let source: Value = serde_json::from_str(source_text).map_err(|_| unavailable())?;
    if review["sources"]["obdb"]["hashes"]["default.json"] != hash(source_text.as_bytes())
        || review["sources"]["obdb"]["hashes"]["LICENSE"]
            != hash(core["license"].as_str().ok_or_else(unavailable)?.as_bytes())
    {
        return Err(unavailable());
    }
    let rows: Vec<_> = review["metrics"]
        .as_array()
        .ok_or_else(unavailable)?
        .iter()
        .filter(|r| r["id"] == request)
        .collect();
    if rows.len() != 1 || !core_readings::Snapshot::selected(request) {
        return Err(unavailable());
    }
    let row = rows[0];
    let width = row["byte_width"]
        .as_u64()
        .filter(|w| (1..=2).contains(w))
        .ok_or_else(unavailable)? as usize;
    let pid = u8::from_str_radix(request.get(2..).ok_or_else(unavailable)?, 16)
        .map_err(|_| unavailable())?;
    if payload.len() != width + 2 || payload[..2] != [0x41, pid] {
        return Err(unavailable());
    }
    let pointer = row["pointer"].as_str().ok_or_else(unavailable)?;
    let signal = source.pointer(pointer).ok_or_else(unavailable)?;
    let fmt = signal["fmt"].as_object().ok_or_else(unavailable)?;
    if signal["id"] != row["signal_id"]
        || fmt.get("len").and_then(Value::as_u64) != Some((width * 8) as u64)
        || fmt.get("bix").and_then(Value::as_u64).unwrap_or(0) != 0
        || fmt.get("unit") != Some(&row["expected_source_unit"])
        || fmt.keys().any(|k| {
            ![
                "len", "bix", "unit", "mul", "div", "add", "min", "max", "nullmin", "nullmax",
            ]
            .contains(&k.as_str())
        })
    {
        return Err(unavailable());
    }
    let number = |key: &str, default: f64| -> Result<f64, ApiError> {
        fmt.get(key).map_or(Ok(default), |v| {
            v.as_f64().filter(|n| n.is_finite()).ok_or_else(unavailable)
        })
    };
    let raw = payload[2..]
        .iter()
        .fold(0u32, |n, b| n * 256 + u32::from(*b));
    let div = number("div", 1.0)?;
    if div == 0.0 {
        return Err(unavailable());
    }
    let value = f64::from(raw) * number("mul", 1.0)? / div + number("add", 0.0)?;
    if !value.is_finite() {
        return Err(unavailable());
    }
    let null = fmt.contains_key("nullmin") && value <= number("nullmin", 0.0)?
        || fmt.contains_key("nullmax") && value >= number("nullmax", 0.0)?;
    let outside = fmt.contains_key("min") && value < number("min", 0.0)?
        || fmt.contains_key("max") && value > number("max", 0.0)?;
    Ok(
        json!({"value":if null {Value::Null} else {json!(value)},"unit":row["expected_source_unit"],
        "status":if null {"source_null"} else if outside {"outside_source_encoding_range"} else {"decoded"},
        "source_issue_ids":row["source_issue_ids"]}),
    )
}
pub(super) fn routes() -> Router<AppState> {
    Router::new()
        .route("/v1/knowledge/catalog", get(catalog))
        .route("/v1/knowledge/objects/{sha}", get(download))
        .route("/v1/knowledge/reports", get(reports).post(report))
        .route("/v1/knowledge/reports/{id}", get(report_detail))
        .layer(DefaultBodyLimit::max(REPORT_LIMIT))
}
async fn catalog(State(s): State<AppState>) -> Result<Response, ApiError> {
    tokio::task::spawn_blocking(move || {
        let root = publish(&s.config)?;
        let bytes = core_readings::read(&root.join("catalog.json"), None, 2 * 1024 * 1024)?;
        let doc: Value = serde_json::from_slice(&bytes).map_err(|_| unavailable())?;
        if doc["schema_version"] != 1
            || doc["sequence"].as_u64().is_none_or(|s| s == 0)
            || !doc["packages"].is_array()
        {
            return Err(unavailable());
        }
        Ok((
            [
                ("content-type", "application/json"),
                ("cache-control", "no-cache"),
            ],
            bytes,
        )
            .into_response())
    })
    .await
    .map_err(|_| unavailable())?
}
async fn download(
    State(s): State<AppState>,
    Path(sha): Path<String>,
) -> Result<Response, ApiError> {
    if !digest(&sha) {
        return Err(ApiError::invalid());
    }
    let root = root(&s)?;
    tokio::task::spawn_blocking(move || {
        let bytes = core_readings::read(
            &root.join("objects").join(format!("{sha}.json")),
            Some(&sha),
            OBJECT_LIMIT,
        )?;
        Ok((
            [
                ("content-type", "application/json"),
                ("cache-control", "private, max-age=31536000, immutable"),
            ],
            bytes,
        )
            .into_response())
    })
    .await
    .map_err(|_| unavailable())?
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct Report {
    schema_version: u8,
    id: Uuid,
    created_at: String,
    origin: String,
    dataset: String,
    year: u16,
    package_sha256: Option<String>,
    component_sha256: Option<String>,
    summary: String,
    details: String,
}
fn valid_text(s: &str, max: usize, required: bool) -> bool {
    (!required || !s.trim().is_empty())
        && s.len() <= max
        && !s.chars().any(|c| c.is_control() && c != '\n' && c != '\t')
}
pub(super) fn validate_tool(name: &str, args: &Value) -> Result<(), ApiError> {
    let fields = args.as_object().ok_or_else(ApiError::invalid)?;
    if name == "knowledge.query" {
        if fields.len() != 3
            || !args["section"].as_str().is_some_and(|s| {
                [
                    "manifest",
                    "definitions",
                    "references",
                    "vehicle",
                    "engine",
                    "transmission",
                    "ecu",
                    "manufacturer",
                ]
                .contains(&s)
            })
            || args["offset"].as_u64().is_none_or(|n| n > 100000)
            || !args["query"]
                .as_str()
                .is_some_and(|s| valid_text(s, 256, false))
        {
            return Err(ApiError::invalid());
        }
    } else {
        if fields.len() != 6
            || [
                "operation",
                "report_id",
                "component_sha256",
                "summary",
                "details",
            ]
            .iter()
            .any(|k| !args[*k].is_string())
        {
            return Err(ApiError::invalid());
        }
        // Six fields include a reserved explicit review flag; only the app's
        // saved draft and the actual user phrase authorize a submission.
        if !args["reviewed"].is_boolean() {
            return Err(ApiError::invalid());
        }
        match args["operation"].as_str() {
            Some("draft")
                if args["summary"]
                    .as_str()
                    .is_some_and(|s| valid_text(s, 512, true))
                    && args["details"]
                        .as_str()
                        .is_some_and(|s| valid_text(s, 8192, false))
                    && args["component_sha256"]
                        .as_str()
                        .is_some_and(|s| s.is_empty() || digest(s)) => {}
            Some("submit")
                if args["report_id"]
                    .as_str()
                    .is_some_and(|s| Uuid::parse_str(s).is_ok())
                    && args["reviewed"] == true => {}
            Some("list") => {}
            _ => return Err(ApiError::invalid()),
        }
    }
    Ok(())
}
fn report_db(s: &AppState) -> Result<std::sync::MutexGuard<'_, rusqlite::Connection>, ApiError> {
    let db = s.store.0.lock().map_err(|_| unavailable())?;
    db.execute_batch("CREATE TABLE IF NOT EXISTS knowledge_reports(owner TEXT NOT NULL,id TEXT NOT NULL,document TEXT NOT NULL,PRIMARY KEY(owner,id));").map_err(|_| unavailable())?;
    Ok(db)
}
async fn report(
    State(s): State<AppState>,
    Extension(owner): Extension<conversation::Identity>,
    Json(r): Json<Report>,
) -> Result<Json<Value>, ApiError> {
    if r.schema_version != 1
        || !vehicles::valid_dataset(&r.dataset)
        || !(2000..=2099).contains(&r.year)
        || r.created_at.len() > 40
        || chrono::DateTime::parse_from_rfc3339(&r.created_at).is_err()
        || !["manual", "ai_assisted"].contains(&r.origin.as_str())
        || !valid_text(&r.summary, 512, true)
        || !valid_text(&r.details, 8192, false)
        || r.package_sha256.as_deref().is_some_and(|s| !digest(s))
        || r.component_sha256.as_deref().is_some_and(|s| !digest(s))
        || r.component_sha256.is_some() && r.package_sha256.is_none()
    {
        return Err(ApiError::invalid());
    }
    // Retain historical or missing-package reports even after catalog replacement.
    // Supplied hashes are claims, never proof that the reporter installed a pack.
    let document = serde_json::to_string(&r).map_err(|_| ApiError::invalid())?;
    let db = report_db(&s)?;
    db.execute(
        "INSERT OR IGNORE INTO knowledge_reports VALUES(?1,?2,?3)",
        params![owner.0, r.id.to_string(), document],
    )
    .map_err(|_| unavailable())?;
    let saved: String = db
        .query_row(
            "SELECT document FROM knowledge_reports WHERE owner=?1 AND id=?2",
            params![owner.0, r.id.to_string()],
            |r| r.get(0),
        )
        .map_err(|_| unavailable())?;
    if saved != document {
        return Err(ApiError::new(
            StatusCode::CONFLICT,
            "knowledge_report_conflict",
            "This issue ID already has different content. Retry the saved original",
        ));
    }
    Ok(Json(
        json!({"id":r.id,"status":"received","package_sha256":r.package_sha256,"private":true}),
    ))
}
async fn reports(
    State(s): State<AppState>,
    Extension(owner): Extension<conversation::Identity>,
) -> Result<Json<Value>, ApiError> {
    let db = report_db(&s)?;
    let mut stmt = db
        .prepare(
            "SELECT document FROM knowledge_reports WHERE owner=?1 ORDER BY rowid DESC LIMIT 100",
        )
        .map_err(|_| unavailable())?;
    let rows = stmt
        .query_map([owner.0], |r| r.get::<_, String>(0))
        .map_err(|_| unavailable())?;
    let mut results = Vec::new();
    for row in rows {
        let doc: Value =
            serde_json::from_str(&row.map_err(|_| unavailable())?).map_err(|_| unavailable())?;
        results.push(json!({"id":doc["id"],"summary":doc["summary"],"dataset":doc["dataset"],"year":doc["year"],"package_sha256":doc["package_sha256"],"status":"received"}));
    }
    Ok(Json(json!({"reports":results})))
}
async fn report_detail(
    State(s): State<AppState>,
    Extension(owner): Extension<conversation::Identity>,
    Path(id): Path<Uuid>,
) -> Result<Json<Value>, ApiError> {
    let db = report_db(&s)?;
    let row: Option<String> = db
        .query_row(
            "SELECT document FROM knowledge_reports WHERE owner=?1 AND id=?2",
            params![owner.0, id.to_string()],
            |r| r.get(0),
        )
        .optional()
        .map_err(|_| unavailable())?;
    let raw = row.ok_or_else(|| {
        ApiError::new(
            StatusCode::NOT_FOUND,
            "knowledge_report_not_found",
            "Package issue not found in your account",
        )
    })?;
    Ok(Json(
        json!({"report":serde_json::from_str::<Value>(&raw).map_err(|_| unavailable())?,"status":"received"}),
    ))
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn package_arithmetic_retains_reviewed_nulls_and_rejects_changed_evidence() {
        let core = json!({"review_json":include_str!("../../diagnostics/standard-core-reviews.json"),
            "source_json":include_str!("../../diagnostics/public-standard-v1/sources/SAEJ1979/default.json"),
            "license":include_str!("../../diagnostics/public-standard-v1/sources/SAEJ1979/LICENSE")});
        assert_eq!(
            interpret(&core, "0105", &[0x41, 5, 130]).unwrap()["value"],
            90.0
        );
        assert_eq!(
            interpret(&core, "010C", &[0x41, 12, 0xff, 0xff]).unwrap()["value"],
            Value::Null
        );
        assert_eq!(
            interpret(&core, "012F", &[0x41, 0x2f, 0]).unwrap()["status"],
            "source_null"
        );
        let mut corrupt = core.clone();
        corrupt["source_json"] = json!("{}");
        assert!(interpret(&corrupt, "0105", &[0x41, 5, 130]).is_err());
        assert!(interpret(&core, "0105", &[0x41, 12, 130]).is_err());
    }
    #[test]
    fn package_issue_tool_requires_explicit_reviewed_saved_draft() {
        let mut args = json!({"operation":"draft","report_id":"","component_sha256":"","summary":"Issue","details":"Notes","reviewed":false});
        validate_tool("knowledge.report", &args).unwrap();
        args["operation"] = json!("submit");
        args["report_id"] = json!(Uuid::new_v4().to_string());
        assert!(validate_tool("knowledge.report", &args).is_err());
        args["reviewed"] = json!(true);
        validate_tool("knowledge.report", &args).unwrap();
    }
}
