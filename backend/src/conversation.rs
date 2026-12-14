use super::*;
use axum::extract::{Extension, Path, Query};
use base64::{Engine, prelude::BASE64_STANDARD};
use rusqlite::{OptionalExtension, params};
use serde_json::{Value, json};
use store::now;

#[derive(Clone)]
pub(crate) struct Identity(pub String);
#[track_caller]
fn storage(error: impl std::fmt::Display) -> ApiError {
    eprintln!(
        "conversation state failure at {}: {error}",
        std::panic::Location::caller()
    );
    ApiError::new(
        StatusCode::CONFLICT,
        "state_conflict",
        "The state changed or the item is unavailable. Refresh the list",
    )
}
fn invalid() -> ApiError {
    ApiError::invalid()
}
fn missing_session() -> ApiError {
    ApiError::new(
        StatusCode::NOT_FOUND,
        "session_not_found",
        "The server dialog was deleted. History and drafts are saved on your phone. Your next question will start a new dialog",
    )
}
pub(crate) fn routes() -> Router<AppState> {
    Router::new()
        .merge(super::obd_telemetry::routes())
        .route("/v1/access", get(account_access))
        .route("/v1/ui", get(ui_access))
        .route("/v1/voice", get(voice_configuration))
        .route("/v1/voice/prepare", post(prepare_voice))
        .route("/v1/transcribe", post(transcription))
        .route("/v1/tools", post(direct_tool))
        .route("/v1/sessions", get(sessions).post(create))
        .route("/v1/sessions/{id}/messages", get(messages))
        .route("/v1/device-events", post(event))
        .route("/v1/turns", post(turn))
        .route("/v1/turns/{id}", get(turn_status))
        .route("/v1/turns/{id}/actions", get(capture_action))
        .route("/v1/turns/{id}/cancel", post(cancel))
        .route("/v1/tool-results", post(tool_result))
        .route("/v1/configuration", get(configuration))
}
async fn ui_access(State(s): State<AppState>, Extension(u): Extension<Identity>) -> Json<Value> {
    Json(
        json!({"protocol":1,"tool":"app.ui","operations":["list","read","search","open","point","act"],"enabled":s.store.ai_enabled(&u.0),"catalog":"native_on_demand"}),
    )
}
async fn account_access(
    State(s): State<AppState>,
    Extension(u): Extension<Identity>,
) -> Json<Value> {
    Json(
        json!({"ai":s.store.ai_enabled(&u.0),"plan":if s.store.ai_enabled(&u.0) {"paid"} else {"free"}}),
    )
}
async fn voice_configuration(
    State(s): State<AppState>,
    Extension(u): Extension<Identity>,
) -> Json<Value> {
    let mut model = None;
    if s.store.ai_enabled(&u.0)
        && let Some(path) = &s.config.live_voice_socket
        && let Ok((_, live_model)) = live_voice::connect(path).await
    {
        model = Some(live_model);
    }
    Json(json!({"gemini_live":{"available":model.is_some(),"model":model}}))
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct PrepareVoice {
    device_id: Uuid,
    revision: i64,
    app_ui: bool,
    agent_status: bool,
}

fn live_functions(
    device_context: &Value,
    configuration_dialog: bool,
) -> Result<Vec<Value>, ApiError> {
    Ok(openai::tools(
        &json!({
            "configuration_dialog": configuration_dialog,
            "device_context": device_context,
        })
        .to_string(),
    )?
    .into_iter()
    .filter(|function| matches!(function["name"].as_str(), Some("app_ui" | "agent_status")))
    .collect())
}

async fn prepare_voice(
    State(s): State<AppState>,
    Extension(u): Extension<Identity>,
    Json(b): Json<PrepareVoice>,
) -> Result<Json<Value>, ApiError> {
    if b.revision < 0 {
        return Err(invalid());
    }
    let mut preparation = None;
    if s.store.ai_enabled(&u.0)
        && let Some(path) = &s.config.live_voice_socket
    {
        let selection = live_voice::Selection {
            owner: u.0,
            device: b.device_id,
            revision: b.revision,
        };
        let functions = live_functions(
            &json!({"capabilities":{
                "ui_filesystem":b.app_ui, "agent_status":b.agent_status,
            }}),
            false,
        )?;
        preparation = s
            .live_preparations
            .prepare(path, selection, functions)
            .await;
    }
    Ok(Json(match preparation {
        Some((id, ttl)) => json!({"preparation_id":id, "valid_for_ms":ttl.as_millis()}),
        None => json!({"preparation_id":null}),
    }))
}

#[derive(Deserialize)]
struct Search {
    #[serde(default)]
    q: String,
}
async fn sessions(
    State(s): State<AppState>,
    Extension(u): Extension<Identity>,
    Query(q): Query<Search>,
) -> Result<Json<Value>, ApiError> {
    if q.q.len() > 400 {
        return Err(invalid());
    }
    Ok(Json(s.store.sessions(&u.0, &q.q).map_err(storage)?))
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct NewSession {
    id: Uuid,
    title: String,
    #[serde(default)]
    configuration: bool,
}
async fn create(
    State(s): State<AppState>,
    Extension(u): Extension<Identity>,
    Json(b): Json<NewSession>,
) -> Result<Json<Value>, ApiError> {
    Ok(Json(
        s.store
            .create(&u.0, &b.id.to_string(), &b.title, b.configuration)
            .map_err(storage)?,
    ))
}
async fn messages(
    State(s): State<AppState>,
    Extension(u): Extension<Identity>,
    Path(id): Path<Uuid>,
) -> Result<Json<Value>, ApiError> {
    Ok(Json(
        s.store
            .history(&u.0, &id.to_string(), 100_000)
            .map_err(storage)?,
    ))
}
#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct Event {
    id: Uuid,
    device_id: Uuid,
    revision: i64,
    selected_session_id: Option<Uuid>,
    kind: String,
    expires_at: i64,
}
async fn event(
    State(s): State<AppState>,
    Extension(u): Extension<Identity>,
    Json(b): Json<Event>,
) -> Result<Json<Value>, ApiError> {
    if b.expires_at < now()
        || b.expires_at > now() + 60
        || b.revision < 0
        || !["select", "sleep", "cancel"].contains(&b.kind.as_str())
    {
        return Err(invalid());
    }
    let _mutation = s.mutation.lock().unwrap();
    let fingerprint = serde_json::to_string(&b).map_err(storage)?;
    let mut db = s.store.0.lock().unwrap();
    let tx = db.transaction().map_err(storage)?;
    if let Some((saved, result)) = tx
        .query_row(
            "SELECT fingerprint,result FROM events WHERE owner=?1 AND id=?2",
            params![u.0, b.id.to_string()],
            |r| Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?)),
        )
        .optional()
        .map_err(storage)?
    {
        if saved != fingerprint {
            return Err(storage("id reuse"));
        }
        return Ok(Json(serde_json::from_str(&result).map_err(storage)?));
    }
    let selected = b.selected_session_id.map(|v| v.to_string());
    if let Some(id) = &selected {
        let exists = tx
            .query_row(
                "SELECT id FROM sessions WHERE owner=?1 AND id=?2",
                params![u.0, id],
                |r| r.get::<_, String>(0),
            )
            .optional()
            .map_err(storage)?;
        if exists.is_none() {
            return Err(missing_session());
        }
    }
    let old = tx
        .query_row(
            "SELECT revision,selected FROM devices WHERE owner=?1 AND id=?2",
            params![u.0, b.device_id.to_string()],
            |r| Ok((r.get::<_, i64>(0)?, r.get::<_, Option<String>>(1)?)),
        )
        .optional()
        .map_err(storage)?;
    if old
        .as_ref()
        .is_some_and(|(rev, id)| b.revision < *rev || (b.revision == *rev && selected != *id))
    {
        return Err(storage("revision"));
    }
    tx.execute("INSERT INTO devices VALUES(?1,?2,?3,?4) ON CONFLICT(owner,id) DO UPDATE SET revision=excluded.revision,selected=excluded.selected",params![u.0,b.device_id.to_string(),b.revision,selected]).map_err(storage)?;
    tx.execute(
        "DELETE FROM confirmations WHERE owner=?1 AND device=?2",
        params![u.0, b.device_id.to_string()],
    )
    .map_err(storage)?;
    tx.execute(
        "DELETE FROM proposals WHERE owner=?1 AND device=?2",
        params![u.0, b.device_id.to_string()],
    )
    .map_err(storage)?;
    let mut statement = tx
        .prepare("SELECT id FROM turns WHERE owner=?1 AND device=?2 AND status='running'")
        .map_err(storage)?;
    let ids: Vec<String> = statement
        .query_map(params![u.0, b.device_id.to_string()], |r| r.get(0))
        .map_err(storage)?
        .collect::<Result<_, _>>()
        .map_err(storage)?;
    drop(statement);
    for id in ids {
        if let Some(sender) = s.active.lock().unwrap().get(&format!("{}:{id}", u.0)) {
            let _ = sender.send(true);
        }
    }
    tx.execute(
        "UPDATE turns SET status='cancelled' WHERE owner=?1 AND device=?2 AND status='running'",
        params![u.0, b.device_id.to_string()],
    )
    .map_err(storage)?;
    if let Some(id) = &selected {
        tx.execute(
            "UPDATE sessions SET closed=NULL WHERE owner=?1 AND id=?2",
            params![u.0, id],
        )
        .map_err(storage)?;
    }
    let result = json!({"revision":b.revision,"selected_session_id":selected});
    tx.execute(
        "INSERT INTO events VALUES(?1,?2,?3,?4)",
        params![u.0, b.id.to_string(), fingerprint, result.to_string()],
    )
    .map_err(storage)?;
    tx.commit().map_err(storage)?;
    if b.kind == "select" {
        codex_server::warm(&s);
    }
    Ok(Json(result))
}
#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct Attachment {
    id: Uuid,
    kind: String,
    source: SourceMetadata,
    #[serde(default)]
    frames: Vec<Frame>,
    #[serde(default)]
    transcript: String,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    name: String,
}
#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct Frame {
    timestamp_ms: u64,
    jpeg: String,
}
#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
pub(super) struct Turn {
    pub(super) id: Uuid,
    pub(super) device_id: Uuid,
    session_id: Uuid,
    revision: i64,
    text: Option<String>,
    audio: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    voice_provider: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    transcript_hint: Option<String>,
    // The disposable reservation is never part of the turn's durable fingerprint.
    #[serde(default, skip_serializing)]
    live_preparation_id: Option<Uuid>,
    #[serde(default)]
    attachments: Vec<Attachment>,
    #[serde(default)]
    device_context: Value,
}
// Capture requests live only while their originating turn is running. Restart,
// cancellation or expiry cannot leave a camera action to replay on reconnect.
pub(crate) struct PendingCapture {
    device: String,
    revision: i64,
    action: Value,
    result: tokio::sync::watch::Sender<Option<Value>>,
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct ActionQuery {
    device_id: Uuid,
    revision: i64,
}
async fn capture_action(
    State(s): State<AppState>,
    Extension(u): Extension<Identity>,
    Path(id): Path<Uuid>,
    Query(q): Query<ActionQuery>,
) -> Result<Json<Value>, ApiError> {
    let valid: bool = s.store.0.lock().unwrap().query_row(
        "SELECT EXISTS(SELECT 1 FROM turns t JOIN devices d ON t.owner=d.owner AND t.device=d.id WHERE t.owner=?1 AND t.id=?2 AND t.device=?3 AND t.revision=?4 AND t.status='running' AND d.revision=t.revision AND d.selected=t.session)",
        params![u.0, id.to_string(), q.device_id.to_string(), q.revision], |r| r.get(0),
    ).map_err(storage)?;
    if !valid {
        return Ok(Json(json!({"action":null})));
    }
    let captures = s.captures.lock().unwrap();
    let action = captures
        .get(&format!("{}:{id}", u.0))
        .filter(|p| {
            p.device == q.device_id.to_string()
                && p.revision == q.revision
                && p.action["expires_at"].as_i64().unwrap_or(0) >= now()
                && p.result.borrow().is_none()
        })
        .map(|p| p.action.clone())
        .unwrap_or(Value::Null);
    Ok(Json(json!({"action":action})))
}

async fn request_capture(
    s: &AppState,
    owner: &str,
    turn: &str,
    device: &str,
    revision: i64,
    action: Value,
) -> Result<Value, ApiError> {
    let wait_seconds = (action["expires_at"].as_i64().unwrap_or(0) - now()).clamp(1, 90) as u64;
    let (sender, mut receiver) = tokio::sync::watch::channel(None);
    s.captures.lock().unwrap().insert(
        format!("{owner}:{turn}"),
        PendingCapture {
            device: device.into(),
            revision,
            action,
            result: sender,
        },
    );
    let events = s
        .turn_events
        .lock()
        .unwrap()
        .get(&format!("{owner}:{turn}"))
        .cloned();
    if let Some(events) = events {
        let action = s
            .captures
            .lock()
            .unwrap()
            .get(&format!("{owner}:{turn}"))
            .map(|p| p.action.clone())
            .ok_or_else(|| storage("capture cancelled"))?;
        events
            .send(json!({"type":"action","request_id":turn,"action":action}))
            .await
            .map_err(|_| storage("socket disconnected"))?;
    }
    let received = timeout(Duration::from_secs(wait_seconds), receiver.changed()).await;
    s.captures
        .lock()
        .unwrap()
        .remove(&format!("{owner}:{turn}"));
    if matches!(received, Ok(Ok(()))) {
        Ok(receiver
            .borrow_and_update()
            .clone()
            .unwrap_or(json!({"error":"No device result received"})))
    } else {
        Ok(
            json!({"error":"The phone did not complete the action in time. Do not claim capture succeeded"}),
        )
    }
}
struct ActiveGuard {
    state: AppState,
    key: String,
    owner: String,
    id: String,
}
impl Drop for ActiveGuard {
    fn drop(&mut self) {
        self.state.captures.lock().unwrap().remove(&self.key);
        self.state.turn_events.lock().unwrap().remove(&self.key);
        self.state.active.lock().unwrap().remove(&self.key);
        let _ = self.state.store.0.lock().unwrap().execute(
            "UPDATE turns SET status='cancelled' WHERE owner=?1 AND id=?2 AND status='running'",
            params![self.owner, self.id],
        );
    }
}
async fn turn(
    State(s): State<AppState>,
    Extension(u): Extension<Identity>,
    Json(b): Json<Turn>,
) -> Result<Json<Value>, ApiError> {
    run_turn(s, u, b, None).await
}
pub(super) async fn run_turn(
    s: AppState,
    u: Identity,
    b: Turn,
    events: Option<tokio::sync::mpsc::Sender<Value>>,
) -> Result<Json<Value>, ApiError> {
    let mut trace =
        (b.voice_provider.as_deref() == Some("GEMINI_LIVE")).then(|| s.live_metrics.track(b.id));
    let result = run_turn_inner(s, u, b, events, &mut trace).await;
    if let Some(trace) = &mut trace {
        trace.finish(match &result {
            Ok(_) => "success",
            Err(error) => error.code,
        });
    }
    result
}

async fn run_turn_inner(
    s: AppState,
    u: Identity,
    mut b: Turn,
    events: Option<tokio::sync::mpsc::Sender<Value>>,
    trace: &mut Option<voice_metrics::Trace>,
) -> Result<Json<Value>, ApiError> {
    let prepare_started = trace.as_mut().map(|trace| trace.begin("request_prepare"));
    if !s.store.ai_enabled(&u.0) {
        return Err(ApiError::new(
            StatusCode::FORBIDDEN,
            "ai_access_required",
            "AI assistance is not enabled for this account",
        ));
    }
    let live_requested = b.voice_provider.as_deref() == Some("GEMINI_LIVE");
    if b.voice_provider
        .as_deref()
        .is_some_and(|provider| !["LOCAL", "GEMINI_LIVE"].contains(&provider))
        || b.transcript_hint
            .as_ref()
            .is_some_and(|hint| hint.len() > 16_000)
        || b.text.is_some() == b.audio.is_some()
        || b.attachments.len() > 4
        || b.device_context.to_string().len() > 100_000
        || !valid_device_context(&b.device_context)
    {
        return Err(invalid());
    }
    if live_requested && s.config.live_voice_socket.is_none() {
        return Err(live_voice::unavailable());
    }
    if live_requested && events.is_none() {
        return Err(ApiError::new(
            StatusCode::BAD_REQUEST,
            "voice_socket_required",
            "Use the app voice connection for the AI service",
        ));
    }
    let live_events = events.clone();
    let fingerprint = format!(
        "{:x}",
        Sha256::digest(serde_json::to_vec(&b).map_err(storage)?)
    );
    let id = b.id.to_string();
    let device = b.device_id.to_string();
    let session = b.session_id.to_string();
    let (sender, mut receiver) = tokio::sync::watch::channel(false);
    {
        let db = s.store.0.lock().unwrap();
        let exists: bool = db
            .query_row(
                "SELECT EXISTS(SELECT 1 FROM sessions WHERE owner=?1 AND id=?2)",
                params![u.0, session],
                |r| r.get(0),
            )
            .map_err(storage)?;
        if !exists {
            return Err(missing_session());
        }
        let selected: (i64, Option<String>) = db
            .query_row(
                "SELECT revision,selected FROM devices WHERE owner=?1 AND id=?2",
                params![u.0, device],
                |r| Ok((r.get(0)?, r.get(1)?)),
            )
            .map_err(storage)?;
        if selected != (b.revision, Some(session.clone())) {
            return Err(storage("selection"));
        }
        if let Some((saved, status, response)) = db
            .query_row(
                "SELECT fingerprint,status,response FROM turns WHERE owner=?1 AND id=?2",
                params![u.0, id],
                |r| {
                    Ok((
                        r.get::<_, String>(0)?,
                        r.get::<_, String>(1)?,
                        r.get::<_, Option<String>>(2)?,
                    ))
                },
            )
            .optional()
            .map_err(storage)?
        {
            if saved != fingerprint {
                return Err(storage("id reuse"));
            }
            if status == "complete" {
                if let Some(trace) = trace {
                    trace.outcome("replayed");
                }
                return Ok(Json(
                    serde_json::from_str(&response.unwrap_or_default()).map_err(storage)?,
                ));
            }
            return Err(storage("unfinished turn"));
        }
        let busy:bool=db.query_row("SELECT EXISTS(SELECT 1 FROM turns WHERE owner=?1 AND device=?2 AND status='running')",params![u.0,device],|r|r.get(0)).map_err(storage)?;
        if busy {
            return Err(storage("busy"));
        }
        db.execute(
            "INSERT INTO turns VALUES(?1,?2,?3,?4,?5,?6,'running',NULL)",
            params![u.0, id, device, session, b.revision, fingerprint],
        )
        .map_err(storage)?;
        s.active
            .lock()
            .unwrap()
            .insert(format!("{}:{id}", u.0), sender);
        if let Some(events) = events {
            s.turn_events
                .lock()
                .unwrap()
                .insert(format!("{}:{id}", u.0), events);
        }
    }
    let _guard = ActiveGuard {
        state: s.clone(),
        key: format!("{}:{id}", u.0),
        owner: u.0.clone(),
        id: id.clone(),
    };
    let operation = async {
        let mut live_audio = None;
        let mut text = if let Some(text) = b.text.take() {
            text.trim().to_owned()
        } else {
            let bytes = BASE64_STANDARD
                .decode(b.audio.take().unwrap_or_default())
                .map_err(|_| invalid())?;
            if bytes.len() > 800_044 {
                return Err(invalid());
            }
            validate_audio(&bytes)?;
            if live_requested {
                live_audio = Some(bytes);
                b.transcript_hint
                    .take()
                    .filter(|text| !text.trim().is_empty())
                    .unwrap_or_else(|| "Voice question".into())
            } else {
                transcribe(&s, bytes).await?
            }
        };
        if text.is_empty() || text.len() > 16_000 {
            return Err(invalid());
        }
        let mut images = Vec::new();
        let mut references = Vec::new();
        for a in &b.attachments {
            if !["photo", "video", "document"].contains(&a.kind.as_str())
                || (a.frames.is_empty() && a.kind != "document")
                || a.frames.len() > 12
                || a.transcript.len() > 100_000
                || a.name.len() > 640
                || a.name.chars().any(char::is_control)
            {
                return Err(invalid());
            }
            if a.kind == "document"
                && (a.source.source_id != "file:picker"
                    || a.transcript.trim().is_empty()
                    || !(20..=40).contains(&a.source.captured_at.len())
                    || chrono::DateTime::parse_from_rfc3339(&a.source.captured_at).is_err()
                    || (a.frames.is_empty() && (a.source.width != 0 || a.source.height != 0)))
            {
                return Err(invalid());
            }
            if a.kind == "video"
                && (a.source.source_id == "screen"
                    || a.frames
                        .windows(2)
                        .any(|p| p[0].timestamp_ms >= p[1].timestamp_ms))
            {
                return Err(invalid());
            }
            if a.kind == "photo" && a.frames.len() != 1 {
                return Err(invalid());
            }
            for f in &a.frames {
                if f.timestamp_ms > 120_000 {
                    return Err(invalid());
                }
                let jpeg = BASE64_STANDARD.decode(&f.jpeg).map_err(|_| invalid())?;
                if jpeg.len() > 6 * 1024 * 1024 || images.len() >= 12 {
                    return Err(invalid());
                }
                validate_image(&jpeg, &a.source)?;
                images.push(jpeg);
            }
            references.push(json!({"id":a.id,"kind":a.kind,"source":a.source,"timestamps_ms":a.frames.iter().map(|f|f.timestamp_ms).collect::<Vec<_>>(),"transcript":a.transcript,"name":a.name}));
        }
        let settings = read_settings(&s, &u.0)?;
        let budget = settings["settings"]["context_budget"]
            .as_u64()
            .unwrap_or(24_000) as usize;
        let history = s.store.history(&u.0, &session, budget).map_err(storage)?;
        let selected_dialog: Value = s
            .store
            .0
            .lock()
            .unwrap()
            .query_row(
                "SELECT configuration,title,created,closed FROM sessions WHERE owner=?1 AND id=?2",
                params![u.0, session],
                |r| Ok(json!({"id":session,"configuration":r.get::<_,bool>(0)?,"title":r.get::<_,String>(1)?,"created":r.get::<_,i64>(2)?,"closed":r.get::<_,Option<i64>>(3)?})),
            )
            .map_err(storage)?;
        let config_session = selected_dialog["configuration"]
            .as_bool()
            .ok_or_else(invalid)?;
        let status_events = live_events.as_ref().filter(|_| {
            b.device_context["capabilities"]["agent_status"] == true
                && !config_session
                && b.device_context["setup_guide"] != true
                && b.device_context["obd_guide_only"] != true
        });
        if status_events.is_none() && b.device_context["capabilities"]["agent_status"] == true {
            b.device_context["capabilities"]["agent_status"] = json!(false);
        }
        if b.device_context.is_null() {
            b.device_context = json!({});
        }
        // Selection comes from the authenticated request/store, including clients
        // which omit this metadata. A model never needs another dialog's history
        // to identify the selected one.
        b.device_context
            .as_object_mut()
            .ok_or_else(invalid)?
            .insert("selected_dialog".into(), selected_dialog);
        if let Some(recording) = b.device_context["recording"].as_bool() {
            observe_recording(&mut b.device_context, recording);
        }
        let mut config = s.config.clone();
        if let Some(model) = settings["settings"]["model"].as_str() {
            match &mut config.conversation_provider {
                ConversationProvider::DeepSeek {
                    model: selected, ..
                }
                | ConversationProvider::Gemini {
                    model: selected, ..
                }
                | ConversationProvider::Claude {
                    model: selected, ..
                }
                | ConversationProvider::OpenAi {
                    model: selected, ..
                } => *selected = model.to_owned(),
                ConversationProvider::Codex => config.codex_model = Some(model.to_owned()),
            }
        }
        if let ConversationProvider::DeepSeek { model, .. } = &config.conversation_provider
            && !live_requested
            && model != deepseek::MODEL
        {
            if b.device_context.is_null() {
                b.device_context = json!({});
            }
            let context = b.device_context.as_object_mut().ok_or_else(invalid)?;
            context
                .entry("capabilities")
                .or_insert_with(|| json!({}))
                .as_object_mut()
                .ok_or_else(invalid)?
                .insert("capture_photo".into(), json!(false));
            context["capabilities"]
                .as_object_mut()
                .ok_or_else(invalid)?
                .insert("view_photo".into(), json!(false));
            context.insert("vision".into(), json!({"supported":false,"reason":"The selected DeepSeek model does not support images"}));
        }
        let previous_results = {
            let db = s.store.0.lock().unwrap();
            // Live UI and adapter discovery belongs to the current view and turn.
            let mut statement = db.prepare(
                "SELECT t.name,t.result,t.turn_id FROM tools t JOIN turns r ON t.owner=r.owner AND t.turn_id=r.id
                 WHERE r.owner=?1 AND r.session=?2 AND r.status='complete'
                 AND t.name NOT IN ('app.ui','obd.setup','obd.guide','obd.status','obd.pair')
                 ORDER BY t.rowid DESC LIMIT 12"
            ).map_err(storage)?;
            let mut rows = statement
                .query_map(params![u.0, session], |r| {
                    Ok((
                        r.get::<_, String>(0)?,
                        r.get::<_, String>(1)?,
                        r.get::<_, String>(2)?,
                    ))
                })
                .map_err(storage)?
                .collect::<Result<Vec<_>, _>>()
                .map_err(storage)?;
            rows.reverse();
            rows.into_iter()
                .filter_map(|(name, result, turn_id)| {
                    serde_json::from_str::<Value>(&result)
                        .ok()
                        .filter(|result| match name.as_str() {
                            "workshop.query" => model_output::workshop_available(&b.device_context),
                            "app.navigate" => {
                                result["destination"].as_str().is_none_or(|destination| {
                                    model_output::destination_available(
                                        &b.device_context,
                                        destination,
                                    )
                                })
                            }
                            "vehicles.draft" => {
                                model_output::workshop_available(&b.device_context)
                                    || result["draft"].get("client_id").is_none()
                            }
                            _ => true,
                        })
                        .map(|v| json!({"turn_id":turn_id,"tool":name,"result":v}))
                })
                .collect::<Vec<_>>()
        };
        // A previous capture receipt is metadata, not a current image. Keep it
        // available for follow-up references without presenting it as a tool
        // already executed in this turn.
        let mut results: Vec<Value> = Vec::new();
        let mut action = Value::Null;
        let mut answer = String::new();
        let mut live = if live_requested {
            if let (Some(trace), Some(started)) = (trace.as_mut(), prepare_started) {
                trace.observe("request_prepare", started);
            }
            let functions = live_functions(&b.device_context, config_session)?;
            let path = config
                .live_voice_socket
                .as_ref()
                .ok_or_else(live_voice::unavailable)?;
            let events = live_events.clone().ok_or_else(live_voice::unavailable)?;
            let mut prepared = None;
            if let Some(preparation_id) = b.live_preparation_id {
                let selection = live_voice::Selection {
                    owner: u.0.clone(),
                    device: b.device_id,
                    revision: b.revision,
                };
                let started = trace
                    .as_mut()
                    .map(|trace| trace.begin("prepared_worker_claim"));
                prepared = s
                    .live_preparations
                    .claim(preparation_id, selection, &functions, b.id, events.clone())
                    .await;
                if let (Some(trace), Some(started)) = (trace.as_mut(), started) {
                    trace.observe(
                        if prepared.is_some() {
                            "prepared_worker_claim"
                        } else {
                            "prepared_worker_miss"
                        },
                        started,
                    );
                }
            }
            if let Some(prepared) = prepared {
                Some(prepared)
            } else {
                let started = trace.as_mut().map(|trace| trace.begin("worker_connect"));
                let connection = live_voice::connect(path).await;
                if let (Some(trace), Some(started)) = (trace.as_mut(), started) {
                    trace.observe("worker_connect", started);
                }
                let (socket, _) = connection?;
                let started = trace.as_mut().map(|trace| trace.begin("worker_setup"));
                let session = live_voice::Session::start(socket, b.id, functions, events).await;
                if let (Some(trace), Some(started)) = (trace.as_mut(), started) {
                    trace.observe("worker_setup", started);
                }
                Some(session?)
            }
        } else {
            None
        };
        // Revisioned form editing needs discovery between field changes. Keep
        // domain actions at their existing limit even when UI discovery is available.
        let max_steps = if b.device_context["capabilities"]["ui_filesystem"] == true {
            20
        } else {
            6
        };
        let max_status_updates = if status_events.is_some() { 2 } else { 0 };
        let mut status_updates = 0;
        let mut domain_actions = 0;
        for step in 0..=max_steps + max_status_updates {
            let prompt = json!({"history":history,"question":text,"attachments":references,"previous_tool_results":previous_results,"tool_results":results,"device_context":b.device_context,"configuration_dialog":config_session,"settings":settings}).to_string();
            let raw = if let Some(live) = live.as_mut() {
                let started = trace.as_mut().map(|trace| trace.begin("worker_step"));
                let output = live
                    .step(
                        prompt,
                        &images,
                        live_audio.as_deref().filter(|_| step == 0),
                        trace,
                    )
                    .await;
                if let (Some(trace), Some(started)) = (trace.as_mut(), started) {
                    trace.observe("worker_step", started);
                }
                let output = output?;
                if live_audio.is_some() && !live.transcript.trim().is_empty() {
                    text = live.transcript.trim().to_owned();
                }
                output
            } else {
                match &config.conversation_provider {
                    ConversationProvider::OpenAi { .. } => {
                        openai::run(&s, &config, &prompt, &images).await?
                    }
                    ConversationProvider::DeepSeek {
                        api_key,
                        endpoint,
                        model,
                        ..
                    } => {
                        deepseek::run(&s, &config, api_key, endpoint, model, &prompt, &images)
                            .await?
                    }
                    ConversationProvider::Gemini {
                        api_key,
                        endpoint,
                        model,
                    } => {
                        gemini::run(&s, &config, api_key, endpoint, model, &prompt, &images).await?
                    }
                    ConversationProvider::Claude { binary, model } => {
                        claude::run(&config, binary, model, &prompt, &images).await?
                    }
                    ConversationProvider::Codex
                        if config.codex_transport == CodexTransport::AppServer =>
                    {
                        codex_server::run(&s, &config, &prompt, &images).await?
                    }
                    ConversationProvider::Codex => {
                        run_codex_output(
                            &config,
                            &prompt,
                            &images,
                            Some(include_str!("garageaid_instructions.txt")),
                        )
                        .await?
                    }
                }
            };
            let output: Output = serde_json::from_str(&raw).map_err(storage)?;
            answer = output.answer;
            if output.tool == "none" {
                break;
            }
            if output.tool == "agent.status" && status_updates < max_status_updates {
                status_updates += 1;
                let result = match agent_status_event(b.id, &output.arguments) {
                    Some(event) => json!({
                        "reported": status_events.is_some_and(|events| events.try_send(event).is_ok())
                    }),
                    None => {
                        json!({"error":"Use one line of at most 32 characters for short and one of at most 72 characters or null for detail."})
                    }
                };
                results.push(json!({"tool":"agent.status","result":result}));
                if status_updates == max_status_updates {
                    b.device_context["capabilities"]["agent_status"] = json!(false);
                }
                continue;
            }
            if output.tool != "app.ui" {
                domain_actions += 1;
            }
            if step - status_updates >= max_steps || domain_actions > 6 {
                return Err(ApiError::new(
                    StatusCode::UNPROCESSABLE_ENTITY,
                    "tool_limit",
                    "Action limit reached. Clarify your request",
                ));
            }
            if output.tool == "agent.status" {
                results.push(json!({"tool":"agent.status","result":{"error":"Progress updates are unavailable. Continue with the question."}}));
                continue;
            }
            let parsed = serde_json::from_str::<Value>(&output.arguments);
            let args = if output.tool == "app.ui" {
                let args = super::ui_filesystem::canonicalize(parsed.unwrap_or(Value::Null));
                if let Err(error) = super::ui_filesystem::validate(&args) {
                    results.push(json!({"tool":"app.ui","operation":args["operation"],
                        "result":{"error":error.message,"code":error.code}}));
                    continue;
                }
                args
            } else {
                parsed.map_err(|_| invalid())?
            };
            if !args.is_object() || output.arguments.len() > 32_000 {
                return Err(invalid());
            }
            if b.device_context["setup_guide"] == true {
                return Err(ApiError::new(
                    StatusCode::BAD_REQUEST,
                    "setup_read_only",
                    "Setup guidance cannot execute actions",
                ));
            }
            if b.device_context["obd_guide_only"] == true && output.tool != "obd.guide" {
                return Err(ApiError::new(
                    StatusCode::BAD_REQUEST,
                    "guide_tool_only",
                    "Only the dongle guide is available here",
                ));
            }
            if output.tool == "obd.pair" && b.device_context["obd"]["guide"].is_object() {
                return Err(ApiError::new(
                    StatusCode::BAD_REQUEST,
                    "guide_pairing_required",
                    "Use the visible dongle guide to confirm its current selected adapter",
                ));
            }
            if output.tool == "obd.guide"
                && args["operation"] != "status"
                && results
                    .iter()
                    .any(|result| result["tool"] == "obd.guide" && result["guide_changed"] == true)
            {
                results.push(json!({"tool":"obd.guide","result":{"error":"One guide step per question. Explain the current page and wait for the person."}}));
                continue;
            }
            if output.tool == "obd.pair"
                && results.iter().any(|result| result["tool"] == "obd.pair")
            {
                results.push(json!({"tool":"obd.pair","result":{"error":"Pairing was already attempted in this turn. Check obd.status; do not repeat pairing automatically."}}));
                continue;
            }
            let capture_capability = match output.tool.as_str() {
                "app.ui" => Some("ui_filesystem"),
                "app.navigate" | "vehicles.list" | "vehicles.draft" | "vehicles.save"
                | "vehicles.select" | "workshop.query" => Some("workbench"),
                "knowledge.query" | "knowledge.report" => Some("car_knowledge"),
                "obd.guide" => Some("obd_guide"),
                "obd.status" | "obd.setup" | "obd.pair" => Some("obd"),
                "obd.read" | "obd.monitor" | "obd.present" => Some("obd_telemetry"),
                "obd.query" => Some("obd_evidence"),
                "cameras.list" | "cameras.inspect" | "cameras.select" => Some("cameras"),
                "capture.photo" => Some("capture_photo"),
                "media.view_photo" => Some("view_photo"),
                "capture.video_start" => Some("video_start"),
                "capture.video_stop" => Some("video_stop"),
                _ => None,
            };
            if output.tool == "app.ui"
                && !matches!(args["operation"].as_str(), Some("list" | "read" | "search"))
                && !results.iter().any(|r| {
                    r["tool"] == "app.ui"
                        && matches!(r["operation"].as_str(), Some("list" | "read" | "search"))
                        && r["result"].get("error").is_none()
                })
            {
                results.push(json!({"tool":"app.ui","operation":args["operation"],"result":{"error":"First use app_ui list, read or search in THIS question. Historical UI paths, definitions and revisions are stale. Discover the current page, then open the returned ordinary directory and inspect its mounted widgets."}}));
                continue;
            }
            if output.tool == "workshop.query"
                && !model_output::workshop_available(&b.device_context)
                || output.tool == "app.navigate"
                    && args["destination"].as_str().is_some_and(|destination| {
                        !model_output::destination_available(&b.device_context, destination)
                    })
            {
                results.push(json!({
                    "tool": output.tool,
                    "result": {"error": "This task is unavailable in the current app view"}
                }));
                continue;
            }
            if output.tool == "app.ui" && b.device_context["capabilities"]["ui_filesystem"] != true
            {
                results.push(json!({"tool":"app.ui","operation":args["operation"],
                    "result":{"error":"Native UI assistance is unavailable. Check Connection status in GarageAid."}}));
                continue;
            }
            if capture_capability.is_some_and(|cap| b.device_context["capabilities"][cap] != true)
                || output.tool == "obd.present"
                    && args["focus"].is_object()
                    && b.device_context["capabilities"]["obd_evidence"] != true
                || output.tool == "obd.present"
                    && args["focus"]["panel_id"].is_string()
                    && b.device_context["capabilities"]["obd_metric_panels"] != true
                || output.tool == "cameras.inspect"
                    && b.device_context["vision"]["supported"] == false
            {
                return Err(ApiError::new(
                    StatusCode::BAD_REQUEST,
                    "tool_not_allowed",
                    "Capture is unavailable on this device",
                ));
            }
            if output.tool == "media.view_photo"
                && references
                    .iter()
                    .any(|reference| reference["id"] == args["id"])
            {
                results.push(json!({"tool":output.tool,"result":{"message":"This photo is already attached in the current turn. Answer from it without capturing again"}}));
                continue;
            }
            if matches!(
                output.tool.as_str(),
                "capture.photo" | "media.view_photo" | "cameras.inspect"
            ) && (references.len() >= 12
                || images.len() >= 12
                || output.tool == "cameras.inspect"
                    && images.len() + args["ids"].as_array().map_or(0, Vec::len) > 12)
            {
                results.push(json!({"tool":output.tool,"result":{"error":"Attachment limit reached. Use the images already attached"}}));
                continue;
            }
            let started = trace.as_mut().map(|trace| trace.begin("server_tool"));
            let result = {
                let _mutation = s.mutation.lock().unwrap();
                execute_tool(
                    &s,
                    &ToolContext {
                        owner: &u.0,
                        device: &device,
                        revision: b.revision,
                        session: &session,
                        user_text: &text,
                        helper_name: b.device_context["helper_name"].as_str(),
                        is_config: config_session,
                        turn_id: Some(&id),
                        media: &b.device_context["media"],
                        sending_allowed: b.attachments.is_empty(),
                    },
                    &output.tool,
                    &args,
                )
            };
            if let (Some(trace), Some(started)) = (trace.as_mut(), started) {
                trace.observe("server_tool", started);
            }
            let result = result?;
            let tool_id = record_tool_result(
                &s.store,
                &u.0,
                &id,
                &output.tool,
                &output.arguments,
                &result,
            )?;
            if capture_capability.is_some() {
                let mut action = result["device_action"].clone();
                if matches!(output.tool.as_str(), "obd.setup" | "obd.pair") {
                    // Preserve the request used to authorize adapter setup or pairing.
                    action["confirmed_user_text"] = json!(text);
                }
                // Headset Bluetooth setup and photo transfer can outlast 30 seconds.
                // Keep ordinary actions short; all captures still die with the turn.
                if output.tool == "cameras.inspect"
                    || output.tool == "knowledge.query"
                    || output.tool == "obd.pair"
                    || output.tool == "capture.photo"
                        && b.device_context["settings"]["source"]
                            .as_str()
                            .is_some_and(valid_headset_source)
                {
                    action["expires_at"] = json!(now() + 90);
                }
                let started = trace.as_mut().map(|trace| trace.begin("device_action"));
                let received = request_capture(&s, &u.0, &id, &device, b.revision, action).await;
                if let (Some(trace), Some(started)) = (trace.as_mut(), started) {
                    trace.observe("device_action", started);
                }
                let received = received?;
                let outcome = if output.tool.starts_with("cameras.") {
                    let photos = camera_result(&received, &output.tool, &args)?;
                    let mut outcome = received.clone();
                    let mut camera_references = Vec::new();
                    for photo in photos {
                        images.push(
                            BASE64_STANDARD
                                .decode(&photo.frames[0].jpeg)
                                .map_err(|_| invalid())?,
                        );
                        let reference = json!({"id":photo.id,"kind":"photo","source":photo.source,"timestamps_ms":[0],"transcript":""});
                        references.push(reference.clone());
                        camera_references.push(reference);
                    }
                    if let Some(object) = outcome.as_object_mut() {
                        object.remove("attachments");
                        object.insert("views".into(), json!(camera_references));
                    }
                    if output.tool == "cameras.select" && outcome["selected"].is_string() {
                        let video = outcome["cameras"].as_array().is_some_and(|rows| {
                            rows.iter()
                                .any(|row| row["id"] == outcome["selected"] && row["video"] == true)
                        });
                        b.device_context["cameras"] = outcome.clone();
                        b.device_context["settings"]["source"] = outcome["selected"].clone();
                        b.device_context["settings"]["photo_source"] = outcome["selected"].clone();
                        b.device_context["settings"]["video_source"] = if video {
                            outcome["selected"].clone()
                        } else {
                            json!("")
                        };
                        b.device_context["capabilities"]["video_start"] = json!(video);
                    }
                    outcome
                } else if matches!(output.tool.as_str(), "capture.photo" | "media.view_photo")
                    && received
                        .get("attachment")
                        .is_some_and(|value| !value.is_null())
                {
                    let photo = photo_result(&received)?.ok_or_else(invalid)?;
                    images.push(
                        BASE64_STANDARD
                            .decode(&photo.frames[0].jpeg)
                            .map_err(|_| invalid())?,
                    );
                    let reference = json!({"id":photo.id,"kind":"photo","source":photo.source,"timestamps_ms":[0],"transcript":""});
                    references.push(reference.clone());
                    let message = if output.tool == "capture.photo" {
                        "Fresh photo received. Answer the original question using the image"
                    } else {
                        "Existing photo received without a new capture. Answer the original question using this image"
                    };
                    json!({"attachment":reference,"message":message})
                } else {
                    received
                };
                if output.tool.starts_with("obd.") && outcome.get("error").is_none() {
                    b.device_context["obd"] = outcome.clone();
                    if output.tool == "obd.setup" && outcome["guide"].is_object() {
                        b.device_context["capabilities"]["obd_guide"] = json!(true);
                    }
                }
                if matches!(
                    output.tool.as_str(),
                    "capture.video_start" | "capture.video_stop"
                ) && let Some(recording) = outcome["recording"].as_bool()
                {
                    // The initial context predates this authenticated receipt.
                    // Revoke impossible operations; never grant a new capability.
                    observe_recording(&mut b.device_context, recording);
                }
                s.store
                    .0
                    .lock()
                    .unwrap()
                    .execute(
                        "UPDATE tools SET result=?3 WHERE owner=?1 AND id=?2",
                        params![u.0, tool_id, outcome.to_string()],
                    )
                    .map_err(storage)?;
                results.push(json!({"tool":output.tool,"operation":args["operation"],"result":outcome,"guide_changed":output.tool == "obd.guide" && args["operation"] != "status"}));
                continue;
            }
            if result.get("device_action").is_some() {
                action = result["device_action"].clone();
                break;
            }
            results.push(json!({"tool":output.tool,"result":result}));
        }
        if answer.trim().is_empty() {
            answer = "Action prepared".into();
        }
        if let Some(failure) = super::ui_filesystem::last_failure(&results) {
            let detail = failure["message"]
                .as_str()
                .or_else(|| failure["error"].as_str())
                .unwrap_or("Rediscover the current page before trying again.");
            answer = format!(
                "I couldn't complete the UI action. {} Your earlier accepted actions are kept.",
                detail.chars().take(400).collect::<String>()
            );
        }
        let save_started = trace.as_mut().map(|trace| trace.begin("save_response"));
        let mut assistant_search_row = None;
        let mut response = json!({"request_id":b.id,"session_id":b.session_id,"revision":b.revision,"transcript":text,"answer":answer,"action":action,"voice_provider":if live_requested { "GEMINI_LIVE" } else { "LOCAL" }});
        {
            let mut db = s.store.0.lock().unwrap();
            let tx = db.transaction().map_err(storage)?;
            let valid:bool=tx.query_row("SELECT EXISTS(SELECT 1 FROM turns t JOIN devices d ON t.owner=d.owner AND t.device=d.id WHERE t.owner=?1 AND t.id=?2 AND t.status='running' AND d.revision=t.revision AND d.selected=t.session)",params![u.0,id],|r|r.get(0)).map_err(storage)?;
            if !valid {
                return Err(storage("cancelled"));
            }
            let session_exists: bool = tx
                .query_row(
                    "SELECT EXISTS(SELECT 1 FROM sessions WHERE owner=?1 AND id=?2)",
                    params![u.0, session],
                    |r| r.get(0),
                )
                .map_err(storage)?;
            if session_exists {
                for (role, content, suffix) in [
                    ("user", text.as_str(), "user"),
                    ("assistant", answer.as_str(), "assistant"),
                ] {
                    tx.execute(
                        "INSERT INTO messages VALUES(?1,?2,?3,?4,?5,?6)",
                        params![
                            u.0,
                            if suffix == "user" {
                                id.clone()
                            } else {
                                format!("{id}:{suffix}")
                            },
                            session,
                            role,
                            content,
                            now()
                        ],
                    )
                    .map_err(storage)?;
                    tx.execute(
                        "INSERT INTO search VALUES(?1,?2,?3)",
                        params![u.0, session, content],
                    )
                    .map_err(storage)?;
                    if role == "assistant" {
                        assistant_search_row = Some(tx.last_insert_rowid());
                    }
                }
            }
            for reference in references {
                tx.execute(
                    "INSERT INTO attachments VALUES(?1,?2,?3,?4,?5)",
                    params![
                        u.0,
                        reference["id"].as_str(),
                        session,
                        id,
                        reference.to_string()
                    ],
                )
                .map_err(storage)?;
            }
            tx.execute(
                "UPDATE turns SET status='complete',response=?3 WHERE owner=?1 AND id=?2",
                params![u.0, id, response.to_string()],
            )
            .map_err(storage)?;
            tx.commit().map_err(storage)?;
        }
        if let (Some(trace), Some(started)) = (trace.as_mut(), save_started) {
            trace.observe("save_response", started);
        }
        // Save the action receipt before asking Live for optional narration. A
        // provider disconnect or cancellation must not hide committed effects.
        if !action.is_null()
            && let Some(live) = live.as_mut()
        {
            let context = json!({"tool_result":{"device_action":action},"status":"The action is prepared but has not yet been applied on the device. Say this briefly. Do not call more tools in this turn."}).to_string();
            let started = trace
                .as_mut()
                .map(|trace| trace.begin("optional_narration"));
            let narration = live.step(context, &images, None, trace).await;
            if let (Some(trace), Some(started)) = (trace.as_mut(), started) {
                trace.observe("optional_narration", started);
            }
            if narration.is_err()
                && let Some(trace) = trace.as_mut()
            {
                trace.outcome("success_without_narration");
            }
            if let Ok(raw) = narration
                && let Ok(spoken) = serde_json::from_str::<Output>(&raw)
                && spoken.tool == "none"
                && !spoken.answer.trim().is_empty()
            {
                let mut narrated = response.clone();
                narrated["answer"] = json!(spoken.answer);
                // Publish narration consistently, retaining the durable fallback on failure.
                if persist_narration(
                    &s.store,
                    &u.0,
                    &id,
                    &session,
                    assistant_search_row,
                    &narrated,
                )
                .unwrap_or(false)
                {
                    response = narrated;
                }
            }
        }
        Ok(Json(response))
    };
    tokio::select! {
        result = timeout(Duration::from_secs(150), operation) => {
            result.map_err(|_| ApiError::new(StatusCode::GATEWAY_TIMEOUT, "turn_timeout", "Dialog timed out"))?
        }
        _ = receiver.changed() => {
            if let Some(trace) = trace {
                trace.outcome("cancelled");
            }
            Err(storage("cancelled"))
        }
    }
}
pub(super) async fn cancel(
    State(s): State<AppState>,
    Extension(u): Extension<Identity>,
    Path(id): Path<Uuid>,
) -> Result<Json<Value>, ApiError> {
    let _mutation = s.mutation.lock().unwrap();
    if let Some(sender) = s.active.lock().unwrap().get(&format!("{}:{id}", u.0)) {
        let _ = sender.send(true);
    }
    s.store
        .0
        .lock()
        .unwrap()
        .execute(
            "UPDATE turns SET status='cancelled' WHERE owner=?1 AND id=?2 AND status='running'",
            params![u.0, id.to_string()],
        )
        .map_err(storage)?;
    Ok(Json(json!({"cancelled":id})))
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Output {
    answer: String,
    tool: String,
    arguments: String,
}

fn agent_status_event(id: Uuid, arguments: &str) -> Option<Value> {
    #[derive(Deserialize)]
    #[serde(deny_unknown_fields)]
    struct Status {
        short: String,
        detail: Option<String>,
    }

    fn valid_line(text: &str, max_chars: usize) -> bool {
        !text.trim().is_empty()
            && text.chars().count() <= max_chars
            && !text
                .chars()
                .any(|ch| ch.is_control() || (ch.is_whitespace() && ch != ' '))
    }

    let status: Status = serde_json::from_str(arguments).ok()?;
    if !valid_line(&status.short, 32)
        || status
            .detail
            .as_deref()
            .is_some_and(|detail| !valid_line(detail, 72))
    {
        return None;
    }
    Some(json!({
        "type":"agent_status", "request_id":id, "short":status.short.trim(),
        "detail":status.detail.as_deref().map(str::trim)
    }))
}

fn persist_narration(
    store: &store::Store,
    owner: &str,
    turn_id: &str,
    session: &str,
    search_row: Option<i64>,
    response: &Value,
) -> Result<bool, ApiError> {
    let mut db = store.0.lock().unwrap();
    let tx = db.transaction().map_err(storage)?;
    if tx
        .execute(
            "UPDATE turns SET response=?3 WHERE owner=?1 AND id=?2 AND status='complete'",
            params![owner, turn_id, response.to_string()],
        )
        .map_err(storage)?
        == 0
    {
        return Ok(false);
    }
    if let Some(row) = search_row {
        let updated = tx
            .execute(
                "UPDATE messages SET text=?3 WHERE owner=?1 AND id=?2",
                params![
                    owner,
                    format!("{turn_id}:assistant"),
                    response["answer"].as_str()
                ],
            )
            .map_err(storage)?;
        if updated == 1 {
            tx.execute(
                "UPDATE search SET text=?4 WHERE rowid=?1 AND owner=?2 AND session=?3",
                params![row, owner, session, response["answer"].as_str()],
            )
            .map_err(storage)?;
        }
    }
    tx.commit().map_err(storage)?;
    Ok(true)
}

fn valid_device_context(context: &Value) -> bool {
    context.is_null()
        || context.as_object().is_some_and(|object| {
            ["settings", "capabilities"].iter().all(|key| {
                object
                    .get(*key)
                    .is_none_or(|value| value.is_null() || value.is_object())
            })
        })
}

fn record_tool_result(
    store: &store::Store,
    owner: &str,
    turn_id: &str,
    name: &str,
    arguments: &str,
    result: &Value,
) -> Result<String, ApiError> {
    let tool_id = Uuid::new_v4().to_string();
    // This statement and session deletion serialize on the database lock. If
    // deletion won after execution, never recreate its private tool receipt.
    let inserted = store.0.lock().unwrap().execute(
        "INSERT INTO tools SELECT ?1,?2,?3,?4,?5,?6 WHERE EXISTS(SELECT 1 FROM turns WHERE owner=?1 AND id=?3 AND status='running')",
        params![owner, tool_id, turn_id, name, arguments, result.to_string()],
    ).map_err(storage)?;
    if inserted != 1 {
        return Err(storage("cancelled tool"));
    }
    Ok(tool_id)
}

fn observe_recording(context: &mut Value, recording: bool) {
    context["recording"] = json!(recording);
    if let Some(capabilities) = context
        .get_mut("capabilities")
        .and_then(Value::as_object_mut)
    {
        if recording {
            capabilities.insert("capture_photo".into(), json!(false));
        }
        capabilities.insert(
            if recording {
                "video_start"
            } else {
                "video_stop"
            }
            .into(),
            json!(false),
        );
    }
}
fn text_arg<'a>(args: &'a Value, name: &str) -> Result<&'a str, ApiError> {
    args[name]
        .as_str()
        .filter(|s| s.len() <= 400)
        .ok_or_else(invalid)
}
fn ids(args: &Value) -> Result<Vec<String>, ApiError> {
    let list = args["ids"].as_array().ok_or_else(invalid)?;
    if list.is_empty() || list.len() > 100 {
        return Err(invalid());
    }
    list.iter()
        .map(|v| {
            v.as_str()
                .filter(|s| Uuid::parse_str(s).is_ok())
                .map(str::to_owned)
                .ok_or_else(invalid)
        })
        .collect()
}
fn device_action(name: &str, args: &Value, revision: i64) -> Value {
    json!({"device_action":{"id":Uuid::new_v4(),"name":name,"arguments":args,"revision":revision,"expires_at":now()+30}})
}
struct ToolContext<'a> {
    owner: &'a str,
    device: &'a str,
    revision: i64,
    session: &'a str,
    user_text: &'a str,
    helper_name: Option<&'a str>,
    is_config: bool,
    turn_id: Option<&'a str>,
    media: &'a Value,
    sending_allowed: bool,
}
fn validate_obd_guide(args: &Value) -> Result<(), ApiError> {
    let object = args.as_object().ok_or_else(invalid)?;
    if object.len() != 4
        || ["token", "operation", "value", "detail"]
            .iter()
            .any(|key| !args[key].is_string() || args[key].as_str().unwrap().len() > 2048)
        || ![
            "status",
            "next",
            "back",
            "choose_transport",
            "select_device",
            "set_endpoint",
            "set_baud",
            "enter_address",
            "request_action",
            "edit_settings",
        ]
        .contains(&args["operation"].as_str().unwrap())
        || args["operation"] != "status" && args["token"].as_str().unwrap().is_empty()
    {
        return Err(invalid());
    }
    Ok(())
}

fn validate_workbench_tool(name: &str, args: &Value) -> Result<(), ApiError> {
    let object = args.as_object().ok_or_else(invalid)?;
    let valid = match name {
        "app.navigate" => {
            object.len() == 1
                && matches!(
                    args["destination"].as_str(),
                    Some(
                        "home"
                            | "vehicles"
                            | "diagnostics"
                            | "metrics"
                            | "saved-scans"
                            | "obd-connection"
                            | "library"
                            | "sessions"
                            | "capture"
                            | "configuration"
                            | "clients"
                            | "worklog"
                            | "tools"
                    )
                )
        }
        "vehicles.list" => object.is_empty(),
        "vehicles.select" => {
            object.len() == 1
                && args["id"]
                    .as_str()
                    .is_some_and(|id| id.is_empty() || Uuid::parse_str(id).is_ok())
        }
        "vehicles.save" => {
            object.len() == 1 && args["draft_revision"].as_i64().is_some_and(|r| r >= 0)
        }
        "vehicles.draft" => {
            object.len() == 3
                && args["draft_revision"].as_i64().is_some_and(|r| r >= 0)
                && args["id"]
                    .as_str()
                    .is_some_and(|id| id.is_empty() || Uuid::parse_str(id).is_ok())
                && args["fields"].as_str().is_some_and(|fields| {
                    fields.len() <= 12000
                        && serde_json::from_str::<Value>(fields)
                            .ok()
                            .and_then(|v| v.as_object().cloned())
                            .is_some_and(|o| {
                                !o.is_empty()
                                    && o.iter().all(|(k, v)| {
                                        ["make", "model", "year", "vin", "notes"]
                                            .contains(&k.as_str())
                                            && v.is_string()
                                            && v.as_str().unwrap().len()
                                                <= if k == "notes" { 4000 } else { 128 }
                                    })
                            })
                })
        }
        "workshop.query" => {
            object.len() == 2
                && matches!(args["kind"].as_str(), Some("clients" | "jobs" | "entries"))
                && args["id"]
                    .as_str()
                    .is_some_and(|id| id.is_empty() || Uuid::parse_str(id).is_ok())
        }
        _ => false,
    };
    if valid { Ok(()) } else { Err(invalid()) }
}

fn execute_tool(
    s: &AppState,
    ctx: &ToolContext<'_>,
    name: &str,
    args: &Value,
) -> Result<Value, ApiError> {
    let ToolContext {
        owner,
        device,
        revision,
        session,
        user_text,
        helper_name,
        is_config,
        turn_id,
        media,
        sending_allowed,
    } = *ctx;
    {
        let db = s.store.0.lock().unwrap();
        let valid:bool=db.query_row("SELECT EXISTS(SELECT 1 FROM devices WHERE owner=?1 AND id=?2 AND revision=?3 AND (selected=?4 OR (selected IS NULL AND ?4='')))",params![owner,device,revision,session],|r|r.get(0)).map_err(storage)?;
        if !valid {
            return Err(storage("stale tool"));
        }
        if let Some(id) = turn_id {
            let running:bool=db.query_row("SELECT EXISTS(SELECT 1 FROM turns WHERE owner=?1 AND id=?2 AND status='running')",params![owner,id],|r|r.get(0)).map_err(storage)?;
            if !running {
                return Err(storage("cancelled tool"));
            }
        }
    }
    if is_config
        && matches!(
            name,
            "app.ui"
                | "app.navigate"
                | "vehicles.list"
                | "vehicles.draft"
                | "vehicles.save"
                | "vehicles.select"
                | "workshop.query"
                | "obd.read"
                | "obd.monitor"
                | "obd.present"
                | "obd.query"
                | "knowledge.query"
                | "knowledge.report"
        )
    {
        return Err(invalid());
    }
    match name {
        "app.ui" | "app.navigate" | "vehicles.list" | "vehicles.draft" | "vehicles.save"
        | "vehicles.select" | "workshop.query"
            if turn_id.is_some() && !is_config =>
        {
            if name == "app.ui" {
                super::ui_filesystem::validate(args)?;
            } else {
                validate_workbench_tool(name, args)?;
            }
            let mut result = device_action(name, args, revision);
            result["device_action"]["confirmed_user_text"] = json!(user_text);
            Ok(result)
        }
        "knowledge.query" | "knowledge.report" if turn_id.is_some() && !is_config => {
            super::knowledge::validate_tool(name, args)?;
            if name == "knowledge.report"
                && args["operation"] == "submit"
                && without_helper_name(&spoken(user_text), helper_name) != "submit package issue"
            {
                return Err(ApiError::new(
                    StatusCode::BAD_REQUEST,
                    "package_issue_confirmation_required",
                    "Review the saved draft, then say: Submit package issue",
                ));
            }
            Ok(device_action(name, args, revision))
        }
        "obd.guide" if turn_id.is_some() => {
            validate_obd_guide(args)?;
            Ok(device_action(name, args, revision))
        }
        "obd.status" | "obd.setup" | "obd.pair" | "obd.read" | "obd.monitor" | "obd.present"
        | "obd.query"
            if turn_id.is_some()
                && (matches!(
                    name,
                    "obd.read" | "obd.monitor" | "obd.present" | "obd.query"
                ) || args.as_object().is_some_and(|a| a.is_empty())) =>
        {
            if matches!(
                name,
                "obd.read" | "obd.monitor" | "obd.present" | "obd.query"
            ) {
                super::obd_telemetry::validate_tool(name, args)?;
            }
            if name == "obd.pair"
                && ![
                    "pair selected adapter",
                    "pair the selected adapter",
                    "pair selected obd adapter",
                    "pair the selected obd adapter",
                ]
                .contains(&without_helper_name(&spoken(user_text), helper_name))
            {
                return Err(ApiError::new(
                    StatusCode::BAD_REQUEST,
                    "pairing_confirmation_required",
                    "Select your adapter in OBD setup, then say: Pair selected adapter",
                ));
            }
            let mut result = device_action(name, args, revision);
            if matches!(name, "obd.setup" | "obd.pair") {
                result["device_action"]["confirmed_user_text"] = json!(user_text);
            }
            Ok(result)
        }
        "diagnostics.query" if !is_config && args["operation"] == "vehicles" => {
            vehicles::query(&s.store, owner, args)
        }
        "diagnostics.query" if !is_config => diagnostics::query_with_roots(
            s.config.diagnostics_root.as_deref(),
            &s.config.diagnostics_data_root(),
            args,
            owner,
        ),
        "diagnostics.toyota_vehicle" if !is_config => {
            toyota_vehicle::query(s.config.diagnostics_root.as_deref(), args)
        }
        "diagnostics.toyota_vin" if !is_config => {
            toyota_vin::query(s.config.diagnostics_root.as_deref(), args)
        }
        "diagnostics.honda_read" if !is_config => honda_read::query(
            s.config.diagnostics_root.as_deref(),
            &s.config.diagnostics_data_root(),
            owner,
            args,
        ),
        "diagnostics.toyota_legacy_read" if !is_config => {
            toyota_legacy_read::query(s.config.diagnostics_root.as_deref(), args)
        }
        "diagnostics.module_reads" if !is_config => module_reads::query(args),
        "diagnostics.toyota_did" if !is_config => {
            toyota_did::query(s.config.diagnostics_root.as_deref(), args)
        }
        "diagnostics.phone_analysis" if !is_config => phone_analysis::query_with_roots(
            s.config.diagnostics_root.as_deref(),
            &s.config.diagnostics_data_root(),
            args,
            owner,
        ),
        "media.view_photo" if turn_id.is_some() && !is_config => {
            let id = text_arg(args, "id")?;
            if args.as_object().is_none_or(|args| args.len() != 1)
                || Uuid::parse_str(id).is_err()
                || !media.as_array().is_some_and(|items| {
                    items.iter().any(|item| {
                        item["id"] == id && item["kind"] == "photo" && item["can_view"] == true
                    })
                })
            {
                return Err(invalid());
            }
            Ok(device_action(name, args, revision))
        }
        "cameras.list"
            if turn_id.is_some()
                && !is_config
                && args.as_object().is_some_and(|a| a.is_empty()) =>
        {
            Ok(device_action(name, args, revision))
        }
        "cameras.select"
            if turn_id.is_some()
                && !is_config
                && args.as_object().is_some_and(|a| a.len() == 1)
                && args["id"]
                    .as_str()
                    .is_some_and(|id| !id.is_empty() && id.len() <= 200) =>
        {
            Ok(device_action(name, args, revision))
        }
        "cameras.inspect"
            if turn_id.is_some()
                && !is_config
                && args.as_object().is_some_and(|a| a.len() == 1)
                && args["ids"].as_array().is_some_and(|ids| {
                    !ids.is_empty()
                        && ids.len() <= 4
                        && ids.iter().all(|id| {
                            id.as_str()
                                .is_some_and(|id| !id.is_empty() && id.len() <= 200)
                        })
                        && ids.iter().enumerate().all(|(i, id)| !ids[..i].contains(id))
                }) =>
        {
            Ok(device_action(name, args, revision))
        }
        "capture.photo" | "capture.video_start" | "capture.video_stop"
            if turn_id.is_some()
                && !is_config
                && args.as_object().is_some_and(|a| a.is_empty()) =>
        {
            Ok(device_action(name, args, revision))
        }
        "sessions.search" => s
            .store
            .sessions(owner, text_arg(args, "query")?)
            .map_err(storage),
        "sessions.create" => {
            let id = Uuid::new_v4().to_string();
            s.store
                .create(owner, &id, text_arg(args, "title")?, false)
                .map_err(storage)?;
            Ok(device_action(
                "sessions.switch",
                &json!({"id":id}),
                revision,
            ))
        }
        "sessions.switch" => {
            let id = text_arg(args, "id")?;
            s.store.history(owner, id, 1).map_err(storage)?;
            Ok(device_action(name, args, revision))
        }
        "sessions.close" => {
            s.store
                .0
                .lock()
                .unwrap()
                .execute(
                    "UPDATE sessions SET closed=?3 WHERE owner=?1 AND id=?2",
                    params![owner, session, now()],
                )
                .map_err(storage)?;
            Ok(device_action(name, args, revision))
        }
        "sessions.delete_preview" => {
            let targets = ids(args)?;
            let db = s.store.0.lock().unwrap();
            let mut exact = Vec::new();
            for id in &targets {
                let row=db.query_row("SELECT title,created FROM sessions WHERE owner=?1 AND id=?2",params![owner,id],|r|Ok(json!({"id":id,"title":r.get::<_,String>(0)?,"created":r.get::<_,i64>(1)?}))).map_err(storage)?;
                exact.push(row);
            }
            let id = Uuid::new_v4().to_string();
            db.execute(
                "INSERT INTO confirmations VALUES(?1,?2,?3,?4,?5,?6)",
                params![
                    owner,
                    id,
                    device,
                    revision,
                    json!(targets).to_string(),
                    now() + 30
                ],
            )
            .map_err(storage)?;
            Ok(
                json!({"confirmation_id":id,"targets":exact,"expires_at":now()+30,"device_action":device_action("sessions.delete_preview",&json!({"confirmation_id":id,"ids":targets,"targets":exact}),revision)["device_action"]}),
            )
        }
        "sessions.delete_confirm" => {
            if without_helper_name(&spoken(user_text), helper_name) != "confirm deletion" {
                return Err(invalid());
            }
            let mut db = s.store.0.lock().unwrap();
            let tx = db.transaction().map_err(storage)?;
            let targets:String=tx.query_row("SELECT targets FROM confirmations WHERE owner=?1 AND id=?2 AND device=?3 AND revision=?4 AND expires>=?5",params![owner,text_arg(args,"confirmation_id")?,device,revision,now()],|r|r.get(0)).map_err(storage)?;
            let targets: Vec<String> = serde_json::from_str(&targets).map_err(storage)?;
            for target in &targets {
                let mut statement = tx
                    .prepare("SELECT id FROM turns WHERE owner=?1 AND session=?2 AND id!=?3")
                    .map_err(storage)?;
                let obsolete: Vec<String> = statement
                    .query_map(params![owner, target, turn_id.unwrap_or("")], |r| r.get(0))
                    .map_err(storage)?
                    .collect::<Result<_, _>>()
                    .map_err(storage)?;
                drop(statement);
                for id in obsolete {
                    if let Some(sender) = s.active.lock().unwrap().get(&format!("{owner}:{id}")) {
                        let _ = sender.send(true);
                    }
                    tx.execute(
                        "DELETE FROM tools WHERE owner=?1 AND turn_id=?2",
                        params![owner, id],
                    )
                    .map_err(storage)?;
                    tx.execute(
                        "DELETE FROM turns WHERE owner=?1 AND id=?2",
                        params![owner, id],
                    )
                    .map_err(storage)?;
                }
                for table in ["messages", "search", "attachments"] {
                    tx.execute(
                        &format!("DELETE FROM {table} WHERE owner=?1 AND session=?2"),
                        params![owner, target],
                    )
                    .map_err(storage)?;
                }
                tx.execute(
                    "DELETE FROM sessions WHERE owner=?1 AND id=?2",
                    params![owner, target],
                )
                .map_err(storage)?;
            }
            tx.execute(
                "DELETE FROM confirmations WHERE owner=?1 AND device=?2",
                params![owner, device],
            )
            .map_err(storage)?;
            tx.commit().map_err(storage)?;
            Ok(device_action(
                "sessions.deleted",
                &json!({"ids":targets}),
                revision,
            ))
        }
        "configuration.read" if is_config => read_settings(s, owner),
        "configuration.propose" if is_config => {
            let settings = &args["settings"];
            validate_settings(s, settings)?;
            let current = read_settings(s, owner)?;
            let id = Uuid::new_v4().to_string();
            s.store
                .0
                .lock()
                .unwrap()
                .execute(
                    "INSERT INTO proposals VALUES(?1,?2,?3,?4,?5,?6,?7,?8)",
                    params![
                        owner,
                        id,
                        current["revision"].as_i64(),
                        settings.to_string(),
                        now() + 30,
                        device,
                        revision,
                        session
                    ],
                )
                .map_err(storage)?;
            Ok(
                json!({"proposal_id":id,"settings":settings,"expires_at":now()+30,"device_action":device_action("configuration.proposed",&json!({"proposal_id":id,"settings":settings}),revision)["device_action"]}),
            )
        }
        "configuration.apply" if is_config => {
            if without_helper_name(&spoken(user_text), helper_name) != "apply settings" {
                return Err(invalid());
            }
            let mut db = s.store.0.lock().unwrap();
            let tx = db.transaction().map_err(storage)?;
            let (rev,settings):(i64,String)=tx.query_row("SELECT revision,settings FROM proposals WHERE owner=?1 AND id=?2 AND expires>=?3 AND device=?4 AND selection_revision=?5 AND session=?6",params![owner,text_arg(args,"proposal_id")?,now(),device,revision,session],|r|Ok((r.get(0)?,r.get(1)?))).map_err(storage)?;
            let current: i64 = tx
                .query_row(
                    "SELECT revision FROM configuration WHERE owner=?1",
                    [owner],
                    |r| r.get(0),
                )
                .optional()
                .map_err(storage)?
                .unwrap_or(0);
            if current != rev {
                return Err(storage("config revision"));
            }
            let proposal: Value = serde_json::from_str(&settings).map_err(storage)?;
            // Deployment policy/provider may have changed since the preview.
            validate_settings(s, &proposal)?;
            let mut merged: Value = tx
                .query_row(
                    "SELECT settings FROM configuration WHERE owner=?1",
                    [owner],
                    |r| r.get::<_, String>(0),
                )
                .optional()
                .map_err(storage)?
                .and_then(|v| serde_json::from_str(&v).ok())
                .unwrap_or(json!({}));
            for key in ["model", "answer_style", "context_budget"] {
                if let Some(v) = proposal.get(key) {
                    merged[key] = v.clone();
                }
            }
            tx.execute("INSERT INTO configuration VALUES(?1,?2,?3) ON CONFLICT(owner) DO UPDATE SET revision=excluded.revision,settings=excluded.settings",params![owner,rev+1,merged.to_string()]).map_err(storage)?;
            tx.execute("DELETE FROM proposals WHERE owner=?1", [owner])
                .map_err(storage)?;
            tx.commit().map_err(storage)?;
            Ok(device_action(
                "configuration.applied",
                &json!({"settings":proposal,"backend_revision":rev+1}),
                revision,
            ))
        }
        "configuration.start" | "configuration.finish" | "sleep" => {
            Ok(device_action(name, args, revision))
        }
        "media.search" => {
            let query = text_arg(args, "query")?.to_lowercase().replace('ё', "е");
            let items = media
                .as_array()
                .map(|items| {
                    items
                        .iter()
                        .filter(|item| {
                            query.is_empty()
                                || item["label"]
                                    .as_str()
                                    .unwrap_or("")
                                    .to_lowercase()
                                    .replace('ё', "е")
                                    .contains(&query)
                        })
                        .cloned()
                        .collect::<Vec<_>>()
                })
                .unwrap_or_default();
            Ok(
                json!({"items":items,"inventory_limit":100,"instruction":"Metadata of recent local files; original files have not been sent. For the latest photo or video use an empty query and choose by type and time."}),
            )
        }
        "media.rename" | "media.stage" | "media.unstage" | "media.delete_preview" => {
            Ok(device_action(name, args, revision))
        }
        "messages.send" if sending_allowed => {
            let words = spoken(user_text);
            let words = without_helper_name(&words, helper_name);
            if !["send ", "forward ", "send ", "send "]
                .iter()
                .any(|prefix| words.starts_with(prefix))
            {
                return Err(invalid());
            }
            ids(args)?;
            let question = args["question"].as_str().ok_or_else(invalid)?;
            if question.trim().is_empty() || question.len() > 16_000 {
                return Err(invalid());
            }
            Ok(device_action(name, args, revision))
        }
        _ => Err(ApiError::new(
            StatusCode::BAD_REQUEST,
            "tool_not_allowed",
            "This action is unavailable",
        )),
    }
}
fn validate_settings(s: &AppState, settings: &Value) -> Result<(), ApiError> {
    let obj = settings.as_object().ok_or_else(invalid)?;
    if obj.is_empty() {
        return Err(invalid());
    }
    for (key, value) in obj {
        let valid = match key.as_str() {
            "model" => value.as_str().is_some_and(|value| allowed_model(s, value)),
            "answer_style" => value
                .as_str()
                .is_some_and(|v| ["brief", "detailed"].contains(&v)),
            "context_budget" => value.as_u64().is_some_and(|v| (2000..=60_000).contains(&v)),
            "transcription_provider" => value
                .as_str()
                .is_some_and(|v| ["VOSK", "ANDROID", "OPENAI"].contains(&v)),
            "tts_rate" => value.as_f64().is_some_and(|v| (0.5..=2.).contains(&v)),
            "tts_voice" | "source" => value
                .as_str()
                .is_some_and(|v| !v.is_empty() && v.len() < 200),
            "recording_seconds" => value.as_u64().is_some_and(|v| (5..=120).contains(&v)),
            "recording_mib" => value.as_u64().is_some_and(|v| (5..=200).contains(&v)),
            _ => false,
        };
        if !valid {
            return Err(invalid());
        }
    }
    Ok(())
}
fn allowed_model(s: &AppState, model: &str) -> bool {
    match &s.config.conversation_provider {
        ConversationProvider::OpenAi {
            model: selected, ..
        } => {
            model_output::valid_model(model, "gpt-")
                && (model == selected
                    || crate::environment::var("GARAGEAID_ALLOWED_OPENAI_MODELS")
                        .unwrap_or_default()
                        .split(',')
                        .any(|m| m.trim() == model))
        }
        ConversationProvider::DeepSeek { .. } => deepseek::MODELS.contains(&model),
        ConversationProvider::Gemini {
            model: selected, ..
        } => {
            model_output::valid_model(model, "gemini-")
                && (model == selected
                    || crate::environment::var("GARAGEAID_ALLOWED_GEMINI_MODELS")
                        .unwrap_or_default()
                        .split(',')
                        .any(|m| m.trim() == model))
        }
        ConversationProvider::Claude {
            model: selected, ..
        } => {
            model_output::valid_model(model, "claude-")
                && (model == selected
                    || crate::environment::var("GARAGEAID_ALLOWED_CLAUDE_MODELS")
                        .unwrap_or_default()
                        .split(',')
                        .any(|m| m.trim() == model))
        }
        ConversationProvider::Codex => {
            !model.is_empty()
                && (s.config.codex_model.as_deref() == Some(model)
                    || crate::environment::var("GARAGEAID_ALLOWED_MODELS")
                        .unwrap_or_default()
                        .split(',')
                        .any(|m| m.trim() == model))
        }
    }
}
fn read_settings(s: &AppState, owner: &str) -> Result<Value, ApiError> {
    let saved: Option<(i64, String)> = s
        .store
        .0
        .lock()
        .unwrap()
        .query_row(
            "SELECT revision,settings FROM configuration WHERE owner=?1",
            [owner],
            |r| Ok((r.get(0)?, r.get(1)?)),
        )
        .optional()
        .map_err(storage)?;
    let mut result = if let Some((revision, settings)) = saved {
        json!({"revision":revision,"settings":serde_json::from_str::<Value>(&settings).map_err(storage)?})
    } else {
        json!({"revision":0,"settings":{}})
    };
    if let Some(model) = result["settings"]["model"].as_str().map(str::to_owned)
        && !allowed_model(s, &model)
    {
        // Preserve deployment/provider-specific overrides in SQLite for rollback,
        // but never claim an incompatible saved model is currently in use.
        result["settings"]
            .as_object_mut()
            .ok_or_else(invalid)?
            .remove("model");
        result["inactive_model_override"] = json!(model);
    }
    match &s.config.conversation_provider {
        ConversationProvider::OpenAi {
            model,
            service_tier,
            ..
        } => {
            result["provider"] = json!("openai");
            result["requested_service_tier"] = json!(service_tier);
            result["effective_model"] = result["settings"]
                .get("model")
                .cloned()
                .unwrap_or_else(|| json!(model));
        }
        ConversationProvider::DeepSeek { model, .. } => {
            result["provider"] = json!("deepseek");
            result["effective_model"] = result["settings"]
                .get("model")
                .cloned()
                .unwrap_or_else(|| json!(model));
        }
        ConversationProvider::Gemini { model, .. } => {
            result["provider"] = json!("gemini");
            result["effective_model"] = result["settings"]
                .get("model")
                .cloned()
                .unwrap_or_else(|| json!(model));
        }
        ConversationProvider::Claude { model, .. } => {
            result["provider"] = json!("claude");
            result["effective_model"] = result["settings"]
                .get("model")
                .cloned()
                .unwrap_or_else(|| json!(model));
        }
        ConversationProvider::Codex => {
            result["provider"] = json!("codex");
            result["effective_model"] = result["settings"]
                .get("model")
                .cloned()
                .or_else(|| s.config.codex_model.as_ref().map(|model| json!(model)))
                .unwrap_or_else(|| {
                    include_str!("codex_profile.txt")
                        .lines()
                        .find_map(|line| line.strip_prefix("model="))
                        .and_then(|value| serde_json::from_str::<Value>(value).ok())
                        .unwrap_or(Value::Null)
                });
        }
    }
    Ok(result)
}
async fn configuration(
    State(s): State<AppState>,
    Extension(u): Extension<Identity>,
) -> Result<Json<Value>, ApiError> {
    Ok(Json(read_settings(&s, &u.0)?))
}
#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
pub(super) struct ToolResult {
    id: Uuid,
    pub(super) turn_id: Uuid,
    revision: i64,
    result: Value,
    expires_at: i64,
}
fn photo_result(value: &Value) -> Result<Option<Attachment>, ApiError> {
    #[derive(Deserialize)]
    #[serde(deny_unknown_fields)]
    struct ResultBody {
        attachment: Option<Attachment>,
        error: Option<String>,
    }
    let result: ResultBody = serde_json::from_value(value.clone()).map_err(|_| invalid())?;
    match (result.attachment, result.error) {
        (Some(photo), None)
            if photo.kind == "photo"
                && photo.frames.len() == 1
                && photo.frames[0].timestamp_ms == 0
                && photo.transcript.is_empty() =>
        {
            let jpeg = BASE64_STANDARD
                .decode(&photo.frames[0].jpeg)
                .map_err(|_| invalid())?;
            if jpeg.len() > 6 * 1024 * 1024 {
                return Err(invalid());
            }
            validate_image(&jpeg, &photo.source)?;
            Ok(Some(photo))
        }
        (None, Some(error)) if !error.trim().is_empty() && error.len() <= 2000 => Ok(None),
        _ => Err(invalid()),
    }
}

fn camera_result(value: &Value, name: &str, args: &Value) -> Result<Vec<Attachment>, ApiError> {
    if let Some(error) = value["error"].as_str() {
        return if value.as_object().is_some_and(|v| v.len() == 1)
            && !error.is_empty()
            && error.len() <= 2000
        {
            Ok(Vec::new())
        } else {
            Err(invalid())
        };
    }
    if !value["cameras"].is_array()
        || value["cameras"]
            .as_array()
            .is_some_and(|rows| rows.len() > 64)
        || !value["selected"].is_string()
        || value.to_string().len() > 9 * 1024 * 1024
    {
        return Err(invalid());
    }
    if name == "cameras.select" && value["selected"] != args["id"] {
        return Err(invalid());
    }
    if name != "cameras.inspect" {
        return if value.get("attachments").is_none() {
            Ok(Vec::new())
        } else {
            Err(invalid())
        };
    }
    let ids = args["ids"].as_array().ok_or_else(invalid)?;
    let attachments = value["attachments"].as_array().ok_or_else(invalid)?;
    if ids.is_empty() || ids.len() > 4 || attachments.len() > ids.len() {
        return Err(invalid());
    }
    let mut photos = Vec::new();
    let mut sources = Vec::new();
    for attachment in attachments {
        let photo = photo_result(&json!({"attachment":attachment}))?.ok_or_else(invalid)?;
        if !ids.contains(&json!(photo.source.source_id))
            || sources.contains(&photo.source.source_id)
        {
            return Err(invalid());
        }
        sources.push(photo.source.source_id.clone());
        photos.push(photo);
    }
    Ok(photos)
}

fn video_result(value: &Value, started: bool) -> Result<(), ApiError> {
    #[derive(Deserialize)]
    #[serde(deny_unknown_fields)]
    struct SavedVideo {
        id: Uuid,
        kind: String,
        label: String,
        duration_ms: u64,
        status: String,
    }
    #[derive(Deserialize)]
    #[serde(deny_unknown_fields)]
    struct VideoResult {
        recording: Option<bool>,
        media: Option<SavedVideo>,
        error: Option<String>,
    }
    let result: VideoResult = serde_json::from_value(value.clone()).map_err(|_| invalid())?;
    match (result.recording, result.media, result.error) {
        (None, None, Some(error)) if !error.trim().is_empty() && error.len() <= 2000 => Ok(()),
        (Some(true), None, None) if started => Ok(()),
        (Some(false), Some(media), None)
            if !started
                && media.kind == "video"
                && media.status == "ready"
                && !media.id.is_nil()
                && media.label.len() <= 400
                && media.duration_ms <= 122_000 =>
        {
            Ok(())
        }
        _ => Err(invalid()),
    }
}
fn record_capture_result(s: &AppState, owner: &str, b: &ToolResult) -> Result<bool, ApiError> {
    let key = format!("{}:{}", owner, b.turn_id);
    let mut captures = s.captures.lock().unwrap();
    let Some(pending) = captures.get_mut(&key) else {
        return Ok(false);
    };
    if pending.action["id"] != json!(b.id)
        || pending.revision != b.revision
        || pending.action["expires_at"] != b.expires_at
        || b.expires_at < now()
    {
        return Err(storage("photo action"));
    }
    let valid: bool = s.store.0.lock().unwrap().query_row(
        "SELECT EXISTS(SELECT 1 FROM turns t JOIN devices d ON t.owner=d.owner AND t.device=d.id WHERE t.owner=?1 AND t.id=?2 AND t.status='running' AND d.revision=t.revision AND d.selected=t.session)",
        params![owner, b.turn_id.to_string()], |r| r.get(0),
    ).map_err(storage)?;
    if !valid {
        return Err(storage("cancelled photo"));
    }
    match pending.action["name"].as_str() {
        Some(
            "app.ui" | "app.navigate" | "vehicles.list" | "vehicles.draft" | "vehicles.save"
            | "vehicles.select" | "workshop.query",
        ) => {
            if !b.result.is_object() {
                return Err(invalid());
            }
        }
        Some("obd.guide") => {
            if !b.result.is_object()
                || b.result.get("error").is_none()
                    && (!b.result["guide"]["token"].is_string()
                        || !b.result["guide"]["page"].is_string())
            {
                return Err(invalid());
            }
        }
        Some(
            "obd.status" | "obd.setup" | "obd.pair" | "obd.read" | "obd.monitor" | "obd.present"
            | "obd.query" | "knowledge.query" | "knowledge.report",
        ) => {
            if !b.result.is_object()
                || matches!(
                    pending.action["name"].as_str(),
                    Some("obd.status" | "obd.setup" | "obd.pair")
                ) && b.result.get("error").is_none()
                    && (!b.result["transport"].is_string()
                        || !b.result["bluetooth_permission"].is_boolean()
                        || !b
                            .result
                            .get("selected_paired")
                            .is_some_and(|value| value.is_boolean() || value.is_null()))
            {
                return Err(invalid());
            }
        }
        Some(name @ ("cameras.list" | "cameras.inspect" | "cameras.select")) => {
            camera_result(&b.result, name, &pending.action["arguments"])?;
        }
        Some("capture.photo") => {
            photo_result(&b.result)?;
        }
        Some("media.view_photo") => {
            if let Some(photo) = photo_result(&b.result)?
                && json!(photo.id) != pending.action["arguments"]["id"]
            {
                return Err(invalid());
            }
        }
        Some("capture.video_start") => {
            video_result(&b.result, true)?;
        }
        Some("capture.video_stop") => {
            video_result(&b.result, false)?;
        }
        _ => return Err(invalid()),
    }
    if let Some(saved) = pending.result.borrow().as_ref() {
        if saved != &b.result {
            return Err(storage("photo result reuse"));
        }
        return Ok(true);
    }
    pending.result.send_replace(Some(b.result.clone()));
    Ok(true)
}
pub(super) async fn tool_result(
    State(s): State<AppState>,
    Extension(u): Extension<Identity>,
    Json(b): Json<ToolResult>,
) -> Result<Json<Value>, ApiError> {
    if b.expires_at < now()
        || b.expires_at > now() + 90
        || b.result.to_string().len() > 9 * 1024 * 1024
    {
        return Err(invalid());
    }
    if record_capture_result(&s, &u.0, &b)? {
        return Ok(Json(json!({"recorded":b.id})));
    }
    if b.result.to_string().len() > 100_000 {
        return Err(invalid());
    }
    let db = s.store.0.lock().unwrap();
    let response:String=db.query_row("SELECT response FROM turns WHERE owner=?1 AND id=?2 AND revision=?3 AND status='complete'",params![u.0,b.turn_id.to_string(),b.revision],|r|r.get(0)).map_err(storage)?;
    let response: Value = serde_json::from_str(&response).map_err(storage)?;
    if response["action"]["id"] != json!(b.id)
        || response["action"]["expires_at"].as_i64().unwrap_or(0) < now()
    {
        return Err(storage("device action"));
    }
    if b.expires_at > now() + 30 {
        return Err(invalid());
    }
    db.execute(
        "INSERT OR IGNORE INTO tools VALUES(?1,?2,?3,'device.result','{}',?4)",
        params![
            u.0,
            b.id.to_string(),
            b.turn_id.to_string(),
            b.result.to_string()
        ],
    )
    .map_err(storage)?;
    Ok(Json(json!({"recorded":b.id})))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Transcription {
    audio: String,
}
async fn transcription(
    State(s): State<AppState>,
    Json(b): Json<Transcription>,
) -> Result<Json<Value>, ApiError> {
    if b.audio.len() > 1_100_000 {
        return Err(invalid());
    }
    let bytes = BASE64_STANDARD.decode(b.audio).map_err(|_| invalid())?;
    validate_audio(&bytes)?;
    Ok(Json(json!({"text":transcribe(&s,bytes).await?})))
}
#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct DirectTool {
    id: Uuid,
    device_id: Uuid,
    session_id: Option<Uuid>,
    revision: i64,
    text: String,
    name: String,
    arguments: Value,
    expires_at: i64,
}
async fn direct_tool(
    State(s): State<AppState>,
    Extension(u): Extension<Identity>,
    Json(b): Json<DirectTool>,
) -> Result<Json<Value>, ApiError> {
    if b.expires_at < now() || b.expires_at > now() + 30 || b.text.len() > 16_000 {
        return Err(invalid());
    }
    let _mutation = s.mutation.lock().unwrap();
    let fingerprint = serde_json::to_string(&b).map_err(storage)?;
    {
        let db = s.store.0.lock().unwrap();
        if let Some((saved, result)) = db
            .query_row(
                "SELECT fingerprint,result FROM events WHERE owner=?1 AND id=?2",
                params![u.0, b.id.to_string()],
                |r| Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?)),
            )
            .optional()
            .map_err(storage)?
        {
            if saved != fingerprint {
                return Err(storage("id reuse"));
            }
            return Ok(Json(serde_json::from_str(&result).map_err(storage)?));
        }
        let selected: (i64, Option<String>) = db
            .query_row(
                "SELECT revision,selected FROM devices WHERE owner=?1 AND id=?2",
                params![u.0, b.device_id.to_string()],
                |r| Ok((r.get(0)?, r.get(1)?)),
            )
            .map_err(storage)?;
        if selected != (b.revision, b.session_id.map(|id| id.to_string())) {
            return Err(storage("selection"));
        }
    }
    let session = b.session_id.map(|id| id.to_string()).unwrap_or_default();
    let config: bool = if session.is_empty() {
        false
    } else {
        s.store
            .0
            .lock()
            .unwrap()
            .query_row(
                "SELECT configuration FROM sessions WHERE owner=?1 AND id=?2",
                params![u.0, session],
                |r| r.get(0),
            )
            .optional()
            .map_err(storage)?
            .ok_or_else(missing_session)?
    };
    let result = execute_tool(
        &s,
        &ToolContext {
            owner: &u.0,
            device: &b.device_id.to_string(),
            revision: b.revision,
            session: &session,
            user_text: &b.text,
            helper_name: None,
            is_config: config,
            turn_id: None,
            media: &Value::Null,
            sending_allowed: false,
        },
        &b.name,
        &b.arguments,
    )?;
    s.store
        .0
        .lock()
        .unwrap()
        .execute(
            "INSERT INTO events VALUES(?1,?2,?3,?4)",
            params![u.0, b.id.to_string(), fingerprint, result.to_string()],
        )
        .map_err(storage)?;
    Ok(Json(result))
}

fn spoken(text: &str) -> String {
    text.to_lowercase()
        .chars()
        .map(|c| if c.is_alphanumeric() { c } else { ' ' })
        .collect::<String>()
        .split_whitespace()
        .collect::<Vec<_>>()
        .join(" ")
}

async fn turn_status(
    State(s): State<AppState>,
    Extension(u): Extension<Identity>,
    Path(id): Path<Uuid>,
) -> Result<Json<Value>, ApiError> {
    let db = s.store.0.lock().unwrap();
    let saved: Option<(String, Option<String>)> = db
        .query_row(
            "SELECT status,response FROM turns WHERE owner=?1 AND id=?2",
            params![u.0, id.to_string()],
            |r| Ok((r.get(0)?, r.get(1)?)),
        )
        .optional()
        .map_err(storage)?;
    Ok(Json(match saved {
        Some((status, response)) => {
            json!({"status":status,"response":response.and_then(|r|serde_json::from_str::<Value>(&r).ok())})
        }
        None => json!({"status":"missing"}),
    }))
}

fn without_helper_name<'a>(text: &'a str, helper_name: Option<&str>) -> &'a str {
    if let Some(name) = helper_name {
        let name = spoken(name);
        // A device-selected name must never consume a negation or conditional consent.
        if (2..=24).contains(&name.len())
            && name.split_whitespace().count() <= 2
            && name.split_whitespace().all(|word| {
                word.bytes().all(|b| b.is_ascii_alphabetic())
                    && ![
                        "no", "not", "never", "dont", "don", "can", "cannot", "if", "say", "said",
                        "do",
                    ]
                    .contains(&word)
            })
        {
            return text.strip_prefix(&format!("{name} ")).unwrap_or(text);
        }
        return text;
    }
    ["garage aid ", "max ", "sam ", "jack ", "bob "]
        .iter()
        .find_map(|name| text.strip_prefix(name))
        .unwrap_or(text)
}

#[cfg(test)]
mod helper_name_tests {
    use super::without_helper_name;

    #[test]
    fn custom_names_preserve_exact_consent_and_legacy_clients() {
        assert_eq!(
            without_helper_name("nova apply settings", Some("Nova")),
            "apply settings"
        );
        assert_eq!(
            without_helper_name("blue bird confirm deletion", Some("Blue Bird")),
            "confirm deletion"
        );
        assert_eq!(
            without_helper_name("bob apply settings", None),
            "apply settings"
        );
        assert_eq!(
            without_helper_name("apply settings", Some("Nova")),
            "apply settings"
        );
        for (text, name) in [
            ("nova do not apply settings", "Nova"),
            ("do not apply settings", "Do Not"),
            ("never confirm deletion", "Never"),
            ("if i apply settings", "If I"),
            ("sam apply settings", "Nova"),
            ("novastar apply settings", "Nova"),
        ] {
            assert_ne!(without_helper_name(text, Some(name)), "apply settings");
            assert_ne!(without_helper_name(text, Some(name)), "confirm deletion");
        }
    }
}

#[cfg(test)]
mod receipt_tests {
    use super::*;

    #[test]
    fn narration_updates_receipt_history_and_only_its_search_row_atomically() {
        let dir = tempfile::tempdir().unwrap();
        let store = store::Store::open(&dir.path().join("store.sqlite3"), b"token").unwrap();
        let owner = store.identity(b"token").unwrap();
        let turn = Uuid::new_v4().to_string();
        let fallback = json!({"answer":"Action prepared"});
        let search_row = {
            let db = store.0.lock().unwrap();
            db.execute(
                "INSERT INTO turns VALUES(?1,?2,'device','session',1,'fingerprint','complete',?3)",
                params![owner, turn, fallback.to_string()],
            )
            .unwrap();
            db.execute(
                "INSERT INTO messages VALUES(?1,?2,'session','assistant','Action prepared',1)",
                params![owner, format!("{turn}:assistant")],
            )
            .unwrap();
            db.execute(
                "INSERT INTO search VALUES(?1,'session','Action prepared')",
                [&owner],
            )
            .unwrap();
            let row = db.last_insert_rowid();
            db.execute(
                "INSERT INTO search VALUES(?1,'session','Action prepared')",
                [&owner],
            )
            .unwrap();
            row
        };
        let narrated = json!({"answer":"The selected dialog is ready"});
        assert!(
            persist_narration(
                &store,
                &owner,
                &turn,
                "session",
                Some(search_row),
                &narrated
            )
            .unwrap()
        );
        {
            let db = store.0.lock().unwrap();
            let receipt: String = db
                .query_row("SELECT response FROM turns", [], |r| r.get(0))
                .unwrap();
            assert_eq!(serde_json::from_str::<Value>(&receipt).unwrap(), narrated);
            assert_eq!(
                db.query_row("SELECT text FROM messages", [], |r| r.get::<_, String>(0))
                    .unwrap(),
                narrated["answer"]
            );
            assert_eq!(
                db.query_row(
                    "SELECT text FROM search WHERE rowid=?1",
                    [search_row],
                    |r| r.get::<_, String>(0)
                )
                .unwrap(),
                narrated["answer"]
            );
            assert_eq!(
                db.query_row(
                    "SELECT count(*) FROM search WHERE text='Action prepared'",
                    [],
                    |r| r.get::<_, i64>(0)
                )
                .unwrap(),
                1
            );
            db.execute_batch("CREATE TRIGGER block_narration BEFORE UPDATE ON messages BEGIN SELECT RAISE(ABORT, 'fixture storage failure'); END;").unwrap();
        }
        // A failed history update rolls the receipt update back as well.
        assert!(
            persist_narration(
                &store,
                &owner,
                &turn,
                "session",
                Some(search_row),
                &json!({"answer":"must roll back"})
            )
            .is_err()
        );
        {
            let db = store.0.lock().unwrap();
            let receipt: String = db
                .query_row("SELECT response FROM turns", [], |r| r.get(0))
                .unwrap();
            assert_eq!(serde_json::from_str::<Value>(&receipt).unwrap(), narrated);
            assert_eq!(
                db.query_row(
                    "SELECT text FROM search WHERE rowid=?1",
                    [search_row],
                    |r| r.get::<_, String>(0)
                )
                .unwrap(),
                narrated["answer"]
            );
            db.execute("DELETE FROM turns", []).unwrap();
        }
        assert!(
            !persist_narration(
                &store,
                &owner,
                &turn,
                "session",
                Some(search_row),
                &json!({"answer":"deleted"})
            )
            .unwrap()
        );
        assert_eq!(
            store
                .0
                .lock()
                .unwrap()
                .query_row("SELECT count(*) FROM turns", [], |r| r.get::<_, i64>(0))
                .unwrap(),
            0
        );
    }

    #[test]
    fn tool_receipts_cannot_reappear_after_their_turn_is_deleted_or_cancelled() {
        let dir = tempfile::tempdir().unwrap();
        let store = store::Store::open(&dir.path().join("store.sqlite3"), b"token").unwrap();
        let owner = store.identity(b"token").unwrap();
        let turn = Uuid::new_v4().to_string();
        store
            .0
            .lock()
            .unwrap()
            .execute(
                "INSERT INTO turns VALUES(?1,?2,'device','session',1,'fingerprint','running',NULL)",
                params![owner, turn],
            )
            .unwrap();
        assert!(
            record_tool_result(
                &store,
                &owner,
                &turn,
                "sessions.search",
                "{}",
                &json!({"private":"result"})
            )
            .is_ok()
        );
        {
            let mut db = store.0.lock().unwrap();
            let tx = db.transaction().unwrap();
            tx.execute(
                "DELETE FROM tools WHERE owner=?1 AND turn_id=?2",
                params![owner, turn],
            )
            .unwrap();
            tx.execute(
                "DELETE FROM turns WHERE owner=?1 AND id=?2",
                params![owner, turn],
            )
            .unwrap();
            tx.commit().unwrap();
        }
        // Execution may have finished before deletion, but its delayed receipt must not survive it.
        assert!(
            record_tool_result(
                &store,
                &owner,
                &turn,
                "sessions.search",
                "{}",
                &json!({"private":"delayed"})
            )
            .is_err()
        );
        assert_eq!(
            store
                .0
                .lock()
                .unwrap()
                .query_row("SELECT count(*) FROM tools", [], |r| r.get::<_, i64>(0))
                .unwrap(),
            0
        );
        store.0.lock().unwrap().execute("INSERT INTO turns VALUES(?1,?2,'device','session',1,'fingerprint','cancelled',NULL)",params![owner,turn]).unwrap();
        assert!(
            record_tool_result(&store, &owner, &turn, "sessions.search", "{}", &json!({})).is_err()
        );
    }
}

#[cfg(test)]
mod workbench_tests {
    use super::*;
    #[test]
    fn workbench_tools_reject_extra_fields_invalid_revisions_and_unknown_draft_properties() {
        assert!(validate_workbench_tool("vehicles.list", &json!({})).is_ok());
        assert!(validate_workbench_tool("vehicles.save", &json!({"draft_revision":0})).is_ok());
        assert!(validate_workbench_tool("vehicles.save", &json!({"draft_revision":-1})).is_err());
        assert!(
            validate_workbench_tool("vehicles.save", &json!({"draft_revision":0,"force":true}))
                .is_err()
        );
        assert!(validate_workbench_tool("app.navigate", &json!({"destination":"clients"})).is_ok());
        assert!(
            validate_workbench_tool("app.navigate", &json!({"destination":"some-url"})).is_err()
        );
        for fields in [
            r#"{"make":"Honda","year":"2020"}"#,
            r#"{"notes":"Inspection pending"}"#,
        ] {
            assert!(
                validate_workbench_tool(
                    "vehicles.draft",
                    &json!({"id":"","draft_revision":3,"fields":fields})
                )
                .is_ok()
            );
        }
        for fields in [
            r#"{"year":2020}"#,
            r#"{"ai":true}"#,
            r#"{"client_id":"anything"}"#,
            "{}",
            "not JSON",
        ] {
            assert!(
                validate_workbench_tool(
                    "vehicles.draft",
                    &json!({"id":"","draft_revision":3,"fields":fields})
                )
                .is_err()
            );
        }
    }
}
