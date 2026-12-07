use super::*;
use serde_json::{Value, json};

struct Provider {
    directory: TempDir,
    binary: std::path::PathBuf,
}
impl Provider {
    fn new() -> Self {
        let directory = tempfile::tempdir().unwrap();
        let binary = directory.path().join("claude-fixture");
        std::fs::write(&binary, r#"#!/usr/bin/python3
import sys,pathlib,json,time,os,subprocess
sys.excepthook=lambda t,e,tb: pathlib.Path(__file__).with_name('fixture-error').write_text(str(t)+': '+str(e))
args=sys.argv[1:]
for flag in ['--safe-mode','--restricted','--strict-mcp-config','--disable-slash-commands','--no-chrome','--no-session-persistence','--verbose']:
 assert flag in args, flag
for flag,value in {'--tools':'','--setting-sources':'','--effort':'low','--model':'claude-haiku-5-5','--input-format':'stream-json','--output-format':'stream-json'}.items():
 assert args[args.index(flag)+1] == value, flag
assert json.loads(args[args.index('--mcp-config')+1]) == {'mcpServers':{}}
assert json.loads(args[args.index('--settings')+1])['disableAllHooks']
assert os.environ['MAX_THINKING_TOKENS'] == '0'
assert not any(k in os.environ for k in ['OPENAI_API_KEY','GARAGEAID_BEARER_TOKEN','GEMINI_API_KEY','ANTHROPIC_API_KEY','DEEPSEEK_API_KEY'])
assert pathlib.Path.cwd().stat().st_mode & 0o077 == 0, oct(pathlib.Path.cwd().stat().st_mode)
input=json.loads(sys.stdin.readline()); assert not sys.stdin.read()
assert input['type']=='user' and input['message']['role']=='user'
content=input['message']['content']; payload=json.loads(content[0]['text'])
with pathlib.Path(__file__).with_name('requests.jsonl').open('a') as f:f.write(json.dumps(input)+'\n')
question=payload['question']
if question in ['slow','shutdown_delay']:
 child=subprocess.Popen(['sleep','30'])
 pathlib.Path(__file__).with_name('child.pid').write_text(str(child.pid))
 if question=='slow':time.sleep(30)
output={'answer':'Four','tool':'none','arguments':'{}'}
if question=='photo':
 if not payload['tool_results']: output={'answer':'','tool':'capture.photo','arguments':'{}'}
 else:
  assert len(content)==2 and content[1]['source']['media_type']=='image/jpeg'
  output['answer']='Красный предмет'
if question=='invalid':output['arguments']='[]'
if question=='partial':
 print(json.dumps({'type':'assistant','message':{'content':[{'type':'text','text':json.dumps(output)}]}}));sys.exit(0)
result={'type':'result','subtype':'success','is_error':False,'structured_output':output}
if question=='failed':result['is_error']=True
print(json.dumps(result),flush=question=='shutdown_delay')
if question=='duplicate':print(json.dumps(result))
if question=='trailing':print('invalid trailing output')
if question=='shutdown_delay':time.sleep(30)
"#).unwrap();
        std::fs::set_permissions(&binary, std::fs::Permissions::from_mode(0o700)).unwrap();
        Self { directory, binary }
    }
    async fn fixture(&self) -> Fixture {
        Fixture::with_provider(
            "raise AssertionError('Codex must not start')",
            Duration::ZERO,
            StatusCode::OK,
            "",
            garageaid_backend::ConversationProvider::Claude {
                binary: self.binary.clone(),
                model: "claude-haiku-5-5".into(),
            },
        )
        .await
    }
    fn requests(&self) -> Vec<Value> {
        std::fs::read_to_string(self.directory.path().join("requests.jsonl"))
            .unwrap_or_default()
            .lines()
            .map(|s| serde_json::from_str(s).unwrap())
            .collect()
    }
    async fn assert_child_stopped(&self) {
        let path = self.directory.path().join("child.pid");
        let pid: i32 = std::fs::read_to_string(path).unwrap().parse().unwrap();
        for _ in 0..100 {
            let status = std::fs::read_to_string(format!("/proc/{pid}/stat"));
            if status.is_err() || status.unwrap().split_whitespace().nth(2) == Some("Z") {
                return;
            }
            tokio::time::sleep(Duration::from_millis(10)).await;
        }
        panic!("Claude descendant still running after cancellation");
    }
}

#[tokio::test]
async fn claude_login_provider_preserves_history_and_photo_tool_round_trip() {
    let provider = Provider::new();
    let f = provider.fixture().await;
    let device = uuid::Uuid::new_v4();
    let session = uuid::Uuid::new_v4();
    f.session(session, false).await;
    f.select(device, session, 1).await;
    for text in ["private marker", "follow-up"] {
        let response = f
            .post_json("/v1/turns", f.turn_body(device, session, 1, text))
            .await;
        assert!(
            response.status().is_success(),
            "fixture error: {:?}",
            std::fs::read_to_string(provider.directory.path().join("fixture-error"))
        );
    }
    let body = f.capture_body(device, session, "photo");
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
    let requests = provider.requests();
    let payload = |index: usize| {
        serde_json::from_str::<Value>(
            requests[index]["message"]["content"][0]["text"]
                .as_str()
                .unwrap(),
        )
        .unwrap()
    };
    assert_eq!(payload(0)["history"], json!([]));
    assert!(payload(1)["history"].to_string().contains("private marker"));
    assert_eq!(payload(4)["history"], json!([]));
    assert_eq!(payload(4)["settings"]["provider"], "claude");
    assert_eq!(
        requests[3]["message"]["content"][1]["source"]["data"],
        photo_attachment()["frames"][0]["jpeg"]
    );
    f.assert_clean();
}

#[tokio::test]
async fn claude_partial_failure_timeout_and_cancellation_never_publish_or_leave_children() {
    let provider = Provider::new();
    let f = provider.fixture().await;
    let device = uuid::Uuid::new_v4();
    let session = uuid::Uuid::new_v4();
    f.session(session, false).await;
    f.select(device, session, 1).await;
    for text in [
        "invalid",
        "partial",
        "failed",
        "duplicate",
        "trailing",
        "slow",
    ] {
        assert_eq!(
            f.post_json("/v1/turns", f.turn_body(device, session, 1, text))
                .await
                .status(),
            if text == "slow" {
                StatusCode::GATEWAY_TIMEOUT
            } else {
                StatusCode::BAD_GATEWAY
            },
            "{text}"
        );
    }
    provider.assert_child_stopped().await;
    std::fs::remove_file(provider.directory.path().join("child.pid")).unwrap();
    let body = f.turn_body(device, session, 1, "slow");
    let cancel = async {
        while !provider.directory.path().join("child.pid").exists() {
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
    provider.assert_child_stopped().await;
    assert_eq!(provider.requests().len(), 7);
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
async fn claude_terminal_result_ends_single_use_process_and_descendants_without_shutdown_delay() {
    let provider = Provider::new();
    let f = provider.fixture().await;
    let device = uuid::Uuid::new_v4();
    let session = uuid::Uuid::new_v4();
    f.session(session, false).await;
    f.select(device, session, 1).await;
    // The fixture keeps both the parent and an inherited-stdout descendant
    // alive for 30 seconds after publishing its complete successful result.
    // GarageAid's 500 ms fixture deadline must still permit this completed answer.
    let response = f
        .post_json(
            "/v1/turns",
            f.turn_body(device, session, 1, "shutdown_delay"),
        )
        .await;
    assert_eq!(response.status(), StatusCode::OK);
    assert_eq!(response.json::<Value>().await.unwrap()["answer"], "Four");
    provider.assert_child_stopped().await;
    f.assert_clean();
}
