//! LOCAL TEST ONLY: real Codex vision, deterministic Russian STT fixture.
//! Never exposed on a network interface; no production mock switch exists.
use axum::{Json, Router, extract::Multipart, routing::post};
use garageaid_backend::{CodexTransport, Config, app};
use std::time::Duration;

#[tokio::main]
async fn main() -> anyhow::Result<()> {
    let mock = Router::new().route("/transcribe", post(|mut fields: Multipart| async move {
        let mut audio = 0;
        while let Some(field) = fields.next_field().await.unwrap() {
            let name = field.name().unwrap_or_default().to_owned();
            let bytes = field.bytes().await.unwrap();
            if name == "file" { audio = bytes.len(); }
        }
        eprintln!("fixture: аудио {audio} байт");
        Json(serde_json::json!({"text":"Боб, смотри, что видно на изображении? Ответь по-русски."}))
    }));
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await?;
    let url = format!("http://{}/transcribe", listener.local_addr()?);
    tokio::spawn(async move {
        axum::serve(listener, mock).await.unwrap();
    });
    let config = Config {
        bind: "127.0.0.1:18788".into(),
        bearer_token: "garageaid-local-device-test-token-00000000".into(),
        openai_api_key: "fixture-only".into(),
        transcription_url: url,
        codex_bin: std::env::var("GARAGEAID_CODEX_BIN")
            .unwrap_or_else(|_| "codex".into())
            .into(),
        codex_model: std::env::var("GARAGEAID_CODEX_MODEL").ok(),
        codex_transport: CodexTransport::Exec,
        codex_cache_routing: garageaid_backend::CodexCacheRouting::Thread,
        codex_model_catalog: None,
        codex_prepare_thread: false,
        conversation_provider: garageaid_backend::ConversationProvider::Codex,
        live_voice_socket: None,
        codex_home: std::env::var_os("CODEX_HOME")
            .map(Into::into)
            .unwrap_or_else(|| {
                std::path::PathBuf::from(std::env::var_os("HOME").unwrap()).join(".codex")
            }),
        work_root: std::env::temp_dir().join("garageaid-device-test-requests"),
        diagnostics_root: None,
        diagnostics_data_root: None,
        transcription_timeout: Duration::from_secs(5),
        codex_timeout: Duration::from_secs(90),
        request_timeout: Duration::from_secs(120),
    };
    let server = tokio::net::TcpListener::bind(&config.bind).await?;
    eprintln!("LOCAL FIXTURE ONLY on 127.0.0.1:18788; transcription is simulated, Codex is real");
    axum::serve(server, app(config)?).await?;
    Ok(())
}
