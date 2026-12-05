//! Existing Claude CLI login, with native tools/customizations disabled. Each
//! step is ephemeral and receives only Bob's bounded application-owned context.
use super::*;
use base64::{Engine, prelude::BASE64_STANDARD};
use serde_json::{Value, json};
use tokio::io::AsyncReadExt;

pub(super) const MODEL: &str = "claude-haiku-5-5";

fn failed() -> ApiError {
    ApiError::new(
        StatusCode::BAD_GATEWAY,
        "agent_failed",
        "Боб не смог ответить. Проверьте вход в Claude CLI и настройки сервера",
    )
}

pub(super) async fn run(
    config: &Config,
    binary: &std::path::Path,
    model: &str,
    prompt: &str,
    images: &[Vec<u8>],
) -> Result<String, ApiError> {
    if !model_output::valid_model(model, "claude-") {
        return Err(failed());
    }
    let directory = tempfile::Builder::new()
        .prefix("claude-")
        .tempdir_in(&config.work_root)
        .map_err(|_| failed())?;
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        tokio::fs::set_permissions(directory.path(), std::fs::Permissions::from_mode(0o700))
            .await
            .map_err(|_| failed())?;
    }
    let mut content = vec![json!({"type":"text","text":prompt})];
    for image in images {
        content.push(json!({"type":"image","source":{"type":"base64","media_type":"image/jpeg","data":BASE64_STANDARD.encode(image)}}));
    }
    let input =
        json!({"type":"user","message":{"role":"user","content":content}}).to_string() + "\n";
    let mut command = Command::new(binary);
    command
        .args([
            "--print",
            "--model",
            model,
            "--effort",
            "low",
            "--safe-mode",
            "--restricted",
            "--setting-sources",
            "",
            "--settings",
            "{\"disableAllHooks\":true,\"alwaysThinkingEnabled\":false}",
            "--tools",
            "",
            "--strict-mcp-config",
            "--mcp-config",
            "{\"mcpServers\":{}}",
            "--disable-slash-commands",
            "--no-chrome",
            "--no-session-persistence",
            "--system-prompt",
            include_str!("bob_instructions.txt"),
            "--json-schema",
            include_str!("answer_schema.json"),
            "--output-format",
            "stream-json",
            "--input-format",
            "stream-json",
            "--verbose",
        ])
        .current_dir(directory.path())
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .stderr(Stdio::null())
        .env_remove("OPENAI_API_KEY")
        .env_remove("BOB_BEARER_TOKEN")
        .env_remove("GEMINI_API_KEY")
        .env_remove("ANTHROPIC_API_KEY")
        .env_remove("DEEPSEEK_API_KEY")
        .env("MAX_THINKING_TOKENS", "0")
        .kill_on_drop(true)
        .process_group(0);
    let mut child = command.spawn().map_err(|_| failed())?;
    let _group = ProcessGroup(child.id().ok_or_else(failed)? as i32);
    let mut input_pipe = child.stdin.take().ok_or_else(failed)?;
    let output = child.stdout.take().ok_or_else(failed)?;
    let operation = async {
        // Read concurrently with writing so a large explicit attachment cannot
        // deadlock against a full stdout pipe during CLI initialization.
        let write = async {
            input_pipe
                .write_all(input.as_bytes())
                .await
                .map_err(|_| failed())?;
            input_pipe.shutdown().await.map_err(|_| failed())?;
            drop(input_pipe);
            Ok::<(), ApiError>(())
        };
        let read = async {
            let mut bytes = Vec::new();
            output
                .take(2 * 1024 * 1024 + 1)
                .read_to_end(&mut bytes)
                .await
                .map_err(|_| failed())?;
            if bytes.len() > 2 * 1024 * 1024 {
                return Err(failed());
            }
            Ok(bytes)
        };
        let (_, bytes) = tokio::try_join!(write, read)?;
        if !child.wait().await.map_err(|_| failed())?.success() {
            return Err(failed());
        }
        parse(&bytes)
    };
    timeout(config.codex_timeout, operation)
        .await
        .map_err(|_| {
            ApiError::new(
                StatusCode::GATEWAY_TIMEOUT,
                "agent_timeout",
                "Боб не успел ответить. Повторите вопрос",
            )
        })?
}

fn parse(bytes: &[u8]) -> Result<String, ApiError> {
    let text = std::str::from_utf8(bytes).map_err(|_| failed())?;
    let mut result = None;
    for line in text.lines().filter(|line| !line.trim().is_empty()) {
        let event: Value = serde_json::from_str(line).map_err(|_| failed())?;
        // No events may follow the terminal result. Never accept a partial
        // assistant message or a second result as an app action.
        if result.is_some() {
            return Err(failed());
        }
        if event["type"] == "result" {
            if event["is_error"] != false || event["subtype"] != "success" {
                return Err(failed());
            }
            let output = event
                .get("structured_output")
                .filter(|v| v.is_object())
                .ok_or_else(failed)?;
            result = Some(model_output::validate(&output.to_string()).map_err(|_| failed())?);
        }
    }
    result.ok_or_else(failed)
}
