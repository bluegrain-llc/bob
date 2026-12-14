use super::*;
use base64::{Engine, prelude::BASE64_STANDARD};
use garageaid_backend::{app_with_live_metrics, gemini_live, voice_metrics::VoiceMetrics};
use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use tokio_tungstenite::tungstenite::handshake::server::{Request, Response};

fn ui_operations(mode: &str) -> Vec<&'static str> {
    if mode == "ui-filesystem-long" {
        vec!["search"; 8]
    } else {
        vec!["search", "open", "point", "act"]
    }
}

impl Fixture {
    async fn get_json(&self, path: &str) -> Value {
        reqwest::Client::new()
            .get(format!("{}{path}", self.url))
            .bearer_auth(&self.config.bearer_token)
            .send()
            .await
            .unwrap()
            .error_for_status()
            .unwrap()
            .json()
            .await
            .unwrap()
    }
}

struct LiveFixture {
    api: Fixture,
    worker: tokio::task::JoinHandle<()>,
    backend_metrics: axum::Router,
    voice_metrics: axum::Router,
}

impl std::ops::Deref for LiveFixture {
    type Target = Fixture;

    fn deref(&self) -> &Fixture {
        &self.api
    }
}

impl Drop for LiveFixture {
    fn drop(&mut self) {
        self.worker.abort();
    }
}

async fn scrape(app: &axum::Router) -> String {
    use http_body_util::BodyExt;
    use tower::ServiceExt;

    let metrics = app
        .clone()
        .oneshot(
            axum::http::Request::get("/metrics")
                .body(axum::body::Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(metrics.status(), StatusCode::OK);
    String::from_utf8(
        metrics
            .into_body()
            .collect()
            .await
            .unwrap()
            .to_bytes()
            .to_vec(),
    )
    .unwrap()
}

struct LiveProvider {
    endpoint: String,
    task: tokio::task::JoinHandle<()>,
    disconnected: tokio::sync::oneshot::Receiver<()>,
}
impl Drop for LiveProvider {
    fn drop(&mut self) {
        self.task.abort();
    }
}
impl LiveProvider {
    async fn new(mode: &'static str) -> Self {
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let endpoint = format!("ws://{}", listener.local_addr().unwrap());
        let (done, disconnected) = tokio::sync::oneshot::channel();
        let task = tokio::spawn(async move {
            let (tcp, _) = listener.accept().await.unwrap();
            let mut socket = tokio_tungstenite::accept_hdr_async(
                MaybeTlsStream::Plain(tcp),
                |request: &Request, response: Response| {
                    assert_eq!(request.headers()["x-goog-api-key"], "live-fixture-secret");
                    assert!(request.uri().query().is_none());
                    Ok(response)
                },
            )
            .await
            .unwrap();
            let setup = ws_event(&mut socket).await;
            assert_eq!(setup["setup"]["model"], "models/gemini-4-live");
            assert_eq!(
                setup["setup"]["generationConfig"]["responseModalities"],
                json!(["AUDIO"])
            );
            assert_eq!(
                setup["setup"]["realtimeInputConfig"]["automaticActivityDetection"]["disabled"],
                true
            );
            if mode == "rate-limit" {
                ws_send(
                    &mut socket,
                    json!({"error":{"code":429,"message":"private quota details"}}),
                )
                .await;
                let _ = done.send(());
                return;
            }
            if mode == "binary" {
                socket
                    .send(WsMessage::Binary(
                        serde_json::to_vec(&json!({"setupComplete":{}}))
                            .unwrap()
                            .into(),
                    ))
                    .await
                    .unwrap();
            } else {
                ws_send(&mut socket, json!({"setupComplete":{}})).await;
            }
            let context = ws_event(&mut socket).await;
            assert!(!context.to_string().contains("stale-ui-snapshot-sentinel"));
            assert_eq!(context["clientContent"]["turns"][0]["role"], "user");
            if context["clientContent"]["turnComplete"] != true {
                assert!(
                    ws_event(&mut socket).await["realtimeInput"]
                        .get("activityStart")
                        .is_some()
                );
                let mut total = 0;
                loop {
                    let event = ws_event(&mut socket).await;
                    if event["realtimeInput"].get("activityEnd").is_some() {
                        break;
                    }
                    let audio = &event["realtimeInput"]["audio"];
                    assert_eq!(audio["mimeType"], "audio/pcm;rate=16000");
                    let pcm = BASE64_STANDARD
                        .decode(audio["data"].as_str().unwrap())
                        .unwrap();
                    assert!(!pcm.starts_with(b"RIFF"));
                    assert!(
                        pcm.chunks_exact(2)
                            .all(|sample| sample == 400_i16.to_le_bytes())
                    );
                    total += pcm.len();
                }
                assert_eq!(total, 32_000);
            }
            ws_send(
                &mut socket,
                json!({"serverContent":{"inputTranscription":{"text":"Что это за part?"}}}),
            )
            .await;
            if mode.starts_with("ui-filesystem") {
                assert!(setup.to_string().contains("app.ui"));
                assert!(setup.to_string().contains("description or both"));
                assert!(!setup.to_string().contains("ui-catalog.json"));
                let functions = setup["setup"]["tools"][0]["functionDeclarations"]
                    .as_array()
                    .unwrap();
                let ui = functions
                    .iter()
                    .find(|f| f["name"] == "app_ui")
                    .expect("Gemini must receive the actual typed UI tool");
                assert_eq!(
                    ui["parametersJsonSchema"]["required"]
                        .as_array()
                        .unwrap()
                        .len(),
                    2
                );
                assert!(ui.to_string().len() < 3000);
                if mode == "ui-filesystem-invalid" {
                    ws_send(&mut socket,json!({"toolCall":{"functionCalls":[
                        {"id":"invalid-open","name":"app_ui","args":{"operation":"open"}},
                        {"id":"deferred-act","name":"app_ui","args":{"operation":"act","path":"/cars/save","action":"click"}}
                    ]}})).await;
                    let response = ws_event(&mut socket).await;
                    let receipts = response["toolResponse"]["functionResponses"]
                        .as_array()
                        .unwrap();
                    assert_eq!(receipts[0]["id"], "invalid-open");
                    assert_eq!(receipts[0]["response"]["code"], "invalid_ui_tool");
                    assert_eq!(receipts[1]["id"], "deferred-act");
                    assert!(receipts[1]["response"]["error"].is_string());
                }
                if mode == "ui-filesystem-stale" {
                    ws_send(&mut socket,json!({"toolCall":{"functionCalls":[{"id":"stale-open","name":"app_ui","args":{"operation":"open","path":"/stale-definition"}}]}})).await;
                    let response = ws_event(&mut socket).await;
                    assert_eq!(
                        response["toolResponse"]["functionResponses"][0]["id"],
                        "stale-open"
                    );
                    assert!(response.to_string().contains("First use app_ui"));
                }
                for (index, operation) in ui_operations(mode).into_iter().enumerate() {
                    let call_id = format!("{operation}-{index}");
                    let mut arguments = json!({"operation":operation,"path":if operation=="search" {"/"} else if operation=="open" {"/cars"} else {"/cars/editor/make"},"query":if operation=="search" {"Cars"} else {""},"search_by":"both","cursor":"","limit":20,"revision":if ["point","act"].contains(&operation) {"native-current"} else {""},"action":if operation=="act" {"set_text"} else {""},"value":if operation=="act" {"Honda"} else {""}});
                    let name = if mode == "ui-filesystem-legacy" {
                        "garageaid_action"
                    } else {
                        "app_ui"
                    };
                    let args = if name == "app_ui" {
                        if mode == "ui-filesystem-invalid" {
                            for key in ["search_by", "cursor", "limit"] {
                                arguments.as_object_mut().unwrap().remove(key);
                            }
                        }
                        arguments
                    } else {
                        for key in ["search_by", "cursor", "limit"] {
                            arguments.as_object_mut().unwrap().remove(key);
                        }
                        json!({"tool":"app.ui","arguments":arguments.to_string()})
                    };
                    ws_send(&mut socket,json!({"toolCall":{"functionCalls":[{"id":call_id,"name":name,"args":args}]}})).await;
                    let receipt = ws_event(&mut socket).await;
                    assert_eq!(
                        receipt["toolResponse"]["functionResponses"][0]["id"],
                        call_id
                    );
                    assert!(receipt.to_string().contains("ui_receipt"));
                    assert_eq!(
                        receipt["toolResponse"]["functionResponses"][0]["name"],
                        name
                    );
                }
            } else {
                assert!(
                    !setup["setup"]["tools"][0]["functionDeclarations"]
                        .as_array()
                        .unwrap()
                        .iter()
                        .any(|f| f["name"] == "app_ui")
                );
            }
            if mode == "agent-status" {
                let functions = setup["setup"]["tools"][0]["functionDeclarations"]
                    .as_array()
                    .unwrap();
                assert!(
                    functions
                        .iter()
                        .any(|function| function["name"] == "agent_status")
                );
                ws_send(&mut socket, json!({"toolCall":{"functionCalls":[
                    {"id":"working","name":"agent_status","args":{"short":"Checking your service history","detail":null}}
                ]}})).await;
                let receipt = ws_event(&mut socket).await;
                let response = &receipt["toolResponse"]["functionResponses"][0];
                assert_eq!(response["id"], "working");
                assert_eq!(response["name"], "agent_status");
                assert!(response.to_string().contains("\"reported\":true"));
            }
            if ["photo", "denied"].contains(&mode) {
                ws_send(&mut socket, json!({"toolCall":{"functionCalls":[{"id":"capture-one","name":"garageaid_action","args":{"tool":"capture.photo","arguments":"{}"}}]}})).await;
                if mode == "photo" {
                    let receipt = ws_event(&mut socket).await;
                    let response = &receipt["toolResponse"]["functionResponses"][0];
                    assert_eq!(response["id"], "capture-one");
                    assert_eq!(response["parts"].as_array().unwrap().len(), 1);
                    let image = &response["parts"][0]["inlineData"];
                    assert_eq!(image["mimeType"], "image/jpeg");
                    assert_eq!(image["data"], photo_attachment()["frames"][0]["jpeg"]);
                    assert_eq!(
                        response["response"]["images"][0]["$ref"],
                        image["displayName"]
                    );
                    assert_eq!(
                        image["displayName"],
                        format!(
                            "image-{}.jpg",
                            context["clientContent"]["turns"][0]["parts"]
                                .as_array()
                                .unwrap()
                                .len()
                                - 1
                        )
                    );
                    assert_eq!(
                        response["response"]["context"]["attachments"][0]["source"]["source_id"],
                        "camera:0"
                    );
                    assert!(receipt.to_string().contains("Fresh photo received"));
                }
            }
            if mode == "workshop-unavailable" {
                for (tool, arguments) in [
                    ("workshop.query", json!({"kind":"clients","id":""})),
                    ("app.navigate", json!({"destination":"clients"})),
                ] {
                    ws_send(&mut socket, json!({"toolCall":{"functionCalls":[{"id":tool,"name":"garageaid_action","args":{"tool":tool,"arguments":arguments.to_string()}}]}})).await;
                    let receipt = ws_event(&mut socket).await;
                    assert_eq!(receipt["toolResponse"]["functionResponses"][0]["id"], tool);
                    assert!(
                        receipt
                            .to_string()
                            .contains("This task is unavailable in the current app view")
                    );
                }
            }
            if mode == "apply-disconnect" {
                ws_send(&mut socket, json!({"toolCall":{"functionCalls":[{"id":"apply-one","name":"garageaid_action","args":{"tool":"configuration.apply","arguments":"{\"proposal_id\":\"11111111-1111-4111-8111-111111111111\"}"}}]}})).await;
                let receipt = ws_event(&mut socket).await;
                assert_eq!(
                    receipt["toolResponse"]["functionResponses"][0]["id"],
                    "apply-one"
                );
                socket.close(None).await.unwrap();
                let _ = done.send(());
                return;
            }
            if mode == "create" {
                ws_send(&mut socket, json!({"toolCall":{"functionCalls":[{"id":"create-one","name":"garageaid_action","args":{"tool":"sessions.create","arguments":"{\"title\":\"Тормоза\"}"}}]}})).await;
                let receipt = ws_event(&mut socket).await;
                assert_eq!(
                    receipt["toolResponse"]["functionResponses"][0]["id"],
                    "create-one"
                );
                assert!(receipt.to_string().contains("not yet been applied"));
            }
            if !["cancel", "denied"].contains(&mode) {
                let response = json!({"serverContent":{"outputTranscription":{"text":"Это alternator."},"modelTurn":{"parts":[{"inlineData":{"mimeType":if mode == "bad-rate" {"audio/pcm;rate=16000"} else {"audio/pcm;rate=24000"},"data":BASE64_STANDARD.encode([0_u8;4800])}}]}}});
                if mode == "binary" {
                    socket
                        .send(WsMessage::Binary(
                            serde_json::to_vec(&response).unwrap().into(),
                        ))
                        .await
                        .unwrap();
                } else {
                    ws_send(&mut socket, response).await;
                }
                if mode != "disconnect" {
                    ws_send(&mut socket, json!({"serverContent":{"turnComplete":true}})).await;
                }
            }
            if mode != "disconnect" {
                // A cancelled/finished GarageAid turn drops the upstream session; no replay.
                while let Some(Ok(message)) = socket.next().await {
                    if matches!(message, WsMessage::Close(_)) {
                        break;
                    }
                }
            }
            let _ = done.send(());
        });
        Self {
            endpoint,
            task,
            disconnected,
        }
    }
    fn spawn_worker(
        &self,
        socket: &std::path::Path,
    ) -> (tokio::task::JoinHandle<()>, axum::Router) {
        let listener = tokio::net::UnixListener::bind(socket).unwrap();
        let config = garageaid_backend::GeminiLiveConfig {
            api_key: "live-fixture-secret".into(),
            endpoint: self.endpoint.clone(),
            model: "gemini-4-live".into(),
            voice: "Kore".into(),
        };
        let metrics = VoiceMetrics::new("live-voice").unwrap();
        let monitor = metrics.router(None).unwrap();
        let worker = tokio::spawn(async move {
            gemini_live::serve(listener, config, metrics).await.unwrap();
        });
        (worker, monitor)
    }

    async fn fixture(&self) -> LiveFixture {
        let mut fixture = Fixture::with_key(
            "raise Exception('no provider fallback')",
            Duration::ZERO,
            StatusCode::OK,
            "",
        )
        .await;
        fixture.server.abort();
        let worker_socket = fixture.root.path().join("voice.sock");
        let (worker, voice_monitor) = self.spawn_worker(&worker_socket);
        let backend_metrics = VoiceMetrics::new("backend").unwrap();
        let backend_monitor = backend_metrics.router(Some(worker_socket.clone())).unwrap();
        fixture.config.live_voice_socket = Some(worker_socket);
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        fixture.url = format!("http://{}", listener.local_addr().unwrap());
        let app = app_with_live_metrics(fixture.config.clone(), backend_metrics).unwrap();
        fixture.server = tokio::spawn(async move {
            axum::serve(listener, app).await.unwrap();
        });
        LiveFixture {
            api: fixture,
            worker,
            backend_metrics: backend_monitor,
            voice_metrics: voice_monitor,
        }
    }
}

fn voice_body(f: &Fixture, device: uuid::Uuid, session: uuid::Uuid, audio: bool) -> Value {
    let mut body = f.capture_body(device, session, "Что это?");
    body["voice_provider"] = json!("GEMINI_LIVE");
    body["transcript_hint"] = json!("неточная локальная подсказка");
    if audio {
        let mut wav = Cursor::new(Vec::new());
        let mut writer = hound::WavWriter::new(
            &mut wav,
            hound::WavSpec {
                channels: 1,
                sample_rate: 16000,
                bits_per_sample: 16,
                sample_format: hound::SampleFormat::Int,
            },
        )
        .unwrap();
        for _ in 0..16000 {
            writer.write_sample(400_i16).unwrap();
        }
        writer.finalize().unwrap();
        body["text"] = Value::Null;
        body["audio"] = json!(BASE64_STANDARD.encode(wav.into_inner()));
    }
    body
}

fn seed_old_ui_snapshot(f: &Fixture, device: uuid::Uuid, session: uuid::Uuid) {
    let db = rusqlite::Connection::open(f.config.work_root.with_extension("sqlite3")).unwrap();
    let owner: String = db
        .query_row(
            "SELECT id FROM users WHERE token_hash=?1",
            [Sha256::digest(f.config.bearer_token.as_bytes()).to_vec()],
            |row| row.get(0),
        )
        .unwrap();
    let old_turn = uuid::Uuid::new_v4().to_string();
    db.execute(
        "INSERT INTO turns VALUES(?1,?2,?3,?4,1,'old-ui','complete','{}')",
        rusqlite::params![owner, old_turn, device.to_string(), session.to_string()],
    )
    .unwrap();
    db.execute(
        "INSERT INTO tools VALUES(?1,?2,?3,'app.ui','{}',?4)",
        rusqlite::params![
            owner,
            uuid::Uuid::new_v4().to_string(),
            old_turn,
            json!({"entries":[{"path":"/stale-ui-snapshot-sentinel"}]}).to_string()
        ],
    )
    .unwrap();
}

#[tokio::test]
async fn live_agent_status_arrives_before_reply_audio() {
    let provider = LiveProvider::new("agent-status").await;
    let f = provider.fixture().await;
    let device = uuid::Uuid::new_v4();
    let session = uuid::Uuid::new_v4();
    f.session(session, false).await;
    f.select(device, session, 1).await;
    let mut socket = f.socket().await;
    let mut body = voice_body(&f, device, session, true);
    body["device_context"]["capabilities"]["agent_status"] = json!(true);
    ws_send(&mut socket, json!({"type":"turn","request":body})).await;
    let status = ws_event(&mut socket).await;
    assert_eq!(status["type"], "agent_status", "{status}");
    assert_eq!(status["request_id"], body["id"]);
    assert_eq!(status["short"], "Checking your service history");
    assert_eq!(ws_event(&mut socket).await["type"], "voice_text");
    assert_eq!(ws_event(&mut socket).await["type"], "audio");
    assert_eq!(ws_event(&mut socket).await["type"], "result");
}

#[tokio::test]
async fn binary_provider_frames_support_setup_transcripts_and_audio() {
    let provider = LiveProvider::new("binary").await;
    let f = provider.fixture().await;
    let device = uuid::Uuid::new_v4();
    let session = uuid::Uuid::new_v4();
    f.session(session, false).await;
    f.select(device, session, 1).await;
    let mut socket = f.socket().await;
    let body = voice_body(&f, device, session, true);
    ws_send(&mut socket, json!({"type":"turn","request":body})).await;
    assert_eq!(ws_event(&mut socket).await["type"], "voice_text");
    let audio = ws_event(&mut socket).await;
    assert_eq!(audio["type"], "audio");
    assert_eq!(audio["sample_rate"], 24000);
    let result = ws_event(&mut socket).await;
    assert_eq!(result["type"], "result", "{result}");
    assert_eq!(result["response"]["answer"], "Это alternator.");
    assert_eq!(f.upstream_calls.load(Ordering::SeqCst), 0);
}

#[tokio::test]
async fn a_prepared_google_session_waits_for_the_question_and_is_claimed_once() {
    let provider = LiveProvider::new("binary").await;
    let f = provider.fixture().await;
    let device = uuid::Uuid::new_v4();
    let session = uuid::Uuid::new_v4();
    f.session(session, false).await;
    f.select(device, session, 1).await;
    let preparation = json!({
        "device_id": device, "revision": 1, "app_ui": false, "agent_status": false,
    });
    let prepare = || async {
        f.post_json("/v1/voice/prepare", preparation.clone())
            .await
            .error_for_status()
            .unwrap()
            .json::<Value>()
            .await
            .unwrap()
    };
    let prepared = prepare().await;
    assert!(prepared["preparation_id"].is_string());
    assert_eq!(
        prepare().await["preparation_id"],
        prepared["preparation_id"]
    );
    assert!(prepared["valid_for_ms"].as_u64().unwrap() <= 25_000);
    assert_eq!(
        f.get_json(&format!("/v1/sessions/{session}/messages"))
            .await,
        json!([])
    );

    let mut socket = f.socket().await;
    let mut body = voice_body(&f, device, session, true);
    body["live_preparation_id"] = prepared["preparation_id"].clone();
    ws_send(&mut socket, json!({"type":"turn","request":body})).await;
    assert_eq!(ws_event(&mut socket).await["type"], "voice_text");
    assert_eq!(ws_event(&mut socket).await["type"], "audio");
    let result = ws_event(&mut socket).await;
    assert_eq!(result["type"], "result", "{result}");
    assert_eq!(result["request_id"], body["id"]);
    let backend = scrape(&f.backend_metrics).await;
    let worker = scrape(&f.voice_metrics).await;
    assert!(backend.contains(
        "garageaid_live_stage_duration_seconds_count{stage=\"prepared_worker_claim\"} 1"
    ));
    assert!(!backend.contains("stage=\"worker_setup\""));
    assert!(
        worker
            .contains("garageaid_live_stage_duration_seconds_count{stage=\"upstream_connect\"} 1")
    );
    assert!(worker.contains("garageaid_live_requests_total{outcome=\"success\"} 1"));

    body.as_object_mut().unwrap().remove("live_preparation_id");
    ws_send(&mut socket, json!({"type":"turn","request":body})).await;
    assert_eq!(ws_event(&mut socket).await, result);
}

#[tokio::test]
async fn audio_in_out_capture_receipts_transcripts_and_history_use_only_live() {
    let provider = LiveProvider::new("photo").await;
    let f = provider.fixture().await;
    let device = uuid::Uuid::new_v4();
    let session = uuid::Uuid::new_v4();
    f.session(session, false).await;
    f.select(device, session, 1).await;
    let config = f.get_json("/v1/voice").await;
    assert_eq!(config["gemini_live"]["available"], true);
    assert!(!config.to_string().contains("secret"));
    let mut socket = f.socket().await;
    let body = voice_body(&f, device, session, true);
    ws_send(&mut socket, json!({"type":"turn","request":body})).await;
    let action = ws_event(&mut socket).await;
    assert_eq!(action["type"], "action");
    ws_send(&mut socket, json!({"type":"tool_result","request":capture_result_body(&body, &action["action"], json!({"attachment":photo_attachment()}))})).await;
    assert_eq!(ws_event(&mut socket).await["type"], "voice_text");
    let audio = ws_event(&mut socket).await;
    assert_eq!(audio["type"], "audio");
    assert_eq!(audio["sample_rate"], 24000);
    assert_eq!(
        BASE64_STANDARD
            .decode(audio["data"].as_str().unwrap())
            .unwrap()
            .len(),
        4800
    );
    let result = ws_event(&mut socket).await;
    assert_eq!(result["type"], "result", "{result}");
    assert_eq!(result["response"]["transcript"], "Что это за part?");
    assert_eq!(result["response"]["answer"], "Это alternator.");
    assert_eq!(result["response"]["voice_provider"], "GEMINI_LIVE");
    assert_eq!(f.upstream_calls.load(Ordering::SeqCst), 0);
    let messages = f
        .get_json(&format!("/v1/sessions/{session}/messages"))
        .await;
    assert!(messages.to_string().contains("Что это за part?"));
    assert!(messages.to_string().contains("Это alternator."));
    // Reconciliation returns text/history without replaying audio or camera work.
    ws_send(&mut socket, json!({"type":"turn","request":body})).await;
    assert_eq!(ws_event(&mut socket).await, result);
    let backend = scrape(&f.backend_metrics).await;
    let voice = scrape(&f.voice_metrics).await;
    for metric in [
        "garageaid_live_worker_reachable 1",
        "garageaid_live_requests_total{outcome=\"replayed\"} 1",
        "garageaid_live_stage_duration_seconds_count{stage=\"device_action\"} 1",
        "garageaid_live_stage_duration_seconds_count{stage=\"first_audio_received\"} 1",
        "garageaid_live_stage_duration_seconds_count{stage=\"app_socket_write\"} 2",
    ] {
        assert!(backend.contains(metric), "{metric} missing from {backend}");
    }
    for metric in [
        "garageaid_live_active_requests 0",
        "garageaid_live_requests_total{outcome=\"success\"} 1",
        "garageaid_live_stage_duration_seconds_count{stage=\"upstream_connect\"} 1",
        "garageaid_live_stage_duration_seconds_count{stage=\"upstream_first_audio\"} 1",
    ] {
        assert!(voice.contains(metric), "{metric} missing from {voice}");
    }
    assert!(!voice.contains("live-fixture-secret"));
    assert!(!voice.contains(body["id"].as_str().unwrap()));
}

#[tokio::test]
async fn capture_tool_result_contains_only_the_new_photo() {
    let provider = LiveProvider::new("photo").await;
    let f = provider.fixture().await;
    let device = uuid::Uuid::new_v4();
    let session = uuid::Uuid::new_v4();
    f.session(session, false).await;
    f.select(device, session, 1).await;
    let mut socket = f.socket().await;
    let mut body = voice_body(&f, device, session, false);
    body["text"] = json!("Take another photo and describe the current view");
    body["attachments"] = json!([photo_attachment()]);
    ws_send(&mut socket, json!({"type":"turn","request":body})).await;
    let action = ws_event(&mut socket).await;
    assert_eq!(action["type"], "action");
    ws_send(&mut socket, json!({"type":"tool_result","request":capture_result_body(&body, &action["action"], json!({"attachment":photo_attachment()}))})).await;
    assert_eq!(ws_event(&mut socket).await["type"], "voice_text");
    assert_eq!(ws_event(&mut socket).await["type"], "audio");
    let result = ws_event(&mut socket).await;
    assert_eq!(result["type"], "result", "{result}");
    assert_eq!(f.upstream_calls.load(Ordering::SeqCst), 0);
}

#[tokio::test]
async fn personal_mode_denies_workshop_actions_without_interrupting_live_voice() {
    let provider = LiveProvider::new("workshop-unavailable").await;
    let f = provider.fixture().await;
    let device = uuid::Uuid::new_v4();
    let session = uuid::Uuid::new_v4();
    f.session(session, false).await;
    f.select(device, session, 1).await;
    let mut body = voice_body(&f, device, session, false);
    body["text"] = json!("Tell me whether I can open Clients");
    body["device_context"]["app_ui"] =
        json!({"view":"PERSONAL","destinations":["home","vehicles"]});
    body["device_context"]["capabilities"]["workbench"] = json!(true);
    let mut socket = f.socket().await;
    ws_send(&mut socket, json!({"type":"turn","request":body})).await;
    assert_eq!(ws_event(&mut socket).await["type"], "voice_text");
    assert_eq!(ws_event(&mut socket).await["type"], "audio");
    let result = ws_event(&mut socket).await;
    assert_eq!(result["type"], "result", "{result}");
    assert_eq!(result["response"]["voice_provider"], "GEMINI_LIVE");
    assert_eq!(f.upstream_calls.load(Ordering::SeqCst), 0);
}

#[tokio::test]
async fn missing_live_credentials_and_http_audio_never_fall_back() {
    let f = Fixture::with_key(
        "raise Exception('no fallback')",
        Duration::ZERO,
        StatusCode::OK,
        "",
    )
    .await;
    assert_eq!(
        f.get_json("/v1/voice").await["gemini_live"]["available"],
        false
    );
    let body = voice_body(&f, uuid::Uuid::new_v4(), uuid::Uuid::new_v4(), true);
    let response = f.post_json("/v1/turns", body).await;
    assert_eq!(response.status(), StatusCode::SERVICE_UNAVAILABLE);
    assert_eq!(f.upstream_calls.load(Ordering::SeqCst), 0);
}

#[tokio::test]
async fn invalid_audio_and_connection_failure_leave_no_completed_answer() {
    for mode in ["bad-rate", "disconnect", "denied", "rate-limit"] {
        let provider = LiveProvider::new(mode).await;
        let f = provider.fixture().await;
        let device = uuid::Uuid::new_v4();
        let session = uuid::Uuid::new_v4();
        f.session(session, false).await;
        f.select(device, session, 1).await;
        let mut socket = f.socket().await;
        let mut body = voice_body(&f, device, session, false);
        body["device_context"]["capabilities"]["capture_photo"] = json!(false);
        ws_send(&mut socket, json!({"type":"turn","request":body})).await;
        loop {
            let event = ws_event(&mut socket).await;
            assert_ne!(event["type"], "result");
            assert_ne!(event["type"], "action");
            assert!(!event.to_string().contains("live-fixture-secret"));
            if event["type"] == "error" {
                assert!(!event.to_string().contains("private quota details"));
                break;
            }
        }
        if mode == "rate-limit" {
            assert!(
                scrape(&f.voice_metrics)
                    .await
                    .contains("garageaid_live_requests_total{outcome=\"upstream_rate_limit\"} 1",)
            );
        }
        assert_eq!(f.upstream_calls.load(Ordering::SeqCst), 0);
        assert!(
            !f.get_json(&format!("/v1/sessions/{session}/messages"))
                .await
                .to_string()
                .contains("Это alternator.")
        );
    }
}

#[tokio::test]
async fn cancelling_a_voice_turn_drops_google_and_does_not_replay() {
    let mut provider = LiveProvider::new("cancel").await;
    let f = provider.fixture().await;
    let device = uuid::Uuid::new_v4();
    let session = uuid::Uuid::new_v4();
    f.session(session, false).await;
    f.select(device, session, 1).await;
    let mut socket = f.socket().await;
    let body = voice_body(&f, device, session, false);
    ws_send(&mut socket, json!({"type":"turn","request":body})).await;
    tokio::time::sleep(Duration::from_millis(100)).await;
    ws_send(&mut socket, json!({"type":"cancel","id":body["id"]})).await;
    tokio::time::timeout(Duration::from_secs(3), &mut provider.disconnected)
        .await
        .unwrap()
        .unwrap();
    assert_ne!(
        f.get_json(&format!("/v1/turns/{}", body["id"].as_str().unwrap()))
            .await["status"],
        "complete"
    );
    assert_eq!(f.upstream_calls.load(Ordering::SeqCst), 0);
}

#[tokio::test]
async fn worker_restart_preserves_backend_access_and_never_replays_an_interrupted_turn() {
    let mut provider = LiveProvider::new("cancel").await;
    let mut f = provider.fixture().await;
    let device = uuid::Uuid::new_v4();
    let session = uuid::Uuid::new_v4();
    f.session(session, false).await;
    f.select(device, session, 1).await;
    let mut socket = f.socket().await;
    let body = voice_body(&f, device, session, false);
    ws_send(&mut socket, json!({"type":"turn","request":body})).await;
    tokio::time::timeout(Duration::from_secs(3), async {
        while !scrape(&f.voice_metrics).await.contains(
            "garageaid_live_stage_duration_seconds_count{stage=\"upstream_first_input_text\"} 1",
        ) {
            tokio::time::sleep(Duration::from_millis(5)).await;
        }
    })
    .await
    .unwrap();

    f.worker.abort();
    assert!((&mut f.worker).await.unwrap_err().is_cancelled());
    tokio::time::timeout(Duration::from_secs(3), &mut provider.disconnected)
        .await
        .unwrap()
        .unwrap();
    assert_eq!(
        ws_event(&mut socket).await["error"]["code"],
        "gemini_live_failed"
    );
    assert_eq!(
        f.get_json("/v1/voice").await["gemini_live"]["available"],
        false
    );
    assert!(
        scrape(&f.backend_metrics)
            .await
            .contains("garageaid_live_worker_reachable 0")
    );
    assert_eq!(
        f.get_json(&format!("/v1/sessions/{session}/messages"))
            .await,
        json!([])
    );

    let recovered = LiveProvider::new("binary").await;
    let worker_socket = f.config.live_voice_socket.as_ref().unwrap();
    std::fs::remove_file(worker_socket).unwrap();
    let (worker, monitor) = recovered.spawn_worker(worker_socket);
    f.worker = worker;
    f.voice_metrics = monitor;
    assert_eq!(
        f.get_json("/v1/voice").await["gemini_live"]["available"],
        true
    );

    ws_send(&mut socket, json!({"type":"turn","request":body})).await;
    assert_eq!(
        ws_event(&mut socket).await["error"]["code"],
        "state_conflict"
    );
    let new_body = voice_body(&f, device, session, false);
    ws_send(&mut socket, json!({"type":"turn","request":new_body})).await;
    assert_eq!(ws_event(&mut socket).await["type"], "voice_text");
    assert_eq!(ws_event(&mut socket).await["type"], "audio");
    let result = ws_event(&mut socket).await;
    assert_eq!(result["type"], "result");
    assert_eq!(result["request_id"], new_body["id"]);
    assert_eq!(f.upstream_calls.load(Ordering::SeqCst), 0);
}

#[tokio::test]
async fn typed_input_gets_native_audio_and_deferred_actions_keep_their_receipts() {
    let provider = LiveProvider::new("create").await;
    let f = provider.fixture().await;
    let device = uuid::Uuid::new_v4();
    let session = uuid::Uuid::new_v4();
    f.session(session, false).await;
    f.select(device, session, 1).await;
    let mut body = voice_body(&f, device, session, false);
    body["text"] = json!("Создай новый диалог про тормоза");
    assert_eq!(
        f.post_json("/v1/turns", body.clone()).await.status(),
        StatusCode::BAD_REQUEST
    );
    let mut socket = f.socket().await;
    ws_send(&mut socket, json!({"type":"turn","request":body})).await;
    assert_eq!(ws_event(&mut socket).await["type"], "voice_text");
    assert_eq!(ws_event(&mut socket).await["type"], "audio");
    let result = ws_event(&mut socket).await;
    assert_eq!(result["type"], "result", "{result}");
    assert_eq!(
        result["response"]["transcript"],
        "Создай новый диалог про тормоза"
    );
    assert!(!result["response"]["action"].is_null());
    assert_eq!(result["response"]["answer"], "Это alternator.");
    let history = f
        .get_json(&format!("/v1/sessions/{session}/messages"))
        .await;
    assert_eq!(history[1]["text"], result["response"]["answer"]);
    let found = f.get_json("/v1/sessions?q=alternator").await;
    assert!(
        found
            .as_array()
            .unwrap()
            .iter()
            .any(|row| row["id"] == session.to_string())
    );
    let status = f
        .get_json(&format!("/v1/turns/{}", body["id"].as_str().unwrap()))
        .await;
    assert_eq!(status["response"], result["response"]);
    assert_eq!(f.upstream_calls.load(Ordering::SeqCst), 0);
}

#[tokio::test]
async fn committed_settings_survive_live_disconnect_during_narration() {
    tokio::time::timeout(Duration::from_secs(5), async {
        let provider = LiveProvider::new("apply-disconnect").await;
        let f = provider.fixture().await;
        let device = uuid::Uuid::new_v4();
        let session = uuid::Uuid::new_v4();
        f.session(session, true).await;
        f.select(device, session, 1).await;
        let db = rusqlite::Connection::open(f.config.work_root.with_extension("sqlite3")).unwrap();
        let owner: String = db
            .query_row("SELECT id FROM users LIMIT 1", [], |r| r.get(0))
            .unwrap();
        db.execute(
            "INSERT INTO proposals VALUES(?1,?2,0,?3,?4,?5,1,?6)",
            rusqlite::params![
                owner,
                "11111111-1111-4111-8111-111111111111",
                json!({"answer_style":"brief"}).to_string(),
                epoch() + 30,
                device.to_string(),
                session.to_string()
            ],
        )
        .unwrap();
        let mut body = voice_body(&f, device, session, false);
        body["text"] = json!("Apply settings");
        let mut socket = f.socket().await;
        ws_send(&mut socket, json!({"type":"turn","request":body})).await;
        let result = ws_event(&mut socket).await;
        assert_eq!(result["type"], "result", "{result}");
        let response = &result["response"];
        assert_eq!(response["action"]["name"], "configuration.applied");
        assert_eq!(response["answer"], "Action prepared");
        let status = f
            .get_json(&format!("/v1/turns/{}", body["id"].as_str().unwrap()))
            .await;
        assert_eq!(status["status"], "complete");
        assert_eq!(status["response"], *response);
        assert_eq!(
            db.query_row(
                "SELECT revision FROM configuration WHERE owner=?1",
                [&owner],
                |r| r.get::<_, i64>(0)
            )
            .unwrap(),
            1
        );
        assert_eq!(
            db.query_row("SELECT count(*) FROM proposals", [], |r| r.get::<_, i64>(0))
                .unwrap(),
            0
        );
        // The same accepted request reconciles the saved action without another provider session.
        ws_send(&mut socket, json!({"type":"turn","request":body})).await;
        assert_eq!(ws_event(&mut socket).await["response"], *response);
        assert_eq!(
            db.query_row(
                "SELECT revision FROM configuration WHERE owner=?1",
                [&owner],
                |r| r.get::<_, i64>(0)
            )
            .unwrap(),
            1
        );
    })
    .await
    .expect("Live action recovery exceeded its local deadline");
}

#[tokio::test]
async fn ui_filesystem_live_voice_discovers_opens_points_and_edits_through_authenticated_receipts()
{
    ui_filesystem_round_trip("ui-filesystem").await;
}
#[tokio::test]
async fn ui_filesystem_live_recovers_from_invalid_and_batched_calls() {
    ui_filesystem_round_trip("ui-filesystem-invalid").await;
}
#[tokio::test]
async fn ui_filesystem_legacy_voice_fills_only_unused_discovery_arguments() {
    ui_filesystem_round_trip("ui-filesystem-legacy").await;
}
#[tokio::test]
async fn ui_filesystem_failed_action_cannot_be_announced_as_success() {
    ui_filesystem_round_trip("ui-filesystem-failed").await;
}
#[tokio::test]
async fn ui_filesystem_requires_fresh_discovery_and_omits_historical_snapshots() {
    ui_filesystem_round_trip("ui-filesystem-stale").await;
}
#[tokio::test]
async fn ui_filesystem_allows_a_bounded_sequence_of_revisioned_form_discovery() {
    ui_filesystem_round_trip("ui-filesystem-long").await;
}
async fn ui_filesystem_round_trip(mode: &'static str) {
    let provider = LiveProvider::new(mode).await;
    let f = provider.fixture().await;
    let device = uuid::Uuid::new_v4();
    let session = uuid::Uuid::new_v4();
    f.session(session, false).await;
    f.select(device, session, 1).await;
    seed_old_ui_snapshot(&f, device, session);
    let contract = f.get_json("/v1/ui").await;
    assert_eq!(contract["protocol"], 1);
    assert_eq!(contract["tool"], "app.ui");
    let mut body = voice_body(&f, device, session, false);
    body["text"] = json!("Open Cars, point to Make and enter Honda");
    body["device_context"]["capabilities"]["ui_filesystem"] = json!(true);
    body["device_context"]["app_ui"]["filesystem"] =
        json!({"current_path":"/home","roots":["/home","/cars","/settings"]});
    let mut socket = f.socket().await;
    ws_send(&mut socket, json!({"type":"turn","request":body})).await;
    for operation in ui_operations(mode) {
        let action = ws_event(&mut socket).await;
        assert_eq!(action["type"], "action", "{action}");
        assert_eq!(action["action"]["name"], "app.ui");
        assert_eq!(action["action"]["arguments"]["operation"], operation);
        assert_eq!(action["action"]["confirmed_user_text"], body["text"]);
        let receipt = json!({"ui_receipt":operation,"path":"/cars/editor/make","revision":"native-current","opened":operation=="open","highlighted":operation=="point","accepted":operation=="act" && mode != "ui-filesystem-failed","message":"The fixture control is disabled."});
        ws_send(&mut socket, json!({"type":"tool_result","request":capture_result_body(&body,&action["action"],receipt)})).await;
    }
    loop {
        let result = ws_event(&mut socket).await;
        if result["type"] == "result" {
            if mode == "ui-filesystem-failed" {
                assert!(
                    result["response"]["answer"]
                        .as_str()
                        .unwrap()
                        .starts_with("I couldn't complete the UI action.")
                );
            }
            break;
        }
        if mode == "ui-filesystem-failed" {
            assert!(!["audio", "voice_text"].contains(&result["type"].as_str().unwrap_or("")));
        }
        assert_ne!(result["type"], "error", "{result}");
    }
    assert_eq!(f.upstream_calls.load(Ordering::SeqCst), 0);
}
