use axum::{Json, Router, extract::Multipart, http::StatusCode, routing::post};
use bob_backend::{AskResponse, Config, app};
use reqwest::multipart::{Form, Part};
use std::{
    io::Cursor,
    os::unix::fs::PermissionsExt,
    sync::{
        Arc,
        atomic::{AtomicUsize, Ordering},
    },
    time::Duration,
};
use tempfile::TempDir;
use tokio::io::{AsyncReadExt, AsyncWriteExt};

struct Fixture {
    root: TempDir,
    config: Config,
    upstream_calls: Arc<AtomicUsize>,
    upstream: tokio::task::JoinHandle<()>,
    server: tokio::task::JoinHandle<()>,
    url: String,
}
impl Drop for Fixture {
    fn drop(&mut self) {
        self.upstream.abort();
        self.server.abort();
    }
}
impl Fixture {
    async fn new(script: &str, delay: Duration, upstream_status: StatusCode) -> Self {
        Self::with_key(script, delay, upstream_status, "test-key").await
    }
    async fn with_key(
        script: &str,
        delay: Duration,
        upstream_status: StatusCode,
        key: &str,
    ) -> Self {
        let root = tempfile::tempdir().unwrap();
        let bin = root.path().join("codex-test");
        std::fs::write(
            &bin,
            format!("#!/usr/bin/python3\nimport sys,pathlib,time,os\n{script}\n"),
        )
        .unwrap();
        std::fs::set_permissions(&bin, std::fs::Permissions::from_mode(0o700)).unwrap();
        let upstream_calls = Arc::new(AtomicUsize::new(0));
        let calls = upstream_calls.clone();
        let mock = Router::new().route("/transcribe", post(move |mut fields: Multipart| {
            let calls = calls.clone();
            async move {
                calls.fetch_add(1, Ordering::SeqCst);
                let mut names = Vec::new();
                while let Some(field) = fields.next_field().await.unwrap() {
                    let name = field.name().unwrap().to_string();
                    let value = field.bytes().await.unwrap();
                    if name == "languages[]" { assert_eq!(value, "ru"); }
                    if name == "model" { assert_eq!(value, "gpt-transcribe"); }
                    names.push(name);
                }
                assert!(names.contains(&"file".into()));
                tokio::time::sleep(delay).await;
                (upstream_status, Json(serde_json::json!({"text":"Боб, смотри, что это за деталь? $(touch injected)"})))
            }
        }));
        let upstream_listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let upstream_url = format!(
            "http://{}/transcribe",
            upstream_listener.local_addr().unwrap()
        );
        let upstream = tokio::spawn(async move {
            axum::serve(upstream_listener, mock).await.unwrap();
        });
        let config = Config {
            bind: "127.0.0.1:0".into(),
            bearer_token: "test-token-which-has-at-least-32-characters".into(),
            openai_api_key: key.into(),
            transcription_url: upstream_url,
            codex_bin: bin,
            codex_model: None,
            work_root: root.path().join("requests"),
            transcription_timeout: Duration::from_secs(2),
            codex_timeout: Duration::from_millis(500),
            request_timeout: Duration::from_secs(4),
        };
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let url = format!("http://{}", listener.local_addr().unwrap());
        let application = app(config.clone()).unwrap();
        let server = tokio::spawn(async move {
            axum::serve(listener, application).await.unwrap();
        });
        Self {
            root,
            config,
            upstream_calls,
            upstream,
            server,
            url,
        }
    }
    fn form(&self, valid: bool) -> Form {
        self.form_with_transcript(valid, None)
    }
    fn form_with_transcript(&self, valid: bool, transcript: Option<&str>) -> Form {
        let mut cursor = Cursor::new(Vec::new());
        let spec = hound::WavSpec {
            channels: 1,
            sample_rate: 16000,
            bits_per_sample: 16,
            sample_format: hound::SampleFormat::Int,
        };
        {
            let mut writer = hound::WavWriter::new(&mut cursor, spec).unwrap();
            for _ in 0..16000 {
                writer.write_sample(400i16).unwrap();
            }
            writer.finalize().unwrap();
        }
        let mut jpeg = Cursor::new(Vec::new());
        image::RgbImage::from_pixel(32, 24, image::Rgb([20, 40, 60]))
            .write_to(&mut jpeg, image::ImageFormat::Jpeg)
            .unwrap();
        let form = Form::new().text("request_id", "d2706c3d-a6f7-40a6-aa8d-c00fd314feec")
            .text("source", r#"{"source_id":"camera:0","captured_at":"2026-12-05T00:00:00Z","width":32,"height":24}"#)
            .part("image", Part::bytes(jpeg.into_inner()).file_name("capture.jpg"));
        if let Some(text) = transcript {
            form.text("transcript", text.to_owned())
        } else {
            form.part(
                "audio",
                Part::bytes(if valid {
                    cursor.into_inner()
                } else {
                    b"invalid audio".to_vec()
                })
                .file_name("question.wav"),
            )
        }
    }
    async fn ask(&self, valid: bool) -> reqwest::Response {
        reqwest::Client::new()
            .post(format!("{}/v1/ask", self.url))
            .bearer_auth(&self.config.bearer_token)
            .multipart(self.form(valid))
            .send()
            .await
            .unwrap()
    }
    fn assert_clean(&self) {
        assert_eq!(
            std::fs::read_dir(&self.config.work_root).unwrap().count(),
            0
        );
    }
}
const SUCCESS: &str = r#"
args=sys.argv
assert args[1]=='exec'
assert args[args.index('--sandbox')+1]=='read-only'
assert '--ephemeral' in args and '--ignore-user-config' in args
assert pathlib.Path.cwd().parent.name=='requests'
assert pathlib.Path(args[args.index('--image')+1]).read_bytes()[:2]==b'\xff\xd8'
prompt=sys.stdin.read()
assert 'Боб, смотри' in prompt and '$(touch injected)' in prompt
assert 'OPENAI_API_KEY' not in os.environ and 'BOB_BEARER_TOKEN' not in os.environ
pathlib.Path(args[args.index('--output-last-message')+1]).write_text('Это тестовая деталь. Покажите маркировку крупнее.',encoding='utf-8')
"#;

#[tokio::test]
async fn russian_audio_image_contract_cleanup_and_repetition() {
    let fixture = Fixture::new(SUCCESS, Duration::ZERO, StatusCode::OK).await;
    for _ in 0..2 {
        let response = fixture.ask(true).await;
        assert_eq!(
            response.status(),
            StatusCode::OK,
            "{}",
            response.text().await.unwrap()
        );
        let answer: AskResponse = response.json().await.unwrap();
        assert!(answer.transcript.starts_with("Боб, смотри"));
        assert!(answer.answer.starts_with("Это тестовая деталь"));
        assert!(
            answer.timings_ms.total >= answer.timings_ms.transcription + answer.timings_ms.codex
        );
        fixture.assert_clean();
    }
    assert_eq!(fixture.upstream_calls.load(Ordering::SeqCst), 2);
    assert!(!fixture.root.path().join("injected").exists());
}

#[tokio::test]
async fn local_transcript_skips_paid_transcription_and_needs_no_api_key() {
    let fixture =
        Fixture::with_key(SUCCESS, Duration::ZERO, StatusCode::TOO_MANY_REQUESTS, "").await;
    let client = reqwest::Client::new();
    let text = "Боб, смотри, что это за деталь? $(touch injected)";
    for _ in 0..2 {
        let response = client
            .post(format!("{}/v1/ask", fixture.url))
            .bearer_auth(&fixture.config.bearer_token)
            .multipart(fixture.form_with_transcript(true, Some(text)))
            .send()
            .await
            .unwrap();
        assert_eq!(response.status(), StatusCode::OK);
        let answer: AskResponse = response.json().await.unwrap();
        assert_eq!(answer.transcript, text);
        assert_eq!(answer.timings_ms.transcription, 0);
        assert!(answer.answer.starts_with("Это тестовая деталь"));
        fixture.assert_clean();
    }
    let cloud = fixture.ask(true).await;
    assert_eq!(cloud.status(), StatusCode::SERVICE_UNAVAILABLE);
    assert!(
        cloud
            .text()
            .await
            .unwrap()
            .contains("Выберите распознавание на телефоне")
    );
    assert_eq!(fixture.upstream_calls.load(Ordering::SeqCst), 0);
    assert!(!fixture.root.path().join("injected").exists());
}

#[tokio::test]
async fn rejects_empty_oversized_duplicate_invalid_utf8_and_mixed_transcripts() {
    let fixture = Fixture::new(SUCCESS, Duration::ZERO, StatusCode::OK).await;
    let client = reqwest::Client::new();
    let cases = vec![
        fixture.form_with_transcript(true, Some("  \n\t ")),
        fixture.form_with_transcript(true, Some(&"я".repeat(8001))),
        fixture
            .form_with_transcript(true, Some("Боб смотри"))
            .text("transcript", "Дубликат"),
        fixture
            .form(true)
            .text("transcript", "Аудио вместе с текстом"),
        fixture
            .form_with_transcript(true, Some("Вопрос"))
            .part("audio", Part::bytes(vec![])),
        fixture
            .form_with_transcript(true, None)
            .part("transcript", Part::bytes(vec![0xff])),
        Form::new().text("request_id", "d2706c3d-a6f7-40a6-aa8d-c00fd314feec"),
    ];
    for form in cases {
        let response = client
            .post(format!("{}/v1/ask", fixture.url))
            .bearer_auth(&fixture.config.bearer_token)
            .multipart(form)
            .send()
            .await
            .unwrap();
        assert_eq!(response.status(), StatusCode::BAD_REQUEST);
    }
    assert_eq!(fixture.upstream_calls.load(Ordering::SeqCst), 0);
    fixture.assert_clean();
}
#[tokio::test]
async fn rejects_unauthorized_malformed_duplicate_and_oversized_before_upstream() {
    let fixture = Fixture::new(SUCCESS, Duration::ZERO, StatusCode::OK).await;
    let client = reqwest::Client::new();
    let response = client
        .post(format!("{}/v1/ask", fixture.url))
        .body("not even multipart")
        .send()
        .await
        .unwrap();
    assert_eq!(response.status(), StatusCode::UNAUTHORIZED);
    assert_eq!(fixture.ask(false).await.status(), StatusCode::BAD_REQUEST);
    let duplicate = fixture
        .form(true)
        .text("request_id", "d2706c3d-a6f7-40a6-aa8d-c00fd314feec");
    assert_eq!(
        client
            .post(format!("{}/v1/ask", fixture.url))
            .bearer_auth(&fixture.config.bearer_token)
            .multipart(duplicate)
            .send()
            .await
            .unwrap()
            .status(),
        StatusCode::BAD_REQUEST
    );
    let oversized = Form::new().part("audio", Part::bytes(vec![0u8; 9 * 1024 * 1024]));
    assert!(
        !client
            .post(format!("{}/v1/ask", fixture.url))
            .bearer_auth(&fixture.config.bearer_token)
            .multipart(oversized)
            .send()
            .await
            .unwrap()
            .status()
            .is_success()
    );
    assert_eq!(fixture.upstream_calls.load(Ordering::SeqCst), 0);
    fixture.assert_clean();
}
#[tokio::test]
async fn busy_rejects_parallel_request_and_recovers() {
    let fixture = Fixture::new(SUCCESS, Duration::from_millis(200), StatusCode::OK).await;
    let first = fixture.ask(true);
    let second = async {
        while fixture.upstream_calls.load(Ordering::SeqCst) == 0 {
            tokio::task::yield_now().await;
        }
        assert_eq!(fixture.ask(true).await.status(), StatusCode::CONFLICT);
    };
    let (response, _) = tokio::join!(first, second);
    assert_eq!(response.status(), StatusCode::OK);
    assert_eq!(fixture.ask(true).await.status(), StatusCode::OK);
    fixture.assert_clean();
}
#[tokio::test]
async fn agent_timeout_kills_process_tree_and_cleans_media() {
    let script = "import subprocess\nchild=subprocess.Popen(['sleep','20'])\n(pathlib.Path.cwd().parent.parent/'child.pid').write_text(str(child.pid))\nsys.stdin.read()\ntime.sleep(20)";
    let fixture = Fixture::new(script, Duration::ZERO, StatusCode::OK).await;
    assert_eq!(
        fixture.ask(true).await.status(),
        StatusCode::GATEWAY_TIMEOUT
    );
    fixture.assert_clean();
    let child_pid = std::fs::read_to_string(fixture.root.path().join("child.pid")).unwrap();
    if let Ok(status) = std::fs::read_to_string(format!("/proc/{}/stat", child_pid.trim())) {
        assert!(
            status.split_whitespace().nth(2) == Some("Z"),
            "Agent descendant is still alive"
        );
    }
    assert_eq!(
        fixture.ask(true).await.status(),
        StatusCode::GATEWAY_TIMEOUT
    );
    fixture.assert_clean();
}
#[tokio::test]
async fn upstream_failure_and_agent_exit_are_russian_and_recoverable() {
    let fixture = Fixture::new(SUCCESS, Duration::ZERO, StatusCode::TOO_MANY_REQUESTS).await;
    let response = fixture.ask(true).await;
    assert_eq!(response.status(), StatusCode::BAD_GATEWAY);
    assert!(
        response
            .text()
            .await
            .unwrap()
            .contains("Не удалось распознать")
    );
    fixture.assert_clean();
    let fixture = Fixture::new("sys.exit(1)", Duration::ZERO, StatusCode::OK).await;
    assert_eq!(fixture.ask(true).await.status(), StatusCode::BAD_GATEWAY);
    fixture.assert_clean();
}

#[tokio::test]
async fn stalled_upload_times_out_and_releases_admission() {
    let fixture = Fixture::new(SUCCESS, Duration::ZERO, StatusCode::OK).await;
    let address = fixture.url.trim_start_matches("http://");
    let mut stream = tokio::net::TcpStream::connect(address).await.unwrap();
    let headers = format!(
        "POST /v1/ask HTTP/1.1\r\nHost: {address}\r\nAuthorization: Bearer {}\r\nContent-Type: multipart/form-data; boundary=stall\r\nContent-Length: 1000\r\nConnection: close\r\n\r\n",
        fixture.config.bearer_token
    );
    stream.write_all(headers.as_bytes()).await.unwrap();
    let mut response = Vec::new();
    tokio::time::timeout(Duration::from_secs(6), stream.read_to_end(&mut response))
        .await
        .unwrap()
        .unwrap();
    let text = String::from_utf8_lossy(&response);
    assert!(text.contains("504 Gateway Timeout"), "{text}");
    assert!(text.contains("Время запроса истекло"));
    assert_eq!(fixture.ask(true).await.status(), StatusCode::OK);
    fixture.assert_clean();
}
