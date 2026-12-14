//! Versioned, owner-scoped telemetry with separate source-arithmetic checks.
use super::*;
use axum::extract::{Extension, Path, Query};
use conversation::Identity;
use rusqlite::{OptionalExtension, params};
use serde_json::{Value, json};

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct ToolArguments {
    session_id: String,
    requests: Option<Vec<String>>,
    format: String,
    operation: Option<String>,
    focus: Option<ViewFocus>,
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct ViewFocus {
    lens: Option<String>,
    panel_id: Option<String>,
    audience: Option<String>,
    before_seq: Option<u64>,
    selected_seq: Option<u64>,
    comparison_session: Option<String>,
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct QueryArguments {
    session_id: String,
    before_seq: Option<u64>,
    limit: u16,
}
pub(super) fn validate_tool(name: &str, args: &Value) -> Result<(), ApiError> {
    const MAX_SEQUENCE: u64 = 9_007_199_254_740_991;
    if name == "obd.query" {
        let args: QueryArguments =
            serde_json::from_value(args.clone()).map_err(|_| ApiError::invalid())?;
        if Uuid::parse_str(&args.session_id).is_err()
            || !(1..=100).contains(&args.limit)
            || args.before_seq.is_some_and(|seq| seq > MAX_SEQUENCE)
        {
            return Err(ApiError::invalid());
        }
        return Ok(());
    }
    let args: ToolArguments =
        serde_json::from_value(args.clone()).map_err(|_| ApiError::invalid())?;
    if let Some(focus) = &args.focus
        && (name != "obd.present"
            || focus.lens.as_deref().is_some_and(|lens| {
                ![
                    "OVERVIEW",
                    "FAULTS",
                    "SIGNALS",
                    "READINESS",
                    "COMPARE",
                    "COSTS",
                    "COVERAGE",
                ]
                .contains(&lens)
            })
            || focus.panel_id.as_deref().is_some_and(|id| {
                !["WARMUP", "FUEL", "ELECTRICAL", "migrated"].contains(&id)
                    && Uuid::parse_str(id).is_err()
            })
            || focus
                .audience
                .as_deref()
                .is_some_and(|audience| !["owner", "mechanic"].contains(&audience))
            || focus.before_seq.is_some_and(|seq| seq > MAX_SEQUENCE)
            || focus.selected_seq.is_some_and(|seq| seq > MAX_SEQUENCE)
            || focus
                .comparison_session
                .as_deref()
                .is_some_and(|id| !id.is_empty() && Uuid::parse_str(id).is_err()))
    {
        return Err(ApiError::invalid());
    }
    if (!args.session_id.is_empty() && Uuid::parse_str(&args.session_id).is_err())
        || (name != "obd.present" && args.requests.is_none())
        || args
            .requests
            .as_ref()
            .is_some_and(|requests| requests.len() > 24)
        || args
            .requests
            .iter()
            .flatten()
            .any(|r| !core_readings::Snapshot::selected(r))
        || !["summary", "table", "graph"].contains(&args.format.as_str())
        || if name == "obd.monitor" {
            !args
                .operation
                .as_deref()
                .is_some_and(|op| ["start", "update", "stop"].contains(&op))
        } else {
            args.operation.is_some()
        }
    {
        return Err(ApiError::invalid());
    }
    Ok(())
}

pub(super) fn routes() -> Router<AppState> {
    Router::new()
        .route("/v1/obd/sessions", get(list))
        .route("/v1/obd/sessions/{id}", get(read).post(append))
        .layer(DefaultBodyLimit::max(2 * 1024 * 1024))
}
fn database(s: &AppState) -> Result<std::sync::MutexGuard<'_, rusqlite::Connection>, ApiError> {
    let db = s.store.0.lock().map_err(|_| ApiError::invalid())?;
    db.execute_batch("CREATE TABLE IF NOT EXISTS obd_streams(owner TEXT NOT NULL,id TEXT NOT NULL,dialog TEXT NOT NULL,state TEXT NOT NULL,PRIMARY KEY(owner,id)); CREATE TABLE IF NOT EXISTS obd_samples(owner TEXT NOT NULL,session TEXT NOT NULL,seq INTEGER NOT NULL,document TEXT NOT NULL,PRIMARY KEY(owner,session,seq));").map_err(|_|ApiError::invalid())?;
    db.execute_batch("CREATE TABLE IF NOT EXISTS obd_views(owner TEXT NOT NULL,id TEXT NOT NULL,session TEXT NOT NULL,document TEXT NOT NULL,PRIMARY KEY(owner,id));").map_err(|_|ApiError::invalid())?;
    db.execute_batch("CREATE TABLE IF NOT EXISTS obd_checks(owner TEXT NOT NULL,session TEXT NOT NULL,seq INTEGER NOT NULL,version TEXT NOT NULL,document TEXT NOT NULL,PRIMARY KEY(owner,session,seq,version));").map_err(|_|ApiError::invalid())?;
    db.execute_batch("CREATE TABLE IF NOT EXISTS obd_stream_vehicles(owner TEXT NOT NULL,session TEXT NOT NULL,document TEXT NOT NULL,PRIMARY KEY(owner,session));").map_err(|_|ApiError::invalid())?;
    db.execute_batch("CREATE TABLE IF NOT EXISTS obd_stream_times(owner TEXT NOT NULL,session TEXT NOT NULL,started_at TEXT,ended_at TEXT,PRIMARY KEY(owner,session));").map_err(|_|ApiError::invalid())?;
    Ok(db)
}

// Verify arithmetic only. Reported ECU identity, vehicle fitment and physical
// acquisition remain unverified; original samples are never rewritten.
fn verify(sample: &Value, source: Option<&core_readings::Snapshot>) -> Value {
    verify_basis(sample, source, None)
}
fn verify_basis(
    sample: &Value,
    source: Option<&core_readings::Snapshot>,
    package_core: Option<&Value>,
) -> Value {
    let version = package_core
        .and_then(|c| c["review_json"].as_str())
        .map(|text| knowledge::hash(text.as_bytes()))
        .unwrap_or_else(|| {
            format!(
                "{:x}",
                Sha256::digest(include_bytes!(
                    "../../diagnostics/standard-core-reviews.json"
                ))
            )
        });
    let mut check = json!({"seq":sample["seq"],"version":version,"arithmetic_verified":false,"vehicle_verified":false,"status":"not_applicable"});
    check["adapter_translation_verified"] = json!(false);
    check["reply_basis"] = json!(if sample["adapter_evidence"]["normalized"] == true {
        "adapter_normalized"
    } else {
        "retained_elm"
    });
    if sample.get("reading").is_none() {
        return check;
    }
    if source.is_none() && package_core.is_none() {
        check["status"] = json!("source_unavailable");
        return check;
    }
    let Some(request) = sample["request"]
        .as_str()
        .filter(|r| core_readings::Snapshot::selected(r))
    else {
        check["status"] = json!("outside_selected_scope");
        return check;
    };
    let Some(protocol) = sample["protocol"].as_u64().filter(|p| (1..=9).contains(p)) else {
        check["status"] = json!("invalid_protocol");
        return check;
    };
    let parsed = sample["raw_reply"]
        .as_str()
        .ok_or_else(|| "missing_raw_reply".to_string())
        .and_then(|raw| elm_capture::parse(raw, protocol as u8, request));
    let Ok(parsed) = parsed else {
        check["status"] = json!("raw_reply_not_decodable");
        return check;
    };
    let Some(ecu) = sample["ecu"].as_str() else {
        check["status"] = json!("missing_ecu");
        return check;
    };
    let messages: Vec<_> = parsed["messages"]
        .as_array()
        .into_iter()
        .flatten()
        .filter(|m| m["ecu"] == ecu)
        .collect();
    if messages.len() != 1
        || parsed["incomplete"]
            .as_array()
            .into_iter()
            .flatten()
            .any(|m| m["ecu"] == ecu)
    {
        check["status"] = json!("ambiguous_or_incomplete_ecu_reply");
        return check;
    }
    let result =
        elm_capture::bytes(messages[0]["payload"].as_str().unwrap_or("")).and_then(|bytes| {
            if let Some(core) = package_core {
                knowledge::interpret(core, request, &bytes)
                    .map_err(|_| "package_source_not_decodable".to_owned())
            } else {
                source.unwrap().interpret(request, &bytes)
            }
        });
    let Ok(result) = result else {
        check["status"] = json!("raw_reply_not_decodable");
        return check;
    };
    check["recomputed"] = json!({"value":result["value"],"unit":result["unit"],"status":result["status"],"source_issue_ids":result["source_issue_ids"]});
    let claim = &sample["reading"];
    let value_matches = match (claim["value"].as_f64(), result["value"].as_f64()) {
        (Some(a), Some(b)) => (a - b).abs() <= 1e-9 * b.abs().max(1.0),
        _ => claim["value"].is_null() && result["value"].is_null(),
    };
    let matches = value_matches
        && claim["unit"] == result["unit"]
        && claim["status"] == result["status"]
        && sample["decoder_version"] == version;
    check["arithmetic_verified"] = json!(matches);
    check["status"] = json!(if matches {
        "matches_pinned_source"
    } else {
        "decoder_mismatch"
    });
    check
}
async fn list(
    State(s): State<AppState>,
    Extension(owner): Extension<Identity>,
) -> Result<Json<Value>, ApiError> {
    let db = database(&s)?;
    let mut stmt = db
        .prepare(
            "SELECT s.id,s.dialog,s.state,v.document,t.started_at,t.ended_at FROM obd_streams s LEFT JOIN obd_stream_vehicles v ON s.owner=v.owner AND s.id=v.session LEFT JOIN obd_stream_times t ON s.owner=t.owner AND s.id=t.session WHERE s.owner=?1 ORDER BY s.rowid DESC LIMIT 50",
        )
        .map_err(|_| ApiError::invalid())?;
    let rows = stmt
        .query_map([owner.0], |r| {
            Ok(json!({"id":r.get::<_,String>(0)?, "dialog":r.get::<_,String>(1)?, "state":r.get::<_,String>(2)?,
                "vehicle":r.get::<_,Option<String>>(3)?.and_then(|v|serde_json::from_str::<Value>(&v).ok()),
                "started_at":r.get::<_,Option<String>>(4)?, "ended_at":r.get::<_,Option<String>>(5)?}))
        })
        .map_err(|_| ApiError::invalid())?
        .collect::<Result<Vec<_>, _>>()
        .map_err(|_| ApiError::invalid())?;
    Ok(Json(
        json!({"schema_version":1,"recording_timestamps":true,"sessions":rows}),
    ))
}
// A retained 64 KiB wire reply can require six JSON bytes per raw byte plus
// its base64 copy. 512 KiB includes that worst case and bounded provenance.
const MAX_SAMPLE_BYTES: usize = 512 * 1024;
const SAMPLE_PAGE_BYTES: usize = 1024 * 1024;
fn default_update_state() -> bool {
    true
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Batch {
    schema_version: u8,
    dialog: Uuid,
    state: String,
    #[serde(default = "default_update_state")]
    update_state: bool,
    started_at: Option<String>,
    ended_at: Option<String>,
    samples: Vec<Value>,
    #[serde(default)]
    views: Vec<Value>,
    #[serde(default)]
    vehicle: Option<StreamVehicle>,
}
#[derive(Clone, Deserialize, Serialize, PartialEq, Debug)]
#[serde(deny_unknown_fields)]
struct StreamVehicle {
    id: Uuid,
    name: String,
    dataset: String,
    year: u16,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    make: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    model: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    vin: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    notes: Option<String>,
}
impl StreamVehicle {
    // Compare older and newer client encodings without rewriting saved documents.
    fn normalized(mut self) -> Self {
        let (make, model) = self
            .dataset
            .split_once('-')
            .unwrap_or((&self.dataset, &self.name));
        self.make.get_or_insert_with(|| make.to_owned());
        self.model.get_or_insert_with(|| model.to_owned());
        self.vin.get_or_insert_with(String::new);
        self.notes.get_or_insert_with(String::new);
        self
    }
    // An older client may omit fields it cannot retain; never replace the saved snapshot.
    fn accepts_replay(&self, replay: &Self) -> bool {
        let original = self.clone().normalized();
        self.id == replay.id
            && self.name == replay.name
            && self.dataset == replay.dataset
            && self.year == replay.year
            && [&replay.make, &replay.model, &replay.vin, &replay.notes]
                .into_iter()
                .zip([
                    &original.make,
                    &original.model,
                    &original.vin,
                    &original.notes,
                ])
                .all(|(incoming, saved)| incoming.is_none() || incoming == saved)
    }
    fn valid(&self) -> bool {
        !self.name.trim().is_empty()
            && self.name.len() <= 128
            && !self.name.chars().any(char::is_control)
            && !self.dataset.is_empty()
            && self.dataset.len() <= 128
            && self
                .dataset
                .bytes()
                .all(|c| c.is_ascii_alphanumeric() || b"_.-".contains(&c))
            && (1886..=2099).contains(&self.year)
            && [&self.make, &self.model].iter().all(|s| {
                s.as_ref()
                    .is_none_or(|s| s.len() <= 128 && !s.chars().any(char::is_control))
            })
            && self.vin.as_ref().is_none_or(|vin| {
                vin.is_empty()
                    || (vin.len() == 17
                        && vin.bytes().all(|c| {
                            c.is_ascii_digit() || (c.is_ascii_uppercase() && !b"IOQ".contains(&c))
                        }))
            })
            && self.notes.as_ref().is_none_or(|notes| {
                notes.len() <= 4000
                    && !notes
                        .chars()
                        .any(|c| c.is_control() && c != '\n' && c != '\t')
            })
    }
}
fn stream_time(time: Option<&str>) -> Result<Option<String>, ApiError> {
    time.map(|time| {
        chrono::DateTime::parse_from_rfc3339(time)
            .map(|time| {
                time.to_utc()
                    .to_rfc3339_opts(chrono::SecondsFormat::AutoSi, true)
            })
            .map_err(|_| ApiError::invalid())
    })
    .transpose()
}

async fn append(
    State(s): State<AppState>,
    Extension(owner): Extension<Identity>,
    Path(id): Path<Uuid>,
    Json(batch): Json<Batch>,
) -> Result<Json<Value>, ApiError> {
    let started_at = stream_time(batch.started_at.as_deref())?;
    let ended_at = stream_time(batch.ended_at.as_deref())?;
    if batch.vehicle.as_ref().is_some_and(|v| !v.valid())
        || batch.schema_version != 1
        || batch.samples.len() > 100
        || batch.state.len() > 64
        || batch.samples.iter().any(|v| {
            v.to_string().len() > MAX_SAMPLE_BYTES
                || v["seq"].as_i64().is_none_or(|n| n <= 0)
                || v["observed_at"]
                    .as_str()
                    .is_none_or(|t| chrono::DateTime::parse_from_rfc3339(t).is_err())
        })
    {
        return Err(ApiError::invalid());
    }
    if batch.views.len() > 100
        || batch.views.iter().any(|v| {
            v.to_string().len() > 8192
                || v["id"]
                    .as_str()
                    .is_none_or(|id| Uuid::parse_str(id).is_err())
                || v["session_id"] != id.to_string()
                || v["revision"].as_i64().is_none_or(|n| n < 0)
                || v["requests"].as_array().is_none_or(|a| {
                    a.len() > 24
                        || a.iter().any(|r| {
                            r.as_str()
                                .is_none_or(|id| !core_readings::Snapshot::selected(id))
                        })
                })
                || !matches!(v["format"].as_str(), Some("graph" | "table" | "summary"))
        })
    {
        return Err(ApiError::invalid());
    }
    if batch.samples.iter().any(|v| {
        v["status"].as_str().is_none_or(|s| s.len() > 64)
            || v.get("reading").is_some_and(|r| {
                !r.is_object()
                    || r["unit"].as_str().is_none_or(|s| s.len() > 64)
                    || r["status"].as_str().is_none_or(|s| s.len() > 64)
                    || (!r["value"].is_null() && r["value"].as_f64().is_none_or(|v| !v.is_finite()))
            })
    }) {
        return Err(ApiError::invalid());
    }
    let source = s
        .config
        .diagnostics_root
        .as_deref()
        .and_then(|root| core_readings::Snapshot::open(root).ok());
    let mut package_cores = std::collections::HashMap::new();
    for sample in &batch.samples {
        if let Some(package) = sample["knowledge_package_sha256"].as_str()
            && !package_cores.contains_key(package)
        {
            let loaded = (|| {
                let root = knowledge::storage_root(&s.config);
                let m = knowledge::manifest(&root, package).ok()?;
                let vehicle = batch.vehicle.as_ref()?;
                if m["dataset"] != vehicle.dataset || m["year"] != vehicle.year {
                    return None;
                }
                knowledge::core(&root, package).ok()
            })();
            package_cores.insert(package.to_owned(), loaded);
        }
    }
    let mut definitions = std::collections::HashMap::new();
    let checks: Vec<_> = batch
        .samples
        .iter()
        .map(|sample| {
            if let (Some(id), Some(digest)) = (sample["definition_trial_case_id"].as_str(), sample["definition_sha256"].as_str()) {
                let definition = definitions.entry((id, digest)).or_insert_with(|| {
                    problem_reports::trial_definition(&s.config.diagnostics_data_root(), &owner.0, id, digest)
                });
                let mut check = json!({"seq":sample["seq"],"version":"private_definition_v1","arithmetic_verified":false,
                    "vehicle_verified":false,"status":"trial_definition_unavailable","adapter_translation_verified":false});
                if let Some(definition) = definition {
                    check["version"] = json!(definition.digest);
                    definition.verify_sample(sample, &mut check);
                }
                check
            } else if let Some(package) = sample["knowledge_package_sha256"].as_str() {
                let mut check = verify_basis(
                    sample,
                    None,
                    package_cores.get(package).and_then(Option::as_ref),
                );
                check["knowledge_package_sha256"] = json!(package);
                check
            } else {
                verify(sample, source.as_ref())
            }
        })
        .collect();
    let mut db = database(&s)?;
    let tx = db.transaction().map_err(|_| ApiError::invalid())?;
    let exists: bool = tx
        .query_row(
            "SELECT EXISTS(SELECT 1 FROM sessions WHERE owner=?1 AND id=?2)",
            params![owner.0, batch.dialog.to_string()],
            |r| r.get(0),
        )
        .map_err(|_| ApiError::invalid())?;
    if !exists {
        return Err(ApiError::invalid());
    }
    let existing: bool = tx
        .query_row(
            "SELECT EXISTS(SELECT 1 FROM obd_streams WHERE owner=?1 AND id=?2)",
            params![owner.0, id.to_string()],
            |r| r.get(0),
        )
        .map_err(|_| ApiError::invalid())?;
    let stored: Option<String> = tx
        .query_row(
            "SELECT document FROM obd_stream_vehicles WHERE owner=?1 AND session=?2",
            params![owner.0, id.to_string()],
            |r| r.get(0),
        )
        .optional()
        .map_err(|_| ApiError::invalid())?;
    let original: Option<StreamVehicle> = stored
        .map(|v| serde_json::from_str(&v).map_err(|_| ApiError::invalid()))
        .transpose()?;
    // Identity is immutable. Old unbound streams cannot acquire the current car later.
    if existing
        && !match (&original, &batch.vehicle) {
            (Some(saved), Some(incoming)) => saved.accepts_replay(incoming),
            (None, None) => true,
            _ => false,
        }
    {
        return Err(ApiError::invalid());
    }
    if !existing && let Some(vehicle) = &batch.vehicle {
        tx.execute(
            "INSERT INTO obd_stream_vehicles VALUES(?1,?2,?3)",
            params![
                owner.0,
                id.to_string(),
                serde_json::to_string(vehicle).map_err(|_| ApiError::invalid())?
            ],
        )
        .map_err(|_| ApiError::invalid())?;
    }
    tx.execute(
        "INSERT OR IGNORE INTO obd_streams VALUES(?1,?2,?3,?4)",
        params![
            owner.0,
            id.to_string(),
            batch.dialog.to_string(),
            batch.state
        ],
    )
    .map_err(|_| ApiError::invalid())?;
    let dialog: String = tx
        .query_row(
            "SELECT dialog FROM obd_streams WHERE owner=?1 AND id=?2",
            params![owner.0, id.to_string()],
            |r| r.get(0),
        )
        .map_err(|_| ApiError::invalid())?;
    if dialog != batch.dialog.to_string() {
        return Err(ApiError::invalid());
    }
    for sample in batch.samples {
        let seq = sample["seq"].as_i64().unwrap();
        let text = sample.to_string();
        let old: Option<String> = tx
            .query_row(
                "SELECT document FROM obd_samples WHERE owner=?1 AND session=?2 AND seq=?3",
                params![owner.0, id.to_string(), seq],
                |r| r.get(0),
            )
            .optional()
            .map_err(|_| ApiError::invalid())?;
        if old.is_some_and(|old| old != text) {
            return Err(ApiError::invalid());
        }
        tx.execute(
            "INSERT OR IGNORE INTO obd_samples VALUES(?1,?2,?3,?4)",
            params![owner.0, id.to_string(), seq, text],
        )
        .map_err(|_| ApiError::invalid())?;
    }
    if batch.update_state {
        tx.execute(
            "UPDATE obd_streams SET state=?1 WHERE owner=?2 AND id=?3 AND NOT EXISTS
             (SELECT 1 FROM obd_stream_times WHERE owner=?2 AND session=?3 AND ended_at IS NOT NULL)",
            params![batch.state, owner.0, id.to_string()],
        )
        .map_err(|_| ApiError::invalid())?;
    }
    if (batch.update_state || !existing) && (started_at.is_some() || ended_at.is_some()) {
        tx.execute(
            "INSERT INTO obd_stream_times(owner,session,started_at,ended_at) VALUES(?1,?2,?3,?4)
             ON CONFLICT(owner,session) DO UPDATE SET started_at=COALESCE(obd_stream_times.started_at,excluded.started_at),
             ended_at=COALESCE(obd_stream_times.ended_at,excluded.ended_at)",
            params![owner.0, id.to_string(), started_at, ended_at],
        )
        .map_err(|_| ApiError::invalid())?;
    }
    for view in batch.views {
        let old: Option<(String, String)> = tx
            .query_row(
                "SELECT session,document FROM obd_views WHERE owner=?1 AND id=?2",
                params![owner.0, view["id"].as_str()],
                |r| Ok((r.get(0)?, r.get(1)?)),
            )
            .optional()
            .map_err(|_| ApiError::invalid())?;
        if let Some((session, document)) = old {
            if session != id.to_string() {
                return Err(ApiError::invalid());
            }
            let previous: Value =
                serde_json::from_str(&document).map_err(|_| ApiError::invalid())?;
            if previous["revision"].as_i64() > view["revision"].as_i64() {
                continue;
            }
        }
        tx.execute(
            "INSERT OR REPLACE INTO obd_views VALUES(?1,?2,?3,?4)",
            params![
                owner.0,
                view["id"].as_str(),
                id.to_string(),
                view.to_string()
            ],
        )
        .map_err(|_| ApiError::invalid())?;
    }
    for check in &checks {
        tx.execute(
            "INSERT OR REPLACE INTO obd_checks VALUES(?1,?2,?3,?4,?5)",
            params![
                owner.0,
                id.to_string(),
                check["seq"].as_i64(),
                check["version"].as_str(),
                check.to_string()
            ],
        )
        .map_err(|_| ApiError::invalid())?;
    }
    tx.commit().map_err(|_| ApiError::invalid())?;
    Ok(Json(
        json!({"session_id":id,"accepted":true,"checks":checks}),
    ))
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Page {
    before: Option<i64>,
}
async fn read(
    State(s): State<AppState>,
    Extension(owner): Extension<Identity>,
    Path(id): Path<Uuid>,
    Query(page): Query<Page>,
) -> Result<Json<Value>, ApiError> {
    let db = database(&s)?;
    let stream: Option<(String, String, Option<String>, Option<String>)> = db
        .query_row(
            "SELECT s.dialog,s.state,t.started_at,t.ended_at FROM obd_streams s LEFT JOIN obd_stream_times t
             ON s.owner=t.owner AND s.id=t.session WHERE s.owner=?1 AND s.id=?2",
            params![owner.0, id.to_string()],
            |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?)),
        )
        .optional()
        .map_err(|_| ApiError::invalid())?;
    let Some((dialog, state, started_at, ended_at)) = stream else {
        return Err(ApiError::invalid());
    };
    let vehicle: Option<String> = db
        .query_row(
            "SELECT document FROM obd_stream_vehicles WHERE owner=?1 AND session=?2",
            params![owner.0, id.to_string()],
            |r| r.get(0),
        )
        .optional()
        .map_err(|_| ApiError::invalid())?;
    let vehicle = vehicle
        .map(|v| serde_json::from_str::<Value>(&v).map_err(|_| ApiError::invalid()))
        .transpose()?;
    let mut stmt=db.prepare("SELECT document FROM obd_samples WHERE owner=?1 AND session=?2 AND (?3 IS NULL OR seq<?3) ORDER BY seq DESC LIMIT 600").map_err(|_|ApiError::invalid())?;
    let rows = stmt
        .query_map(params![owner.0, id.to_string(), page.before], |r| {
            r.get::<_, String>(0)
        })
        .map_err(|_| ApiError::invalid())?;
    let mut samples = Vec::new();
    let mut sample_bytes = 0;
    let mut more = false;
    for row in rows {
        let row = row.map_err(|_| ApiError::invalid())?;
        if !samples.is_empty() && sample_bytes + row.len() > SAMPLE_PAGE_BYTES {
            more = true;
            break;
        }
        sample_bytes += row.len();
        samples.push(serde_json::from_str::<Value>(&row).map_err(|_| ApiError::invalid())?);
    }
    if samples.len() == 600 {
        more = true;
    }
    samples.reverse();
    let first = samples.first().and_then(|s| s["seq"].as_i64()).unwrap_or(0);
    let last = samples.last().and_then(|s| s["seq"].as_i64()).unwrap_or(0);
    let mut checks_stmt=db.prepare("SELECT document FROM obd_checks WHERE owner=?1 AND session=?2 AND seq>=?3 AND seq<=?4 ORDER BY seq").map_err(|_|ApiError::invalid())?;
    let checks = checks_stmt
        .query_map(params![owner.0, id.to_string(), first, last], |r| {
            r.get::<_, String>(0)
        })
        .map_err(|_| ApiError::invalid())?
        .map(|row| {
            serde_json::from_str::<Value>(&row.map_err(|_| ApiError::invalid())?)
                .map_err(|_| ApiError::invalid())
        })
        .collect::<Result<Vec<_>, _>>()?;
    let mut views_stmt = db
        .prepare("SELECT document FROM obd_views WHERE owner=?1 AND session=?2 LIMIT 100")
        .map_err(|_| ApiError::invalid())?;
    let views = views_stmt
        .query_map(params![owner.0, id.to_string()], |r| r.get::<_, String>(0))
        .map_err(|_| ApiError::invalid())?
        .map(|v| {
            serde_json::from_str::<Value>(&v.map_err(|_| ApiError::invalid())?)
                .map_err(|_| ApiError::invalid())
        })
        .collect::<Result<Vec<_>, _>>()?;
    Ok(Json(
        json!({"views":views,"schema_version":1,"session_id":id,"dialog":dialog,"state":state,"started_at":started_at,"ended_at":ended_at,"vehicle":vehicle,"samples":samples,"checks":checks,"phone_values_verified":false,"next_before_seq":if more { Some(first) } else { None }}),
    ))
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn saved_evidence_tools_validate_focus_and_paging_without_acquisition_arguments() {
        let id = Uuid::new_v4().to_string();
        let query = json!({"session_id":id,"before_seq":null,"limit":40});
        assert!(validate_tool("obd.query", &query).is_ok());
        for change in [
            json!({"limit":0}),
            json!({"limit":101}),
            json!({"before_seq":-1}),
            json!({"before_seq":1.5}),
            json!({"before_seq":9_007_199_254_740_992u64}),
            json!({"session_id":""}),
            json!({"operation":"start"}),
        ] {
            let mut invalid = query.clone();
            invalid
                .as_object_mut()
                .unwrap()
                .extend(change.as_object().unwrap().clone());
            assert!(validate_tool("obd.query", &invalid).is_err(), "{invalid}");
        }
        let legacy = json!({"session_id":id,"requests":["0105"],"format":"graph"});
        assert!(validate_tool("obd.present", &legacy).is_ok());
        let mut present = legacy.clone();
        present["focus"] = json!({"lens":"COMPARE","audience":"mechanic","before_seq":0,"selected_seq":10,"comparison_session":Uuid::new_v4()});
        assert!(validate_tool("obd.present", &present).is_ok());
        assert!(validate_tool("obd.read", &present).is_err());
        present["focus"]["panel_id"] = json!("WARMUP");
        assert!(validate_tool("obd.present", &present).is_ok());
        for focus in [
            json!({"lens":"invented"}),
            json!({"panel_id":"summary"}),
            json!({"audience":"expert"}),
            json!({"selected_seq":-1}),
            json!({"before_seq":true}),
            json!({"comparison_session":"not-a-session"}),
            json!({"upload":true}),
        ] {
            present["focus"] = focus;
            assert!(validate_tool("obd.present", &present).is_err(), "{present}");
        }
    }
    #[test]
    fn arithmetic_checks_preserve_mismatches_and_exact_ecu_identity() {
        let (_root, source) = core_readings::Snapshot::fixture();
        let version = format!(
            "{:x}",
            Sha256::digest(include_bytes!(
                "../../diagnostics/standard-core-reviews.json"
            ))
        );
        let mut sample = json!({"seq":1,"protocol":6,"request":"0105","ecu":"7E8","raw_reply":"7E8 03 41 05 82\r7E9 03 41 05 83\r","decoder_version":version,"reading":{"value":90.0,"unit":"celsius","status":"decoded"}});
        assert_eq!(
            verify(&sample, Some(&source))["status"],
            "matches_pinned_source"
        );
        sample["reading"]["value"] = json!(91);
        let mismatch = verify(&sample, Some(&source));
        assert_eq!(mismatch["status"], "decoder_mismatch");
        assert_eq!(mismatch["recomputed"]["value"], 90.0);
        assert_eq!(sample["reading"]["value"], 91);
        sample["ecu"] = json!("7EA");
        assert_eq!(
            verify(&sample, Some(&source))["status"],
            "ambiguous_or_incomplete_ecu_reply"
        );
        assert_eq!(verify(&sample, None)["status"], "source_unavailable");
    }
}

#[cfg(test)]
mod profile_tests {
    use super::*;
    #[test]
    fn old_stream_profile_normalizes_without_changing_snapshot_identity() {
        let old = json!({"id":Uuid::new_v4(),"name":"Customer car","dataset":"Ford-Explorer","year":2000});
        let legacy: StreamVehicle = serde_json::from_value(old.clone()).unwrap();
        assert_eq!(serde_json::to_value(&legacy).unwrap(), old);
        let normalized = legacy.normalized();
        assert!(normalized.valid());
        let mut upgraded = old.clone();
        upgraded["make"] = json!("Ford");
        upgraded["model"] = json!("Explorer");
        upgraded["vin"] = json!("");
        upgraded["notes"] = json!("");
        assert_eq!(
            normalized,
            serde_json::from_value::<StreamVehicle>(upgraded.clone())
                .unwrap()
                .normalized()
        );
        upgraded["notes"] = json!("New profile notes");
        assert_ne!(
            normalized,
            serde_json::from_value::<StreamVehicle>(upgraded)
                .unwrap()
                .normalized()
        );
    }
    #[test]
    fn legacy_replay_can_omit_private_fields_without_replacing_or_mutating_them() {
        let document = json!({"id":Uuid::new_v4(),"name":"Land-Rover Discovery","dataset":"Land-Rover-Discovery","year":2020,
            "make":"Land-Rover","model":"Discovery","vin":"1HGCM82633A004352","notes":"Private customer report"});
        let original: StreamVehicle = serde_json::from_value(document.clone()).unwrap();
        let mut legacy = document.clone();
        for key in ["make", "model", "vin", "notes"] {
            legacy.as_object_mut().unwrap().remove(key);
        }
        assert!(original.accepts_replay(&serde_json::from_value(legacy.clone()).unwrap()));
        assert_eq!(serde_json::to_value(&original).unwrap(), document);
        let mut mutated = document.clone();
        mutated["notes"] = json!("Changed notes");
        assert!(!original.accepts_replay(&serde_json::from_value(mutated).unwrap()));
        legacy["year"] = json!(2021);
        assert!(!original.accepts_replay(&serde_json::from_value(legacy).unwrap()));
        let old: StreamVehicle = serde_json::from_value(
            json!({"id":original.id,"name":original.name,"dataset":original.dataset,"year":2020}),
        )
        .unwrap();
        assert!(!old.accepts_replay(&original));
    }
}
