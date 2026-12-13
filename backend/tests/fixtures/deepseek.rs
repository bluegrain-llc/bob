use super::*;
use axum::{
    body::Body,
    http::HeaderMap,
    response::{IntoResponse, Response},
};
use serde_json::{Value, json};
use std::sync::Mutex;

struct Provider {
    requests: Arc<Mutex<Vec<Value>>>,
    server: tokio::task::JoinHandle<()>,
    endpoint: String,
    model: String,
    output: garageaid_backend::DeepSeekOutput,
}
impl Drop for Provider {
    fn drop(&mut self) {
        self.server.abort();
    }
}
impl Provider {
    async fn new() -> Self {
        Self::with_output("deepseek-flash", garageaid_backend::DeepSeekOutput::Split).await
    }
    async fn with_model(model: &str) -> Self {
        Self::with_output(model, garageaid_backend::DeepSeekOutput::Envelope).await
    }
    async fn with_output(model: &str, output: garageaid_backend::DeepSeekOutput) -> Self {
        let requests = Arc::new(Mutex::new(Vec::new()));
        let captured = requests.clone();
        let expected_model = model.to_owned();
        let service = Router::new().route("/beta/chat/completions", post(move |headers: HeaderMap, Json(body): Json<Value>| {
            let captured = captured.clone();
                    let expected_model = expected_model.clone();
            async move {
                assert_eq!(headers["authorization"], "Bearer deepseek-fixture-secret");
                        assert_eq!(body["model"], expected_model);
                assert_eq!(body["thinking"]["type"], "disabled");
                assert_eq!(body["reasoning_effort"], "none");
                assert_eq!(body["stream"], false);
                if expected_model == "deepseek-flash" {
                assert_eq!(body["tools"][0]["function"]["strict"], true);
                if output == garageaid_backend::DeepSeekOutput::Split {
                    assert_eq!(body["tool_choice"], "required");
                    assert_eq!(body["parallel_tool_calls"], false);
                    assert_eq!(body["tools"].as_array().unwrap().len(), 2);
                    assert_eq!(body["tools"][0]["function"]["name"], "garageaid_answer");
                    assert_eq!(body["tools"][1]["function"]["name"], "garageaid_action");
                    assert_eq!(body["tools"][1]["function"]["strict"], true);
                    let rules = body["messages"][0]["content"].as_str().unwrap();
                    assert!(rules.contains("garageaid_answer(answer)"));
                    assert!(!rules.contains("Use only JSON with this schema:"));
                } else {
                assert_eq!(body["tool_choice"]["function"]["name"], "garageaid_response");
                let mut schema: Value = serde_json::from_str(include_str!("../../src/answer_schema.json")).unwrap();
                schema["properties"]["tool"]["enum"].as_array_mut().unwrap().retain(|name| name != "workshop.query" && name != "agent.status");
                assert_eq!(body["tools"][0]["function"]["parameters"], schema);
                }
                assert_eq!(body["messages"].as_array().unwrap().len(), 2);
                assert_eq!(body["messages"][0]["role"], "system");
                } else {
                    assert_eq!(body["response_format"], json!({"type":"json_object"}));
                    assert!(body.get("tools").is_none());
                    assert!(body.get("tool_choice").is_none());
                }
                let payload: Value = serde_json::from_str(body["messages"][1]["content"][0]["text"].as_str().unwrap()).unwrap();
                captured.lock().unwrap().push(body.clone());
                let question = payload["question"].as_str().unwrap();
                if question == "slow" { tokio::time::sleep(Duration::from_secs(10)).await; }
                if question == "http-fail" {
                    return (StatusCode::TOO_MANY_REQUESTS, "private upstream detail deepseek-fixture-secret").into_response();
                }
                if question == "redirect" {
                    return (StatusCode::TEMPORARY_REDIRECT, [("location", "/forbidden-redirect")], "private detail").into_response();
                }
                if question == "oversized" {
                    return Response::new(Body::from("x".repeat(2 * 1024 * 1024 + 1)));
                }
                let mut output = json!({"answer":"Four","tool":"none","arguments":"{}"});
                if ["photo", "start", "stop", "delete"].contains(&question) {
                    let tool = match question {
                        "photo" => "capture.photo", "start" => "capture.video_start",
                        "stop" => "capture.video_stop", _ => "sessions.delete_confirm",
                    };
                    if !payload["tool_results"].as_array().unwrap().iter().any(|r| r["tool"] == tool) {
                        output = json!({"answer":"","tool":tool,"arguments":if question == "delete" { "{\"confirmation_id\":\"invented\"}" } else { "{}" }});
                    } else if question == "photo" { output["answer"] = json!("Красный предмет"); }
                }
                if question == "invalid-arguments" { output["arguments"] = json!("[]"); }
                let mut result = json!({"choices":[{"index":0,"finish_reason":if question == "truncated" {"length"} else {"tool_calls"},
                    "message":{"role":"assistant","content":null,"tool_calls":[{"id":"call-fixture","type":"function", "function":{"name":"garageaid_response","arguments":output.to_string()}}]}}]});
                if expected_model == "deepseek-flash" && body["tool_choice"] == "required" {
                    let (name, args) = if question == "invalid-arguments" {
                        ("garageaid_action",json!({"tool":"capture.photo","arguments":"[]"}))
                    } else if output["tool"] == "none" {
                        ("garageaid_answer",json!({"answer":output["answer"]}))
                    } else {
                        ("garageaid_action",json!({"tool":output["tool"],"arguments":output["arguments"]}))
                    };
                    result["choices"][0]["message"]["tool_calls"][0]["function"] = json!({"name":name,"arguments":args.to_string()});
                }
                if expected_model != "deepseek-flash" {
                    result["choices"][0]["finish_reason"] = json!(if question == "truncated" { "length" } else { "stop" });
                    result["choices"][0]["message"].as_object_mut().unwrap().remove("tool_calls");
                    result["choices"][0]["message"]["content"] = json!(output.to_string());
                }
                Json(result).into_response()
            }
        })).route("/forbidden-redirect", post(|| async { panic!("redirect must not be followed"); #[allow(unreachable_code)] "" }));
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let endpoint = format!(
            "http://{}/beta/chat/completions",
            listener.local_addr().unwrap()
        );
        let server = tokio::spawn(async move {
            axum::serve(listener, service).await.unwrap();
        });
        Self {
            requests,
            server,
            endpoint,
            model: model.to_owned(),
            output,
        }
    }
    async fn fixture(&self) -> Fixture {
        Fixture::with_provider(
            "pathlib.Path(__file__).with_name('codex-was-started').write_text('unexpected')",
            Duration::ZERO,
            StatusCode::OK,
            "",
            garageaid_backend::ConversationProvider::DeepSeek {
                api_key: "deepseek-fixture-secret".into(),
                endpoint: self.endpoint.clone(),
                model: self.model.clone(),
                output: self.output,
            },
        )
        .await
    }
    fn payloads(&self) -> Vec<Value> {
        self.requests
            .lock()
            .unwrap()
            .iter()
            .map(|body| {
                serde_json::from_str(body["messages"][1]["content"][0]["text"].as_str().unwrap())
                    .unwrap()
            })
            .collect()
    }
}

#[tokio::test]
async fn deepseek_envelope_protocol_remains_available_without_retries() {
    let provider = Provider::with_model("deepseek-flash").await;
    let f = provider.fixture().await;
    let device = uuid::Uuid::new_v4();
    let session = uuid::Uuid::new_v4();
    f.session(session, false).await;
    f.select(device, session, 1).await;
    let body = f.turn_body(device, session, 1, "text");
    for _ in 0..2 {
        let response = f.post_json("/v1/turns", body.clone()).await;
        assert_eq!(response.status(), StatusCode::OK);
        assert_eq!(response.json::<Value>().await.unwrap()["answer"], "Four");
    }
    assert_eq!(provider.requests.lock().unwrap().len(), 1);
    f.assert_clean();
}

#[tokio::test]
async fn pro_selection_is_explicit_and_never_sends_images_or_captures() {
    let provider =
        Provider::with_output("deepseek-v4-pro", garageaid_backend::DeepSeekOutput::Split).await;
    let f = provider.fixture().await;
    let device = uuid::Uuid::new_v4();
    let session = uuid::Uuid::new_v4();
    f.session(session, false).await;
    f.select(device, session, 1).await;
    assert!(
        f.post_json("/v1/turns", f.turn_body(device, session, 1, "text"))
            .await
            .status()
            .is_success()
    );
    let payload = provider.payloads().pop().unwrap();
    assert_eq!(
        payload["device_context"]["capabilities"]["capture_photo"],
        false
    );
    assert_eq!(payload["settings"]["effective_model"], "deepseek-v4-pro");
    let mut body = f.turn_body(device, session, 1, "describe attached image");
    body["attachments"] = json!([photo_attachment()]);
    let response = f.post_json("/v1/turns", body).await;
    assert_eq!(response.status(), StatusCode::UNPROCESSABLE_ENTITY);
    assert_eq!(
        response.json::<Value>().await.unwrap()["error"]["code"],
        "model_vision_unsupported"
    );
    assert_eq!(provider.requests.lock().unwrap().len(), 1);
    let mut body = f.turn_body(device, session, 1, "invalid context");
    body["device_context"] = json!(true);
    assert_eq!(
        f.post_json("/v1/turns", body).await.status(),
        StatusCode::BAD_REQUEST
    );
    assert_eq!(provider.requests.lock().unwrap().len(), 1);
    f.assert_clean();
}

#[tokio::test]
async fn deepseek_uses_selected_history_and_ignores_foreign_model_overrides() {
    let provider = Provider::new().await;
    let f = provider.fixture().await;
    let device = uuid::Uuid::new_v4();
    let session = uuid::Uuid::new_v4();
    f.session(session, false).await;
    f.select(device, session, 1).await;
    for question in ["private dialog marker", "follow-up"] {
        assert!(
            f.post_json("/v1/turns", f.turn_body(device, session, 1, question))
                .await
                .status()
                .is_success()
        );
    }
    let next = uuid::Uuid::new_v4();
    f.session(next, false).await;
    f.select(device, next, 2).await;
    assert!(
        f.post_json("/v1/turns", f.turn_body(device, next, 2, "new dialog"))
            .await
            .status()
            .is_success()
    );
    let payloads = provider.payloads();
    assert_eq!(payloads[0]["history"], json!([]));
    assert!(
        payloads[1]["history"]
            .to_string()
            .contains("private dialog marker")
    );
    assert_eq!(payloads[2]["history"], json!([]));
    assert_eq!(payloads[2]["settings"]["provider"], "deepseek");
    assert_eq!(payloads[2]["settings"]["effective_model"], "deepseek-flash");
    let db = rusqlite::Connection::open(f.config.work_root.with_extension("sqlite3")).unwrap();
    let owner: String = db
        .query_row(
            "SELECT owner FROM sessions WHERE id=?1",
            [session.to_string()],
            |r| r.get(0),
        )
        .unwrap();
    db.execute(
        "INSERT INTO configuration VALUES(?1,1,?2)",
        rusqlite::params![
            owner,
            json!({"model":"old-codex-model","answer_style":"brief"}).to_string()
        ],
    )
    .unwrap();
    let settings: Value = reqwest::Client::new()
        .get(format!("{}/v1/configuration", f.url))
        .bearer_auth(&f.config.bearer_token)
        .send()
        .await
        .unwrap()
        .json()
        .await
        .unwrap();
    assert_eq!(settings["inactive_model_override"], "old-codex-model");
    assert!(settings["settings"].get("model").is_none());
    assert_eq!(settings["settings"]["answer_style"], "brief");
    assert!(!f.root.path().join("codex-was-started").exists());
    f.assert_clean();
}

#[tokio::test]
async fn changing_provider_invalidates_incompatible_pending_configuration() {
    use http_body_util::BodyExt;
    use tower::ServiceExt;
    let provider = Provider::new().await;
    let f = provider.fixture().await;
    let device = uuid::Uuid::new_v4();
    let session = uuid::Uuid::new_v4();
    f.session(session, true).await;
    f.select(device, session, 1).await;
    let mut old_config = f.config.clone();
    old_config.conversation_provider = garageaid_backend::ConversationProvider::Codex;
    old_config.codex_transport = CodexTransport::Exec;
    old_config.codex_model = Some("previous-codex-model".into());
    let old_app = app(old_config).unwrap();
    let body = f.tool_body(
        device,
        session,
        1,
        "Сменить модель",
        "configuration.propose",
        json!({"settings":{"model":"previous-codex-model"}}),
    );
    let response = old_app
        .oneshot(
            axum::http::Request::post("/v1/tools")
                .header("authorization", format!("Bearer {}", f.config.bearer_token))
                .header("content-type", "application/json")
                .body(Body::from(body.to_string()))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(response.status(), StatusCode::OK);
    let proposal: Value =
        serde_json::from_slice(&response.into_body().collect().await.unwrap().to_bytes()).unwrap();
    assert_eq!(
        f.post_json(
            "/v1/tools",
            f.tool_body(
                device,
                session,
                1,
                "Apply settings",
                "configuration.apply",
                json!({"proposal_id":proposal["proposal_id"]})
            )
        )
        .await
        .status(),
        StatusCode::BAD_REQUEST
    );
    let proposal = f
        .post_json(
            "/v1/tools",
            f.tool_body(
                device,
                session,
                1,
                "Сменить модель",
                "configuration.propose",
                json!({"settings":{"model":"deepseek-flash"}}),
            ),
        )
        .await
        .json::<Value>()
        .await
        .unwrap();
    assert!(
        f.post_json(
            "/v1/tools",
            f.tool_body(
                device,
                session,
                1,
                "Apply settings",
                "configuration.apply",
                json!({"proposal_id":proposal["proposal_id"]})
            )
        )
        .await
        .status()
        .is_success()
    );
    assert!(provider.requests.lock().unwrap().is_empty());
}

#[tokio::test]
async fn deepseek_photo_uses_device_result_and_keeps_tool_validation() {
    let provider = Provider::new().await;
    let f = provider.fixture().await;
    let device = uuid::Uuid::new_v4();
    let session = uuid::Uuid::new_v4();
    f.session(session, false).await;
    f.select(device, session, 1).await;
    // Without a declared capability, the existing application rejects capture.
    assert_eq!(
        f.post_json("/v1/turns", f.turn_body(device, session, 1, "photo"))
            .await
            .status(),
        StatusCode::BAD_REQUEST
    );
    let body = f.capture_body(device, session, "photo");
    let task = f.post_json("/v1/turns", body.clone());
    let supply = async {
        let action = f
            .capture_action(body["id"].as_str().unwrap(), device, 1)
            .await;
        assert!(
            f.post_json(
                "/v1/tool-results",
                capture_result_body(&body, &action, json!({"attachment":photo_attachment()}))
            )
            .await
            .status()
            .is_success()
        );
    };
    let (response, _) = tokio::join!(task, supply);
    assert!(response.status().is_success());
    let result: Value = response.json().await.unwrap();
    assert_eq!(result["answer"], "Красный предмет");
    {
        let requests = provider.requests.lock().unwrap();
        let content = &requests.last().unwrap()["messages"][1]["content"];
        assert_eq!(content.as_array().unwrap().len(), 2);
        assert!(
            content[1]["image_url"]["url"]
                .as_str()
                .unwrap()
                .starts_with("data:image/jpeg;base64,")
        );
    }
    assert_eq!(
        f.post_json("/v1/turns", f.turn_body(device, session, 1, "delete"))
            .await
            .status(),
        StatusCode::BAD_REQUEST
    );
    f.assert_clean();
}

#[tokio::test]
async fn deepseek_errors_and_timeout_never_retry_or_save_partial_answers() {
    let provider = Provider::new().await;
    let f = provider.fixture().await;
    let device = uuid::Uuid::new_v4();
    let session = uuid::Uuid::new_v4();
    f.session(session, false).await;
    f.select(device, session, 1).await;
    for question in [
        "http-fail",
        "redirect",
        "truncated",
        "invalid-arguments",
        "oversized",
        "slow",
    ] {
        let before = provider.requests.lock().unwrap().len();
        let response = f
            .post_json("/v1/turns", f.turn_body(device, session, 1, question))
            .await;
        assert_eq!(
            response.status(),
            if question == "slow" {
                StatusCode::GATEWAY_TIMEOUT
            } else {
                StatusCode::BAD_GATEWAY
            },
            "{question}"
        );
        assert!(
            !response
                .text()
                .await
                .unwrap()
                .contains("deepseek-fixture-secret")
        );
        assert_eq!(provider.requests.lock().unwrap().len(), before + 1);
    }
    let db = rusqlite::Connection::open(f.config.work_root.with_extension("sqlite3")).unwrap();
    assert_eq!(
        db.query_row("SELECT COUNT(*) FROM messages", [], |r| r
            .get::<_, usize>(0))
            .unwrap(),
        0
    );
    f.assert_clean();
}

#[tokio::test]
async fn deepseek_cancellation_discards_late_responses_and_never_replays() {
    let provider = Provider::new().await;
    let f = provider.fixture().await;
    let device = uuid::Uuid::new_v4();
    let session = uuid::Uuid::new_v4();
    f.session(session, false).await;
    f.select(device, session, 1).await;
    let body = f.turn_body(device, session, 1, "slow");
    let cancel = async {
        while provider.requests.lock().unwrap().is_empty() {
            tokio::time::sleep(Duration::from_millis(5)).await;
        }
        assert!(
            f.post_json(
                &format!("/v1/turns/{}/cancel", body["id"].as_str().unwrap()),
                json!({})
            )
            .await
            .status()
            .is_success()
        );
    };
    let (response, _) = tokio::join!(f.post_json("/v1/turns", body.clone()), cancel);
    assert_eq!(response.status(), StatusCode::CONFLICT);
    assert_eq!(
        f.post_json("/v1/turns", body).await.status(),
        StatusCode::CONFLICT
    );
    assert_eq!(provider.requests.lock().unwrap().len(), 1);
    let db = rusqlite::Connection::open(f.config.work_root.with_extension("sqlite3")).unwrap();
    assert_eq!(
        db.query_row("SELECT COUNT(*) FROM messages", [], |r| r
            .get::<_, usize>(0))
            .unwrap(),
        0
    );
    f.assert_clean();
}
