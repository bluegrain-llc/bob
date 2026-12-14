//! Serialized persistent transport. Every model step gets a fresh ephemeral
//! thread; application-owned history remains the only conversational context.
//! Optional empty-template forks share cache routing, never conversational turns.
use super::*;
use base64::{Engine, prelude::BASE64_STANDARD};
use serde_json::{Value, json};
use tokio::io::{AsyncBufReadExt, AsyncReadExt, BufReader};
use tokio::process::{Child, ChildStdin, ChildStdout};

fn failed() -> ApiError {
    ApiError::new(
        StatusCode::BAD_GATEWAY,
        "agent_failed",
        "GarageAid could not answer. Check the Codex login and server settings",
    )
}
fn expired() -> ApiError {
    ApiError::new(
        StatusCode::GATEWAY_TIMEOUT,
        "agent_timeout",
        "GarageAid timed out. Repeat your question",
    )
}

const PREPARED_TTL: Duration = Duration::from_secs(30);

struct PreparedThread {
    id: String,
    model: String,
    created: tokio::time::Instant,
    _directory: tempfile::TempDir,
}

pub(super) struct Server {
    child: Child,
    input: ChildStdin,
    output: BufReader<ChildStdout>,
    sequence: u64,
    pending: std::collections::VecDeque<Value>,
    work_root: PathBuf,
    max_frame: usize,
    template: Option<PathBuf>,
    prepared: Option<PreparedThread>,
    // Dropped before the temporary mount sources: kill the whole process group
    // on failure/cancellation, including bwrap and its Codex child.
    _group: ProcessGroup,
    _directory: tempfile::TempDir,
}

impl Server {
    async fn start(config: &Config) -> Result<Self, ApiError> {
        let work_root = tokio::fs::canonicalize(&config.work_root)
            .await
            .map_err(|_| failed())?;
        let dir = tempfile::Builder::new()
            .prefix("runtime-")
            .tempdir_in(&work_root)
            .map_err(|_| failed())?;
        let home = tokio::fs::canonicalize(&config.codex_home)
            .await
            .map_err(|_| failed())?;
        // App-server has no --ignore-user-config flag. Mount the same auth-only
        // allowlist that exec preserves, without editing the user's config.
        // Fail closed if it cannot be read/parsed or hidden.
        let source = tokio::fs::read_to_string(home.join("config.toml"))
            .await
            .map_err(|_| failed())?;
        let config_table: toml::Table = toml::from_str(&source).map_err(|_| failed())?;
        let mut auth = toml::Table::new();
        for key in ["account_pool", "cli_auth_credentials_store"] {
            if let Some(value) = config_table.get(key) {
                auth.insert(key.into(), value.clone());
            }
        }
        if let Some(value) = config_table
            .get("features")
            .and_then(|v| v.get("secret_auth_storage"))
            .and_then(toml::Value::as_bool)
        {
            let mut features = toml::Table::new();
            features.insert("secret_auth_storage".into(), value.into());
            auth.insert("features".into(), features.into());
        }
        let filtered = dir.path().join("auth-routing.toml");
        tokio::fs::write(&filtered, toml::to_string(&auth).map_err(|_| failed())?)
            .await
            .map_err(|_| failed())?;
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            tokio::fs::set_permissions(&filtered, std::fs::Permissions::from_mode(0o600))
                .await
                .map_err(|_| failed())?;
        }
        let empty = dir.path().join("empty");
        tokio::fs::create_dir(&empty).await.map_err(|_| failed())?;
        let blank = dir.path().join("blank");
        tokio::fs::write(&blank, "").await.map_err(|_| failed())?;
        let catalog = if let Some(source) = &config.codex_model_catalog {
            let mut bytes = Vec::new();
            tokio::fs::File::open(source)
                .await
                .map_err(|_| failed())?
                .take(512 * 1024 + 1)
                .read_to_end(&mut bytes)
                .await
                .map_err(|_| failed())?;
            if bytes.len() > 512 * 1024 {
                return Err(failed());
            }
            let value: Value = serde_json::from_slice(&bytes).map_err(|_| failed())?;
            if value["models"]
                .as_array()
                .is_none_or(|models| models.is_empty())
            {
                return Err(failed());
            }
            // Snapshot deployment-owned metadata, never a path supplied by AI.
            // A runtime uses one immutable catalog even if the host file changes.
            let path = dir.path().join("model-catalog.json");
            tokio::fs::write(&path, &bytes)
                .await
                .map_err(|_| failed())?;
            #[cfg(unix)]
            {
                use std::os::unix::fs::PermissionsExt;
                tokio::fs::set_permissions(&path, std::fs::Permissions::from_mode(0o600))
                    .await
                    .map_err(|_| failed())?;
            }
            Some(path)
        } else {
            None
        };
        let template = if config.codex_cache_routing == CodexCacheRouting::Template {
            let id = Uuid::new_v4();
            let timestamp = chrono::DateTime::<chrono::Utc>::from_timestamp(store::now(), 0)
                .ok_or_else(failed)?
                .to_rfc3339_opts(chrono::SecondsFormat::Secs, true);
            // Codex 0.171.0's path-based ephemeral fork uses this metadata ID
            // for cache routing. There are no user messages, images or results
            // in this file, and a child never becomes another child's source.
            let name_time = timestamp.replace(':', "-");
            let path = dir.path().join(format!(
                "rollout-{}-{id}.jsonl",
                name_time.trim_end_matches('Z')
            ));
            let metadata = json!({"timestamp":timestamp,"type":"session_meta","payload":{
                "id":id,"session_id":id,"timestamp":timestamp,"cwd":dir.path(),
                "originator":"garageaid_backend","cli_version":"0.171.0","source":"cli",
                "model_provider":"openai","history_mode":"legacy",
                "base_instructions":{"text":include_str!("garageaid_instructions.txt")}
            }});
            tokio::fs::write(&path, format!("{metadata}\n"))
                .await
                .map_err(|_| failed())?;
            #[cfg(unix)]
            {
                use std::os::unix::fs::PermissionsExt;
                tokio::fs::set_permissions(&path, std::fs::Permissions::from_mode(0o600))
                    .await
                    .map_err(|_| failed())?;
            }
            Some(path)
        } else {
            None
        };
        let mut command = Command::new("bwrap");
        command
            .args([
                "--die-with-parent",
                "--ro-bind",
                "/",
                "/",
                "--proc",
                "/proc",
                "--dev",
                "/dev",
            ])
            // Normal credential refresh and CLI runtime bookkeeping still work.
            .arg("--bind")
            .arg(&home)
            .arg(&home)
            .arg("--bind")
            .arg(&work_root)
            .arg(&work_root)
            .arg("--ro-bind")
            .arg(&filtered)
            .arg(home.join("config.toml"));
        for name in ["rules", "skills"] {
            let target = home.join(name);
            if target.exists() {
                command.arg("--ro-bind").arg(&empty).arg(target);
            }
        }
        for name in ["AGENTS.md", "AGENTS.override.md"] {
            let target = home.join(name);
            if target.exists() {
                command.arg("--ro-bind").arg(&blank).arg(target);
            }
        }
        if let Some(path) = &template {
            // Codex and any native tool cannot turn the template into a
            // conversation store, even though runtime bookkeeping is writable.
            command.arg("--ro-bind").arg(path).arg(path);
        }
        if let Some(path) = &catalog {
            command.arg("--ro-bind").arg(path).arg(path);
        }
        command
            .arg("--")
            .arg(&config.codex_bin)
            .args(["app-server", "--strict-config", "--listen", "stdio://"])
            .args([
                "-c",
                "approval_policy=\"never\"",
                "-c",
                "sandbox_mode=\"read-only\"",
                "-c",
                "project_doc_max_bytes=0",
                "-c",
                "thread_unload_delay_secs=0",
            ]);
        for setting in include_str!("codex_profile.txt").lines() {
            command.args(["-c", setting]);
        }
        if let Some(path) = &catalog {
            command.args(["-c", &format!("model_catalog_json={}", json!(path))]);
            for setting in [
                "agents.enabled=false",
                "features.multi_agent_v2=false",
                "features.goals=false",
                "skills.include_instructions=false",
                "tools.experimental_request_user_input.enabled=false",
                "include_collaboration_mode_instructions=false",
            ] {
                command.args(["-c", setting]);
            }
        }
        command
            .current_dir(dir.path())
            .stdin(Stdio::piped())
            .stdout(Stdio::piped())
            .stderr(Stdio::null())
            .env_remove("OPENAI_API_KEY")
            .env_remove("GARAGEAID_BEARER_TOKEN")
            .env_remove("BOB_BEARER_TOKEN")
            .env_remove("GEMINI_API_KEY")
            .env_remove("ANTHROPIC_API_KEY")
            .env_remove("DEEPSEEK_API_KEY")
            .kill_on_drop(true)
            .process_group(0);
        let mut child = command.spawn().map_err(|_| failed())?;
        let group = ProcessGroup(child.id().ok_or_else(failed)? as i32);
        let input = child.stdin.take().ok_or_else(failed)?;
        let output = BufReader::new(child.stdout.take().ok_or_else(failed)?);
        let mut server = Self {
            child,
            input,
            output,
            sequence: 0,
            pending: std::collections::VecDeque::new(),
            work_root,
            max_frame: 128 * 1024,
            template,
            prepared: None,
            _group: group,
            _directory: dir,
        };
        server.call("initialize", json!({"clientInfo":{"name":"garageaid_backend","version":env!("CARGO_PKG_VERSION")},"capabilities":{"experimentalApi":true}})).await?;
        server
            .send(json!({"method":"initialized","params":{}}))
            .await?;
        Ok(server)
    }

    async fn send(&mut self, message: Value) -> Result<(), ApiError> {
        let mut bytes = serde_json::to_vec(&message).map_err(|_| failed())?;
        bytes.push(b'\n');
        self.input.write_all(&bytes).await.map_err(|_| failed())?;
        self.input.flush().await.map_err(|_| failed())
    }

    async fn receive_wire(&mut self) -> Result<Value, ApiError> {
        let mut line = Vec::new();
        loop {
            let available = self.output.fill_buf().await.map_err(|_| failed())?;
            if available.is_empty() {
                return Err(failed());
            }
            let count = available
                .iter()
                .position(|b| *b == b'\n')
                .map_or(available.len(), |n| n + 1);
            if line.len() + count > self.max_frame {
                return Err(failed());
            }
            let complete = available[count - 1] == b'\n';
            line.extend_from_slice(&available[..count]);
            self.output.consume(count);
            if complete {
                break;
            }
        }
        let frame: Value = serde_json::from_slice(&line).map_err(|_| failed())?;
        if !frame.is_object() {
            return Err(failed());
        }
        // No native tool is delegated to Codex. Rust alone executes GarageAid tools
        // after validating the completed structured answer.
        if frame.get("id").is_some() && frame.get("method").is_some() {
            return Err(failed());
        }
        if frame["method"] == "error" {
            return Err(failed());
        }
        Ok(frame)
    }

    async fn call(&mut self, method: &str, params: Value) -> Result<Value, ApiError> {
        self.sequence += 1;
        let id = self.sequence;
        self.send(json!({"id":id,"method":method,"params":params}))
            .await?;
        loop {
            let frame = self.receive_wire().await?;
            if frame["id"].as_u64() == Some(id) {
                return frame.get("result").cloned().ok_or_else(failed);
            }
            if matches!(
                frame["method"].as_str(),
                Some("item/completed" | "turn/completed" | "error")
            ) {
                if self.pending.len() >= 64 {
                    return Err(failed());
                }
                self.pending.push_back(frame);
            }
        }
    }

    async fn create_thread(&mut self, config: &Config) -> Result<PreparedThread, ApiError> {
        let directory = tempfile::Builder::new()
            .prefix("request-")
            .tempdir_in(&self.work_root)
            .map_err(|_| failed())?;
        let mut params = json!({
            "model":config.codex_model.as_deref().unwrap_or("gpt-6.1-terra"),
            "ephemeral":true,"cwd":directory.path(),"sandbox":"read-only","approvalPolicy":"never",
            "baseInstructions":include_str!("garageaid_instructions.txt"),"developerInstructions":"",
            "serviceTier":"fast","config":{"project_doc_max_bytes":0}
        });
        let method = if config.codex_cache_routing == CodexCacheRouting::Template {
            params["threadId"] = json!("");
            params["path"] = json!(self.template.as_ref().ok_or_else(failed)?);
            params["excludeTurns"] = json!(true);
            "thread/fork"
        } else {
            "thread/start"
        };
        let thread = self.call(method, params).await?;
        if thread["thread"]["ephemeral"].as_bool() != Some(true) {
            return Err(failed());
        }
        let thread_id = thread["thread"]["id"]
            .as_str()
            .filter(|id| !id.is_empty())
            .ok_or_else(failed)?;
        Ok(PreparedThread {
            id: thread_id.to_owned(),
            model: config
                .codex_model
                .as_deref()
                .unwrap_or("gpt-6.1-terra")
                .to_owned(),
            created: tokio::time::Instant::now(),
            _directory: directory,
        })
    }

    async fn retire_prepared(&mut self) -> Result<(), ApiError> {
        if let Some(thread) = self.prepared.take() {
            timeout(
                Duration::from_millis(250),
                self.call("thread/unsubscribe", json!({"threadId":thread.id})),
            )
            .await
            .map_err(|_| failed())??;
        }
        Ok(())
    }

    async fn answer(
        &mut self,
        config: &Config,
        prompt: &str,
        images: &[Vec<u8>],
    ) -> Result<(String, String), ApiError> {
        // User-message notifications may echo the complete inline image input.
        // Bound them by this request's size; ordinary text still has a small
        // frame budget, and accepted model answers retain the 16 KB limit.
        self.max_frame = (128 * 1024
            + prompt.len() * 2
            + images
                .iter()
                .map(|image| image.len().div_ceil(3) * 4)
                .sum::<usize>())
        .min(MAX_BODY + 2 * 1024 * 1024);
        let model = config.codex_model.as_deref().unwrap_or("gpt-6.1-terra");
        if self.prepared.as_ref().is_some_and(|thread| {
            !config.codex_prepare_thread
                || thread.model != model
                || thread.created.elapsed() >= PREPARED_TTL
        }) {
            self.retire_prepared().await?;
        }
        let thread = match self.prepared.take() {
            Some(thread) => thread,
            None => self.create_thread(config).await?,
        };
        let thread_id = thread.id.as_str();
        let mut input = vec![json!({"type":"text","text":prompt,"text_elements":[]})];
        for image in images {
            input.push(json!({"type":"image","url":format!("data:image/jpeg;base64,{}",BASE64_STANDARD.encode(image))}));
        }
        let turn = self.call("turn/start", json!({"threadId":thread_id,"input":input,"effort":"none","serviceTier":"fast","outputSchema":model_output::schema_for_prompt(prompt)?})).await?;
        let turn_id = turn["turn"]["id"].as_str().ok_or_else(failed)?;
        let mut answer = None;
        loop {
            let frame = match self.pending.pop_front() {
                Some(frame) => frame,
                None => self.receive_wire().await?,
            };
            let params = &frame["params"];
            if params["threadId"].as_str() != Some(thread_id)
                || params["turnId"].as_str().is_some_and(|id| id != turn_id)
            {
                continue;
            }
            match frame["method"].as_str() {
                Some("item/completed") if params["item"]["type"] == "agentMessage" => {
                    let text = params["item"]["text"].as_str().ok_or_else(failed)?;
                    if text.is_empty() || text.len() > 16_000 {
                        return Err(failed());
                    }
                    answer = Some(text.to_owned());
                }
                Some("turn/completed") if params["turn"]["id"].as_str() == Some(turn_id) => {
                    if params["turn"]["status"] != "completed" {
                        return Err(failed());
                    }
                    break;
                }
                Some("error") => return Err(failed()),
                _ => {}
            }
        }
        let answer = answer.ok_or_else(failed)?;
        Ok((answer, thread_id.to_owned()))
    }
}

pub(super) async fn run(
    state: &AppState,
    config: &Config,
    prompt: &str,
    images: &[Vec<u8>],
) -> Result<String, ApiError> {
    timeout(config.codex_timeout, async {
        let mut slot = state.codex_server.lock().await;
        // Taking ownership ensures timeout or future cancellation drops and kills
        // this runtime, rather than caching a stream with an unfinished answer.
        let mut server = match slot.take() {
            Some(mut server) => {
                if server.child.try_wait().map_err(|_| failed())?.is_none() {
                    server
                } else {
                    drop(server);
                    Server::start(config).await?
                }
            }
            None => Server::start(config).await?,
        };
        let (answer, thread_id) = server.answer(config, prompt, images).await?;
        // Failed housekeeping must not discard an already completed answer.
        // Retire the runtime instead; never cache a partially read RPC stream.
        if matches!(
            timeout(
                Duration::from_millis(250),
                server.call("thread/unsubscribe", json!({"threadId":thread_id}))
            )
            .await,
            Ok(Ok(_))
        ) {
            *slot = Some(server);
        }
        drop(slot);
        if config.codex_prepare_thread {
            warm_for(state, config.clone());
        }
        Ok(answer)
    })
    .await
    .map_err(|_| expired())?
}

pub(super) fn warm(state: &AppState) {
    warm_for(state, state.config.clone());
}

fn warm_for(state: &AppState, config: Config) {
    if config.codex_transport != CodexTransport::AppServer
        || !matches!(config.conversation_provider, ConversationProvider::Codex)
    {
        return;
    }
    let Ok(runtime) = tokio::runtime::Handle::try_current() else {
        return;
    };
    let state = state.clone();
    runtime.spawn(async move {
        let prepared_id =
            {
                let Ok(mut slot) = state.codex_server.try_lock() else {
                    return;
                };
                if let Some(server) = slot.as_mut() {
                    let model = config.codex_model.as_deref().unwrap_or("gpt-6.1-terra");
                    if !config.codex_prepare_thread
                        || (server.prepared.as_ref().is_some_and(|p| {
                            p.model == model && p.created.elapsed() < PREPARED_TTL
                        }) && server.child.try_wait().is_ok_and(|status| status.is_none()))
                    {
                        return;
                    }
                }
                // Own the runtime during initialization/preparation. Cancellation,
                // timeout or protocol errors retire it rather than cache unread RPCs.
                let result = timeout(Duration::from_secs(5), async {
                    let mut server = match slot.take() {
                        Some(mut server) => {
                            if server.child.try_wait().map_err(|_| failed())?.is_none() {
                                server
                            } else {
                                drop(server);
                                Server::start(&config).await?
                            }
                        }
                        None => Server::start(&config).await?,
                    };
                    if config.codex_prepare_thread {
                        let model = config.codex_model.as_deref().unwrap_or("gpt-6.1-terra");
                        if server.prepared.as_ref().is_some_and(|p| {
                            p.model != model || p.created.elapsed() >= PREPARED_TTL
                        }) {
                            server.retire_prepared().await?;
                        }
                        if server.prepared.is_none() {
                            server.prepared = Some(server.create_thread(&config).await?);
                        }
                    }
                    Ok::<_, ApiError>(server)
                })
                .await;
                let Ok(Ok(server)) = result else {
                    return;
                };
                let id = server.prepared.as_ref().map(|p| p.id.clone());
                *slot = Some(server);
                id
            };
        let Some(id) = prepared_id else {
            return;
        };
        // Expire unused empty threads too. This task owns no user input and
        // cannot generate/replay a model turn or execute an application action.
        tokio::time::sleep(PREPARED_TTL).await;
        let mut slot = state.codex_server.lock().await;
        if !slot.as_ref().is_some_and(|s| {
            s.prepared
                .as_ref()
                .is_some_and(|p| p.id == id && p.created.elapsed() >= PREPARED_TTL)
        }) {
            return;
        }
        let mut server = slot.take().unwrap();
        if server.retire_prepared().await.is_ok() {
            *slot = Some(server);
        }
    });
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::os::unix::fs::PermissionsExt;

    struct Fixture {
        _root: tempfile::TempDir,
        state: AppState,
    }
    impl Fixture {
        fn new() -> Self {
            let root = tempfile::tempdir().unwrap();
            let home = root.path().join("codex-home");
            let work = root.path().join("work");
            std::fs::create_dir_all(&home).unwrap();
            std::fs::create_dir_all(&work).unwrap();
            std::fs::write(home.join("config.toml"), "model='USER_CONFIG_MUST_BE_HIDDEN'\ncli_auth_credentials_store='file'\n[account_pool]\nstrategy='fixture-auth'\n").unwrap();
            for folder in ["rules", "skills"] {
                std::fs::create_dir(home.join(folder)).unwrap();
                std::fs::write(home.join(folder).join("canary"), "DO_NOT_LOAD").unwrap();
            }
            std::fs::write(home.join("AGENTS.md"), "USER_INSTRUCTIONS_MUST_BE_HIDDEN").unwrap();
            let bin = root.path().join("fake-codex");
            let script = include_str!("../tests/fixtures/codex-server.py")
                .replace("__HOME__", &json!(home).to_string())
                .replace("__WORK__", &json!(work).to_string());
            std::fs::write(&bin, script).unwrap();
            std::fs::set_permissions(&bin, std::fs::Permissions::from_mode(0o700)).unwrap();
            let config = Config {
                bind: "127.0.0.1:0".into(),
                bearer_token: "fixture-only-token-00000000000000000".into(),
                openai_api_key: String::new(),
                transcription_url: "http://127.0.0.1/unused".into(),
                codex_bin: bin,
                codex_model: None,
                codex_home: home,
                codex_transport: CodexTransport::AppServer,
                codex_cache_routing: CodexCacheRouting::Thread,
                codex_model_catalog: None,
                codex_prepare_thread: false,
                conversation_provider: ConversationProvider::Codex,
                live_voice_socket: None,
                work_root: work,
                diagnostics_root: None,
                diagnostics_data_root: None,
                transcription_timeout: Duration::from_secs(1),
                codex_timeout: Duration::from_secs(2),
                request_timeout: Duration::from_secs(5),
            };
            let state = AppState {
                store: Arc::new(
                    store::Store::open(&root.path().join("fixture.sqlite3"), &[0; 32]).unwrap(),
                ),
                config,
                live_metrics: voice_metrics::VoiceMetrics::new("backend").unwrap(),
                live_preparations: live_voice::Preparations::default(),
                client: reqwest::Client::new(),
                busy: Arc::new(Semaphore::new(1)),
                codex_server: Arc::default(),
                mutation: Arc::default(),
                active: Arc::default(),
                captures: Arc::default(),
                turn_events: Arc::default(),
            };
            Self { _root: root, state }
        }
        async fn answer(&self, mode: &str) -> Result<String, ApiError> {
            run(
                &self.state,
                &self.state.config,
                &json!({"fixture_mode":mode,"expected_images":0}).to_string(),
                &[],
            )
            .await
        }
        fn pids(&self) -> Vec<i32> {
            std::fs::read_to_string(self.state.config.work_root.join("pids"))
                .unwrap_or_default()
                .lines()
                .map(|s| s.parse().unwrap())
                .collect()
        }
    }
    async fn wait_for(mut condition: impl FnMut() -> bool) {
        timeout(Duration::from_secs(4), async {
            while !condition() {
                tokio::time::sleep(Duration::from_millis(10)).await;
            }
        })
        .await
        .unwrap();
    }
    fn running(pid: i32) -> bool {
        std::fs::read_to_string(format!("/proc/{pid}/stat"))
            .ok()
            .is_some_and(|s| {
                s.rsplit_once(") ")
                    .is_some_and(|(_, tail)| !tail.starts_with('Z'))
            })
    }
    #[tokio::test]
    async fn reuse_mount_isolation_images_and_early_notifications() {
        let f = Fixture::new();
        assert!(f.answer("normal").await.unwrap().contains("Four"));
        let prompt = json!({"fixture_mode":"early","expected_images":1}).to_string();
        let mut config = f.state.config.clone();
        config.codex_model = Some("fixture-override".into());
        assert!(
            run(&f.state, &config, &prompt, &[b"fixture-jpeg".to_vec()])
                .await
                .unwrap()
                .contains("Four")
        );
        assert!(f.answer("normal").await.unwrap().contains("Four"));
        assert_eq!(1, f.pids().len());
        let log = std::fs::read_to_string(f.state.config.work_root.join("threads")).unwrap();
        let ids: Vec<_> = log.lines().collect();
        assert_eq!(ids.len(), 3);
        assert_eq!(
            ids.iter().collect::<std::collections::HashSet<_>>().len(),
            3
        );
        assert!(
            std::fs::read_to_string(f.state.config.codex_home.join("config.toml"))
                .unwrap()
                .contains("USER_CONFIG_MUST_BE_HIDDEN")
        );
        assert!(f.state.config.codex_home.join("rules/canary").exists());
        assert!(f.state.config.codex_home.join("skills/canary").exists());
    }
    #[tokio::test]
    async fn future_cancellation_kills_runtime_and_descendants_before_retry() {
        let f = Fixture::new();
        let state = f.state.clone();
        let task = tokio::spawn(async move {
            run(
                &state,
                &state.config,
                &json!({"fixture_mode":"hang","expected_images":0}).to_string(),
                &[],
            )
            .await
        });
        let marker = f.state.config.work_root.join("descendant");
        wait_for(|| marker.exists()).await;
        let descendant: i32 = std::fs::read_to_string(marker).unwrap().parse().unwrap();
        let pid = f.pids()[0];
        task.abort();
        let _ = task.await;
        wait_for(|| !running(pid) && !running(descendant)).await;
        assert!(f.state.codex_server.lock().await.is_none());
        assert!(f.answer("normal").await.is_ok());
        assert_eq!(2, f.pids().len());
    }
    #[tokio::test]
    async fn timeout_rejects_late_response_and_restarts_cleanly() {
        let f = Fixture::new();
        let answer = f.answer("hang");
        tokio::pin!(answer);
        let marker = f.state.config.work_root.join("descendant");
        // Complete real subprocess startup before advancing the request clock.
        tokio::select! {
            result = &mut answer => panic!("Hanging request completed before clock advancement: {result:?}"),
            () = wait_for(|| marker.exists()) => {}
        }
        let descendant = std::fs::read_to_string(marker).unwrap().parse().unwrap();
        tokio::time::pause();
        // Poll once without letting Tokio auto-advance an idle paused runtime.
        assert!(futures_util::FutureExt::now_or_never(answer.as_mut()).is_none());
        tokio::time::advance(f.state.config.codex_timeout).await;
        let e = answer.await.unwrap_err();
        tokio::time::resume();
        assert_eq!(e.code, "agent_timeout");
        let pid = f.pids()[0];
        wait_for(|| !running(pid) && !running(descendant)).await;
        assert!(f.state.codex_server.lock().await.is_none());
        assert!(f.answer("normal").await.is_ok());
        assert_eq!(2, f.pids().len());
    }
    #[tokio::test]
    async fn protocol_errors_discard_runtime_without_retrying_model_work() {
        let f = Fixture::new();
        for mode in [
            "native",
            "invalid",
            "error_event",
            "failed",
            "oversized",
            "oversized_frame",
        ] {
            let before = f.pids().len();
            assert_eq!(
                f.answer(mode).await.unwrap_err().code,
                "agent_failed",
                "{mode}"
            );
            assert!(f.state.codex_server.lock().await.is_none());
            assert_eq!(before + 1, f.pids().len());
        }
        assert!(f.answer("normal").await.is_ok());
    }
    #[tokio::test]
    async fn wake_warming_has_no_model_turn_and_reuses_initialized_runtime() {
        let f = Fixture::new();
        warm(&f.state);
        timeout(Duration::from_secs(3), async {
            loop {
                if f.state.codex_server.lock().await.is_some() {
                    break;
                }
                tokio::time::sleep(Duration::from_millis(10)).await;
            }
        })
        .await
        .unwrap();
        assert!(!f.state.config.work_root.join("threads").exists());
        assert!(f.answer("normal").await.is_ok());
        assert_eq!(1, f.pids().len());
        {
            let mut slot = f.state.codex_server.lock().await;
            let server = slot.as_mut().unwrap();
            server.child.start_kill().unwrap();
            server.child.wait().await.unwrap();
        }
        assert!(f.answer("normal").await.is_ok());
        assert_eq!(2, f.pids().len());
    }
    async fn prepared(f: &Fixture) -> String {
        timeout(Duration::from_secs(4), async {
            loop {
                if let Some(id) = f
                    .state
                    .codex_server
                    .lock()
                    .await
                    .as_ref()
                    .and_then(|s| s.prepared.as_ref())
                    .map(|p| p.id.clone())
                {
                    return id;
                }
                tokio::time::sleep(Duration::from_millis(10)).await;
            }
        })
        .await
        .unwrap()
    }

    #[tokio::test]
    async fn prepared_thread_is_empty_single_use_and_replenished_without_history() {
        let mut f = Fixture::new();
        f.state.config.codex_prepare_thread = true;
        f.state.config.codex_cache_routing = CodexCacheRouting::Template;
        warm(&f.state);
        let first = prepared(&f).await;
        assert!(!f.state.config.work_root.join("turns").exists());
        warm(&f.state);
        tokio::time::sleep(Duration::from_millis(30)).await;
        assert_eq!(first, prepared(&f).await);
        assert_eq!(
            std::fs::read_to_string(f.state.config.work_root.join("threads"))
                .unwrap()
                .lines()
                .count(),
            1
        );
        assert!(f.answer("normal").await.is_ok());
        let next = prepared(&f).await;
        assert_ne!(first, next);
        assert_eq!(
            std::fs::read_to_string(f.state.config.work_root.join("turns"))
                .unwrap()
                .trim(),
            first
        );
        assert!(
            std::fs::read_to_string(f.state.config.work_root.join("unsubscribed"))
                .unwrap()
                .lines()
                .any(|id| id == first)
        );
        assert!(f.answer("early").await.is_ok());
        prepared(&f).await;
        let turns = std::fs::read_to_string(f.state.config.work_root.join("turns")).unwrap();
        assert_eq!(turns.lines().collect::<Vec<_>>(), [first, next]);
        let details: Vec<Value> =
            std::fs::read_to_string(f.state.config.work_root.join("thread-details"))
                .unwrap()
                .lines()
                .map(|s| serde_json::from_str(s).unwrap())
                .collect();
        assert_eq!(details.len(), 3);
        assert_eq!(
            details
                .iter()
                .map(|p| p["cwd"].as_str().unwrap())
                .collect::<std::collections::HashSet<_>>()
                .len(),
            3
        );
    }

    #[tokio::test]
    async fn expired_or_mismatched_preparation_never_receives_user_input() {
        let mut f = Fixture::new();
        f.state.config.codex_prepare_thread = true;
        warm(&f.state);
        let first = prepared(&f).await;
        let mut config = f.state.config.clone();
        config.codex_model = Some("fixture-override".into());
        assert!(
            run(
                &f.state,
                &config,
                &json!({"fixture_mode":"normal","expected_images":0}).to_string(),
                &[]
            )
            .await
            .is_ok()
        );
        let second = prepared(&f).await;
        {
            let mut slot = f.state.codex_server.lock().await;
            slot.as_mut().unwrap().prepared.as_mut().unwrap().created -= PREPARED_TTL;
        }
        assert!(
            run(
                &f.state,
                &config,
                &json!({"fixture_mode":"normal","expected_images":0}).to_string(),
                &[]
            )
            .await
            .is_ok()
        );
        prepared(&f).await;
        let turns = std::fs::read_to_string(f.state.config.work_root.join("turns")).unwrap();
        assert!(turns.lines().all(|id| id != first && id != second));
        let retired =
            std::fs::read_to_string(f.state.config.work_root.join("unsubscribed")).unwrap();
        assert!(retired.lines().any(|id| id == first));
        assert!(retired.lines().any(|id| id == second));
    }

    #[tokio::test]
    async fn failed_preparation_cleanup_retires_runtime_before_user_input() {
        let mut f = Fixture::new();
        f.state.config.codex_prepare_thread = true;
        warm(&f.state);
        prepared(&f).await;
        std::fs::write(f.state.config.work_root.join("fail-unsubscribe"), "fixture").unwrap();
        let mut config = f.state.config.clone();
        config.codex_model = Some("fixture-override".into());
        assert!(
            run(&f.state, &config, "must not be sent", &[])
                .await
                .is_err()
        );
        assert!(!f.state.config.work_root.join("turns").exists());
        assert!(f.state.codex_server.lock().await.is_none());
        std::fs::remove_file(f.state.config.work_root.join("fail-unsubscribe")).unwrap();
        assert!(f.answer("normal").await.is_ok());
        assert_eq!(f.pids().len(), 2);
    }

    #[tokio::test]
    async fn cancelled_prepared_turn_kills_runtime_and_descendants() {
        let mut f = Fixture::new();
        f.state.config.codex_prepare_thread = true;
        warm(&f.state);
        prepared(&f).await;
        let state = f.state.clone();
        let task = tokio::spawn(async move {
            run(
                &state,
                &state.config,
                &json!({"fixture_mode":"hang","expected_images":0}).to_string(),
                &[],
            )
            .await
        });
        let marker = f.state.config.work_root.join("descendant");
        wait_for(|| marker.exists()).await;
        let descendant = std::fs::read_to_string(marker).unwrap().parse().unwrap();
        let pid = f.pids()[0];
        task.abort();
        let _ = task.await;
        wait_for(|| !running(pid) && !running(descendant)).await;
        assert!(f.state.codex_server.lock().await.is_none());
        assert!(f.answer("normal").await.is_ok());
    }

    #[tokio::test]
    async fn unused_preparation_expires_without_a_model_turn_or_replenishment() {
        let mut f = Fixture::new();
        f.state.config.codex_prepare_thread = true;
        warm(&f.state);
        let id = prepared(&f).await;
        // Start the real subprocess before pausing time. Advance only the TTL;
        // resume before waiting on its unsubscribe response and later requests.
        tokio::time::pause();
        tokio::time::advance(PREPARED_TTL - Duration::from_secs(1)).await;
        assert_eq!(
            f.state
                .codex_server
                .lock()
                .await
                .as_ref()
                .unwrap()
                .prepared
                .as_ref()
                .unwrap()
                .id,
            id
        );
        assert!(!f.state.config.work_root.join("unsubscribed").exists());
        tokio::time::advance(Duration::from_secs(1)).await;
        tokio::time::resume();
        timeout(Duration::from_secs(3), async {
            loop {
                let empty = f
                    .state
                    .codex_server
                    .lock()
                    .await
                    .as_ref()
                    .is_some_and(|s| s.prepared.is_none());
                if empty {
                    break;
                }
                tokio::time::sleep(Duration::from_millis(20)).await;
            }
        })
        .await
        .unwrap();
        assert!(!f.state.config.work_root.join("turns").exists());
        assert_eq!(
            std::fs::read_to_string(f.state.config.work_root.join("threads"))
                .unwrap()
                .lines()
                .count(),
            1
        );
        assert_eq!(
            std::fs::read_to_string(f.state.config.work_root.join("unsubscribed"))
                .unwrap()
                .trim(),
            id
        );
        assert!(f.answer("normal").await.is_ok());
    }

    #[tokio::test]
    async fn cancelled_preparation_kills_runtime_without_sending_user_input() {
        let mut f = Fixture::new();
        f.state.config.codex_prepare_thread = true;
        std::fs::write(f.state.config.work_root.join("hang-prepare"), "fixture").unwrap();
        let state = f.state.clone();
        let task = tokio::spawn(async move {
            let mut server = Server::start(&state.config).await.unwrap();
            server.prepared = Some(server.create_thread(&state.config).await.unwrap());
        });
        let marker = f.state.config.work_root.join("prepare-descendant");
        wait_for(|| marker.exists()).await;
        let descendant = std::fs::read_to_string(marker).unwrap().parse().unwrap();
        let pid = f.pids()[0];
        task.abort();
        let _ = task.await;
        wait_for(|| !running(pid) && !running(descendant)).await;
        assert!(!f.state.config.work_root.join("turns").exists());
    }

    #[tokio::test]
    async fn unreadable_user_configuration_never_launches_unisolated_runtime() {
        let f = Fixture::new();
        std::fs::remove_file(f.state.config.codex_home.join("config.toml")).unwrap();
        assert_eq!(f.answer("normal").await.unwrap_err().code, "agent_failed");
        assert!(f.pids().is_empty());
    }
    #[tokio::test]
    async fn failed_housekeeping_preserves_completed_answer_and_retires_runtime() {
        let f = Fixture::new();
        assert!(f.answer("cleanup_error").await.unwrap().contains("Four"));
        assert!(f.state.codex_server.lock().await.is_none());
        assert!(f.answer("normal").await.is_ok());
        assert_eq!(2, f.pids().len());
    }
    #[tokio::test]
    async fn large_image_echo_is_allowed_without_relaxing_model_answer_limit() {
        let f = Fixture::new();
        let image = vec![7; 300_000];
        let payload =
            |mode| json!({"fixture_mode":mode,"expected_images":1,"large_image":true}).to_string();
        assert!(
            run(
                &f.state,
                &f.state.config,
                &payload("echo"),
                std::slice::from_ref(&image)
            )
            .await
            .unwrap()
            .contains("Four")
        );
        assert_eq!(
            run(&f.state, &f.state.config, &payload("oversized"), &[image])
                .await
                .unwrap_err()
                .code,
            "agent_failed"
        );
        assert!(f.state.codex_server.lock().await.is_none());
    }

    #[tokio::test]
    async fn template_warming_has_no_turn_and_forks_only_immutable_empty_metadata() {
        let mut f = Fixture::new();
        f.state.config.codex_cache_routing = CodexCacheRouting::Template;
        warm(&f.state);
        timeout(Duration::from_secs(3), async {
            while f.state.codex_server.lock().await.is_none() {
                tokio::time::sleep(Duration::from_millis(10)).await;
            }
        })
        .await
        .unwrap();
        assert!(!f.state.config.work_root.join("templates").exists());
        assert!(!f.state.config.work_root.join("threads").exists());
        let first =
            json!({"fixture_mode":"normal","expected_images":0,"question":"FIRST_DIALOG_CANARY"});
        assert!(
            run(&f.state, &f.state.config, &first.to_string(), &[])
                .await
                .is_ok()
        );
        let mut config = f.state.config.clone();
        config.codex_model = Some("fixture-override".into());
        let second =
            json!({"fixture_mode":"early","expected_images":1,"question":"OTHER_DIALOG_CANARY"});
        assert!(
            run(
                &f.state,
                &config,
                &second.to_string(),
                &[b"fixture-jpeg".to_vec()]
            )
            .await
            .is_ok()
        );
        assert!(f.answer("normal").await.is_ok());
        assert_eq!(f.pids().len(), 1);
        let entries = std::fs::read_to_string(f.state.config.work_root.join("templates")).unwrap();
        let templates: Vec<Value> = entries
            .lines()
            .map(|line| serde_json::from_str(line).unwrap())
            .collect();
        assert_eq!(templates.len(), 3);
        assert!(templates.iter().all(|v| v == &templates[0]));
        let content = std::fs::read_to_string(templates[0]["path"].as_str().unwrap()).unwrap();
        assert!(!content.contains("DIALOG_CANARY"));
        let threads = std::fs::read_to_string(f.state.config.work_root.join("threads")).unwrap();
        assert_eq!(
            threads
                .lines()
                .collect::<std::collections::HashSet<_>>()
                .len(),
            3
        );
    }

    #[tokio::test]
    async fn unsupported_template_fork_never_falls_back_to_a_model_turn() {
        let mut f = Fixture::new();
        f.state.config.codex_cache_routing = CodexCacheRouting::Template;
        let marker = f.state.config.work_root.join("fail-fork");
        std::fs::write(&marker, "fixture").unwrap();
        assert_eq!(f.answer("normal").await.unwrap_err().code, "agent_failed");
        assert_eq!(f.pids().len(), 1);
        assert!(!f.state.config.work_root.join("threads").exists());
        assert!(f.state.codex_server.lock().await.is_none());
        std::fs::remove_file(marker).unwrap();
        assert!(f.answer("normal").await.is_ok());
        assert_eq!(f.pids().len(), 2);
    }

    #[tokio::test]
    async fn non_ephemeral_fork_reply_is_rejected_before_sending_user_data() {
        let mut f = Fixture::new();
        f.state.config.codex_cache_routing = CodexCacheRouting::Template;
        std::fs::write(f.state.config.work_root.join("non-ephemeral"), "fixture").unwrap();
        assert_eq!(f.answer("normal").await.unwrap_err().code, "agent_failed");
        assert!(!f.state.config.work_root.join("turns").exists());
        assert!(f.state.codex_server.lock().await.is_none());
    }

    #[tokio::test]
    async fn cancelled_template_child_is_not_retained_by_the_next_runtime() {
        let mut f = Fixture::new();
        f.state.config.codex_cache_routing = CodexCacheRouting::Template;
        let state = f.state.clone();
        let task = tokio::spawn(async move {
            run(
                &state,
                &state.config,
                &json!({"fixture_mode":"hang","expected_images":0,"question":"CANCELLED_SECRET"})
                    .to_string(),
                &[],
            )
            .await
        });
        let marker = f.state.config.work_root.join("descendant");
        wait_for(|| marker.exists()).await;
        let descendant = std::fs::read_to_string(marker).unwrap().parse().unwrap();
        let pid = f.pids()[0];
        let log = f.state.config.work_root.join("templates");
        let first: Value = serde_json::from_str(
            std::fs::read_to_string(&log)
                .unwrap()
                .lines()
                .next()
                .unwrap(),
        )
        .unwrap();
        task.abort();
        let _ = task.await;
        wait_for(|| !running(pid) && !running(descendant)).await;
        assert!(!std::path::Path::new(first["path"].as_str().unwrap()).exists());
        assert!(f.answer("normal").await.is_ok());
        let entries = std::fs::read_to_string(log).unwrap();
        let last: Value = serde_json::from_str(entries.lines().last().unwrap()).unwrap();
        assert_ne!(first["id"], last["id"]);
        assert!(
            !std::fs::read_to_string(last["path"].as_str().unwrap())
                .unwrap()
                .contains("CANCELLED_SECRET")
        );
    }

    #[tokio::test]
    async fn custom_catalog_is_private_immutable_and_snapshotted_for_the_runtime() {
        let mut f = Fixture::new();
        let path = f._root.path().join("deployment-models.json");
        let original = include_str!("../garageaid-models.json");
        std::fs::write(&path, original).unwrap();
        f.state.config.codex_model_catalog = Some(path.clone());
        f.state.config.codex_cache_routing = CodexCacheRouting::Template;
        assert!(f.answer("normal").await.is_ok());
        let snapshot = std::fs::read_to_string(f.state.config.work_root.join("catalog")).unwrap();
        let snapshot = PathBuf::from(snapshot.trim());
        assert_eq!(std::fs::read_to_string(&snapshot).unwrap(), original);
        std::fs::write(&path, "changed deployment file").unwrap();
        assert!(f.answer("normal").await.is_ok());
        assert_eq!(f.pids().len(), 1);
        assert_eq!(std::fs::read_to_string(&snapshot).unwrap(), original);
        assert_eq!(
            std::fs::read_to_string(&path).unwrap(),
            "changed deployment file"
        );
        drop(f.state.codex_server.lock().await.take());
        assert!(!snapshot.exists());
    }

    #[tokio::test]
    async fn missing_invalid_empty_and_oversized_catalogs_never_launch_a_runtime() {
        let mut f = Fixture::new();
        let path = f._root.path().join("deployment-models.json");
        f.state.config.codex_model_catalog = Some(path.clone());
        assert!(f.answer("normal").await.is_err());
        for content in [
            "invalid-json".into(),
            r#"{"models":[]}"#.into(),
            " ".repeat(512 * 1024 + 1),
        ] {
            std::fs::write(&path, content).unwrap();
            assert!(f.answer("normal").await.is_err());
            assert!(f.state.codex_server.lock().await.is_none());
        }
        assert!(!f.state.config.work_root.join("pids").exists());
        std::fs::write(&path, include_str!("../garageaid-models.json")).unwrap();
        assert!(f.answer("normal").await.is_ok());
    }
}
