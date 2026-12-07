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
        let service = Router::new().route("/v1/responses", post(move |headers: HeaderMap, Json(body): Json<Value>| {
            let captured = captured.clone();
            async move {
                assert_eq!(headers["authorization"], "Bearer openai-fixture-secret");
                assert!(!headers.contains_key("x-goog-api-key"));
                assert_eq!(body["model"], "gpt-5.4-mini");
                assert_eq!(body["reasoning"]["effort"], "none");
                assert_eq!(body["service_tier"], "fast");
                assert_eq!(body["store"], false);
                assert_eq!(body["stream"], false);
                assert_eq!(body["max_output_tokens"], 8192);
                assert_eq!(body["parallel_tool_calls"], false);
                assert!(body.get("previous_response_id").is_none());
                assert!(body.get("conversation").is_none());
                let functions=body["tools"].as_array().unwrap();
                assert!(functions.iter().all(|f| f["type"]=="function" && f["strict"]==true && f["parameters"]["additionalProperties"]==false));
                assert!(functions.iter().any(|f|f["name"]=="garageaid_answer"));
                assert!(functions.iter().all(|f|f["name"]!="garageaid_response"));
                assert_eq!(body["tool_choice"],"required");
                assert!(body["instructions"].as_str().unwrap().contains("sessions_search(query)"));
                assert!(body["instructions"].as_str().unwrap().contains("Deletion always requires preview first"));
                assert!(!body["instructions"].as_str().unwrap().contains("Use only JSON with this schema"));
                let payload: Value = serde_json::from_str(body["input"][0]["content"][0]["text"].as_str().unwrap()).unwrap();
                captured.lock().unwrap().push(body.clone());
                let question = payload["question"].as_str().unwrap();
                if question == "slow" { tokio::time::sleep(Duration::from_secs(10)).await; }
                if question == "http-fail" {
                    return (StatusCode::TOO_MANY_REQUESTS, "private upstream detail openai-fixture-secret").into_response();
                }
                if question == "oversized" { return Body::from("x".repeat(2 * 1024 * 1024 + 1)).into_response(); }
                let mut output = json!({"answer":"Four","tool":"none","arguments":"{}"});
                if question == "photo" {
                    if payload["tool_results"].as_array().unwrap().is_empty() {
                        output = json!({"answer":"","tool":"capture.photo","arguments":"{}"});
                    } else { output["answer"] = json!("Красный предмет"); }
                }
                if ["start","stop"].contains(&question) {
                    if question=="stop" { assert_eq!(payload["device_context"]["capabilities"]["video_start"],false); assert_eq!(payload["device_context"]["capabilities"]["capture_photo"],false); }

                    if payload["tool_results"].as_array().unwrap().is_empty() {
                        output=json!({"answer":"","tool":if question=="start" { "capture.video_start" } else { "capture.video_stop" },"arguments":"{}"});
                    } else {
                        let completed=if question=="start" { "video_start" } else { "video_stop" };
                        assert_eq!(payload["device_context"]["recording"],question=="start");
                        assert_eq!(payload["device_context"]["capabilities"][completed],false);
                        assert!(functions.iter().all(|f|f["name"]!=format!("capture_{completed}")));
                        // A receipt may revoke capabilities, never grant a new one.
                        assert_eq!(payload["device_context"]["capabilities"][if question=="start" { "video_stop" } else { "video_start" }],false);
                    }
                }
                if question == "invalid-arguments" { output["arguments"] = json!("[]"); }
                let name=if output["tool"]=="none" { "garageaid_answer".to_string() } else { output["tool"].as_str().unwrap().replace('.',"_") };
                let mut arguments=if name=="garageaid_answer" { json!({"answer":output["answer"]}).to_string() } else { "{}".to_string() };
                if question=="invalid-arguments" { arguments="[]".to_string(); }
                let mut result = json!({"status":if question == "truncated" { "incomplete" } else { "completed" },"error":null,"incomplete_details":null,"output":[{"type":"function_call","name":name,"status":"completed","call_id":"fixture-call","arguments":arguments}]});
                if question == "native-tool" { result["output"].as_array_mut().unwrap().push(json!({"type":"web_search_call"})); }
                if question == "unfinished-call" { result["output"][0]["status"] = json!("in_progress"); }
                if question == "unknown-function" { result["output"][0]["name"] = json!("capture.photo"); }
                Json(result).into_response()
            }
        }));
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let endpoint = format!("http://{}/v1/responses", listener.local_addr().unwrap());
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
            garageaid_backend::ConversationProvider::OpenAi {
                api_key: "openai-fixture-secret".into(),
                endpoint: self.endpoint.clone(),
                model: "gpt-5.4-mini".into(),
                service_tier: "fast".into(),
            },
        )
        .await
    }
}

#[tokio::test]
async fn openai_uses_explicit_history_and_only_validated_device_images() {
    let provider = Provider::new().await;
    let f = provider.fixture().await;
    let device = uuid::Uuid::new_v4();
    let session = uuid::Uuid::new_v4();
    f.session(session, false).await;
    f.select(device, session, 1).await;
    for text in ["private marker", "follow-up"] {
        let mut body = f.turn_body(device, session, 1, text);
        body["device_context"] =
            json!({"selected_dialog":{"id":"forged-dialog","title":"forged-title"}});
        assert!(f.post_json("/v1/turns", body).await.status().is_success());
    }
    let body = f.capture_body(device, session, "photo");
    let supply = async {
        let action = f
            .capture_action(body["id"].as_str().unwrap(), device, 1)
            .await;
        assert!(
            provider.requests.lock().unwrap().last().unwrap()["input"][0]["content"]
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
        serde_json::from_str::<Value>(
            requests[index]["input"][0]["content"][0]["text"]
                .as_str()
                .unwrap(),
        )
        .unwrap()
    };
    assert_eq!(payload(0)["history"], json!([]));
    assert_eq!(
        payload(0)["device_context"]["selected_dialog"]["id"],
        session.to_string()
    );
    assert_eq!(
        payload(0)["device_context"]["selected_dialog"]["title"],
        "Генератор"
    );
    assert!(payload(1)["history"].to_string().contains("private marker"));
    assert_eq!(payload(4)["history"], json!([]));
    assert_eq!(payload(4)["settings"]["provider"], "openai");
    assert_eq!(payload(4)["settings"]["effective_model"], "gpt-5.4-mini");
    let image = &requests[3]["input"][0]["content"][1];
    assert_eq!(image["type"], "input_image");
    assert_eq!(image["detail"], "auto");
    assert_eq!(
        image["image_url"],
        format!(
            "data:image/jpeg;base64,{}",
            photo_attachment()["frames"][0]["jpeg"].as_str().unwrap()
        )
    );
    assert_eq!(payload(4)["settings"]["requested_service_tier"], "fast");
    assert!(!f.root.path().join("codex-was-started").exists());
    f.assert_clean();
}

#[tokio::test]
async fn openai_failures_never_retry_publish_partial_answers_or_run_native_actions() {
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
        "unfinished-call",
        "unknown-function",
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
                .contains("openai-fixture-secret")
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
async fn openai_cancelled_turns_are_not_saved_or_replayed() {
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

#[tokio::test]
async fn completed_video_receipts_revoke_stale_operations_before_model_continuation() {
    let provider = Provider::new().await;
    let f = provider.fixture().await;
    for question in ["start", "stop"] {
        let device = uuid::Uuid::new_v4();
        let session = uuid::Uuid::new_v4();
        f.session(session, false).await;
        f.select(device, session, 1).await;
        let mut body = f.capture_body(device, session, question);
        body["device_context"]["capabilities"] =
            json!({"capture_photo":true,"video_start":true,"video_stop":question=="stop"});
        body["device_context"]["recording"] = json!(question == "stop");
        let supply = async {
            let action = f
                .capture_action(body["id"].as_str().unwrap(), device, 1)
                .await;
            let result = if question == "start" {
                json!({"recording":true})
            } else {
                json!({"recording":false,"media":{"id":uuid::Uuid::new_v4(),"kind":"video","label":"Fixture","duration_ms":2000,"status":"ready"}})
            };
            assert!(
                f.post_json(
                    "/v1/tool-results",
                    capture_result_body(&body, &action, result)
                )
                .await
                .status()
                .is_success()
            );
        };
        let (response, ()) = tokio::join!(f.post_json("/v1/turns", body.clone()), supply);
        assert_eq!(response.status(), StatusCode::OK);
    }
    assert_eq!(provider.requests.lock().unwrap().len(), 4);
    f.assert_clean();
}
