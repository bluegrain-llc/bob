use super::*;
use axum::{body::Body, http::HeaderMap, response::IntoResponse};
use serde_json::{Value, json};
use std::sync::Mutex;

struct Provider {
    requests: Arc<Mutex<Vec<Value>>>,
    server: tokio::task::JoinHandle<()>,
    endpoint: String,
}
impl Drop for Provider {
    fn drop(&mut self) {
        self.server.abort();
    }
}
impl Provider {
    async fn new() -> Self {
        let requests = Arc::new(Mutex::new(Vec::new()));
        let captured = requests.clone();
        let service = Router::new().route("/v1beta/interactions", post(move |headers: HeaderMap, Json(body): Json<Value>| {
            let captured = captured.clone();
            async move {
                assert_eq!(headers["x-goog-api-key"], "gemini-fixture-secret");
                assert_eq!(headers["api-revision"], "2026-05-20");
                assert!(!headers.contains_key("authorization"));
                assert_eq!(body["model"], "gemini-3.5-flash-lite");
                assert_eq!(body["generation_config"]["thinking_level"], "minimal");
                assert_eq!(body["store"], false);
                assert_eq!(body["stream"], false);
                assert!(body.get("previous_interaction_id").is_none());
                assert!(body.get("tools").is_none());
                assert_eq!(body["system_instruction"], include_str!("../../src/garageaid_instructions.txt"));
                let mut schema: Value = serde_json::from_str(include_str!("../../src/answer_schema.json")).unwrap();
                schema["properties"]["tool"]["enum"].as_array_mut().unwrap().retain(|name| name != "workshop.query" && name != "agent.status");
                assert_eq!(body["response_format"]["schema"], schema);
                let payload: Value = serde_json::from_str(body["input"][0]["text"].as_str().unwrap()).unwrap();
                captured.lock().unwrap().push(body.clone());
                let question = payload["question"].as_str().unwrap();
                if question == "slow" { tokio::time::sleep(Duration::from_secs(10)).await; }
                if question == "http-fail" {
                    return (StatusCode::TOO_MANY_REQUESTS, "private upstream detail gemini-fixture-secret").into_response();
                }
                if question == "oversized" { return Body::from("x".repeat(2 * 1024 * 1024 + 1)).into_response(); }
                let mut output = json!({"answer":"Four","tool":"none","arguments":"{}"});
                if question == "photo" {
                    if payload["tool_results"].as_array().unwrap().is_empty() {
                        output = json!({"answer":"","tool":"capture.photo","arguments":"{}"});
                    } else { output["answer"] = json!("Красный предмет"); }
                }
                if question == "invalid-arguments" { output["arguments"] = json!("[]"); }
                let mut result = json!({"status":if question == "truncated" { "incomplete" } else { "completed" },"steps":[{"type":"model_output","content":[{"type":"text","text":output.to_string()}]}]});
                if question == "native-tool" { result["steps"].as_array_mut().unwrap().push(json!({"type":"function_call","name":"capture.photo"})); }
                Json(result).into_response()
            }
        }));
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let endpoint = format!(
            "http://{}/v1beta/interactions",
            listener.local_addr().unwrap()
        );
        let server = tokio::spawn(async move {
            axum::serve(listener, service).await.unwrap();
        });
        Self {
            requests,
            server,
            endpoint,
        }
    }
    async fn fixture(&self) -> Fixture {
        Fixture::with_provider(
            "pathlib.Path(__file__).with_name('codex-was-started').write_text('unexpected')",
            Duration::ZERO,
            StatusCode::OK,
            "",
            garageaid_backend::ConversationProvider::Gemini {
                api_key: "gemini-fixture-secret".into(),
                endpoint: self.endpoint.clone(),
                model: "gemini-3.5-flash-lite".into(),
            },
        )
        .await
    }
}

#[tokio::test]
async fn gemini_uses_explicit_history_and_only_validated_device_images() {
    let provider = Provider::new().await;
    let f = provider.fixture().await;
    let device = uuid::Uuid::new_v4();
    let session = uuid::Uuid::new_v4();
    f.session(session, false).await;
    f.select(device, session, 1).await;
    for text in ["private marker", "follow-up"] {
        assert!(
            f.post_json("/v1/turns", f.turn_body(device, session, 1, text))
                .await
                .status()
                .is_success()
        );
    }
    let body = f.capture_body(device, session, "photo");
    let supply = async {
        let action = f
            .capture_action(body["id"].as_str().unwrap(), device, 1)
            .await;
        assert!(
            provider.requests.lock().unwrap().last().unwrap()["input"]
                .as_array()
                .unwrap()
                .len()
                == 1
        );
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
    let (response, _) = tokio::join!(f.post_json("/v1/turns", body.clone()), supply);
    assert_eq!(
        response.json::<Value>().await.unwrap()["answer"],
        "Красный предмет"
    );
    let next = uuid::Uuid::new_v4();
    f.session(next, false).await;
    f.select(device, next, 2).await;
    assert!(
        f.post_json("/v1/turns", f.turn_body(device, next, 2, "new dialog"))
            .await
            .status()
            .is_success()
    );
    let requests = provider.requests.lock().unwrap();
    let payload = |index: usize| {
        serde_json::from_str::<Value>(requests[index]["input"][0]["text"].as_str().unwrap())
            .unwrap()
    };
    assert_eq!(payload(0)["history"], json!([]));
    assert!(payload(1)["history"].to_string().contains("private marker"));
    assert_eq!(payload(4)["history"], json!([]));
    assert_eq!(payload(4)["settings"]["provider"], "gemini");
    assert_eq!(
        payload(4)["settings"]["effective_model"],
        "gemini-3.5-flash-lite"
    );
    let image = &requests[3]["input"][1];
    assert_eq!(image["type"], "image");
    assert_eq!(image["mime_type"], "image/jpeg");
    assert_eq!(image["data"], photo_attachment()["frames"][0]["jpeg"]);
    assert!(!f.root.path().join("codex-was-started").exists());
    f.assert_clean();
}

#[tokio::test]
async fn gemini_failures_never_retry_publish_partial_answers_or_run_native_actions() {
    let provider = Provider::new().await;
    let f = provider.fixture().await;
    let device = uuid::Uuid::new_v4();
    let session = uuid::Uuid::new_v4();
    f.session(session, false).await;
    f.select(device, session, 1).await;
    for text in [
        "http-fail",
        "oversized",
        "truncated",
        "invalid-arguments",
        "native-tool",
        "slow",
    ] {
        let before = provider.requests.lock().unwrap().len();
        let response = f
            .post_json("/v1/turns", f.turn_body(device, session, 1, text))
            .await;
        assert_eq!(
            response.status(),
            if text == "slow" {
                StatusCode::GATEWAY_TIMEOUT
            } else {
                StatusCode::BAD_GATEWAY
            },
            "{text}"
        );
        assert!(
            !response
                .text()
                .await
                .unwrap()
                .contains("gemini-fixture-secret")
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
async fn gemini_cancelled_turns_are_not_saved_or_replayed() {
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
    f.assert_clean();
}
