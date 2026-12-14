//! Private protocol between the authenticated API and the Gemini Live worker.
use super::*;
use base64::{Engine, prelude::BASE64_STANDARD};
use futures_util::{SinkExt, StreamExt};
use serde_json::Value;
use std::{collections::HashMap, path::Path, sync::Mutex};
use tokio::{
    net::UnixStream,
    sync::{OwnedSemaphorePermit, mpsc},
    time::Instant as Deadline,
};
use tokio_tungstenite::{
    WebSocketStream,
    tungstenite::{Message, protocol::WebSocketConfig},
};

pub(super) const PROTOCOL: u32 = 1;
pub(super) const SERVICE_DEADLINE: Duration = Duration::from_secs(155);
pub(super) const PREPARATION_TTL: Duration = Duration::from_secs(25);
const IPC_TIMEOUT: Duration = Duration::from_secs(2);
const CLAIM_TIMEOUT: Duration = Duration::from_millis(250);
pub(super) type Socket = WebSocketStream<UnixStream>;

pub(super) fn socket_config() -> WebSocketConfig {
    // A validated step can include 12 encoded 6 MiB images plus its prompt,
    // including images from a separate device-action receipt.
    let max_step = 100 * 1024 * 1024;
    WebSocketConfig::default()
        .max_message_size(Some(max_step))
        .max_frame_size(Some(max_step))
}

#[derive(Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "snake_case")]
pub(super) enum Command {
    Start {
        request_id: Uuid,
        functions: Vec<Value>,
        #[serde(default)]
        prepare: bool,
    },
    Claim {
        request_id: Uuid,
    },
    Step {
        prompt: String,
        images: Vec<String>,
        wav: Option<String>,
    },
}

#[derive(Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "snake_case")]
pub(super) enum Reply {
    Hello { protocol: u32, model: String },
    Ready,
    Event { event: Value },
    Step { output: String, transcript: String },
    Failed,
}

pub(super) fn failed() -> ApiError {
    ApiError::new(
        StatusCode::BAD_GATEWAY,
        "gemini_live_failed",
        "The AI service is unavailable. Check the network or contact the server administrator",
    )
}

pub(super) fn unavailable() -> ApiError {
    ApiError::new(
        StatusCode::SERVICE_UNAVAILABLE,
        "gemini_live_unavailable",
        "The AI service is unavailable. Choose the local voice or contact the server administrator",
    )
}

pub(super) async fn connect(path: &Path) -> Result<(Socket, String), ApiError> {
    timeout(IPC_TIMEOUT, async {
        let stream = UnixStream::connect(path).await.map_err(|_| unavailable())?;
        let (mut socket, _) = tokio_tungstenite::client_async_with_config(
            "ws://localhost/session",
            stream,
            Some(socket_config()),
        )
        .await
        .map_err(|_| unavailable())?;
        match receive(&mut socket).await.map_err(|_| unavailable())? {
            Reply::Hello {
                protocol: PROTOCOL,
                model,
            } => Ok((socket, model)),
            _ => Err(unavailable()),
        }
    })
    .await
    .map_err(|_| unavailable())?
}

async fn receive(socket: &mut Socket) -> Result<Reply, ApiError> {
    match socket.next().await {
        Some(Ok(Message::Text(text))) => serde_json::from_str(&text).map_err(|_| failed()),
        _ => Err(failed()),
    }
}

/// The HTTP preparation response owns a single blank provider session.
#[derive(Clone)]
pub(super) struct Preparations {
    slots: Arc<Semaphore>,
    entries: Arc<Mutex<HashMap<Uuid, Prepared>>>,
}

impl Default for Preparations {
    fn default() -> Self {
        Self {
            slots: Arc::new(Semaphore::new(4)),
            entries: Arc::default(),
        }
    }
}

#[derive(Clone, PartialEq, Eq)]
pub(super) struct Selection {
    pub owner: String,
    pub device: Uuid,
    pub revision: i64,
}

struct Prepared {
    selection: Selection,
    functions: Vec<Value>,
    socket: Socket,
    deadline: Deadline,
    _slot: OwnedSemaphorePermit,
}

impl Preparations {
    pub(super) async fn prepare(
        &self,
        path: &Path,
        selection: Selection,
        functions: Vec<Value>,
    ) -> Option<(Uuid, Duration)> {
        {
            let entries = self.entries.lock().unwrap();
            if let Some((id, previous)) = entries.iter().find(|(_, previous)| {
                previous.selection == selection
                    && previous.functions == functions
                    && previous.deadline > Deadline::now() + Duration::from_secs(1)
            }) {
                return Some((
                    *id,
                    previous.deadline.saturating_duration_since(Deadline::now()),
                ));
            }
        }
        let slot = self.slots.clone().try_acquire_owned().ok()?;
        let id = Uuid::new_v4();
        let (socket, _) = connect(path).await.ok()?;
        let socket = timeout(Duration::from_secs(4), async {
            let mut socket = socket;
            send(
                &mut socket,
                Command::Start {
                    request_id: id,
                    functions: functions.clone(),
                    prepare: true,
                },
            )
            .await?;
            match receive(&mut socket).await? {
                Reply::Ready => Ok(socket),
                _ => Err(failed()),
            }
        })
        .await
        .ok()?
        .ok()?;
        // The worker starts the same TTL when it publishes Ready. Leave a
        // margin for IPC delivery so the API normally expires first.
        let deadline = Deadline::now() + PREPARATION_TTL - Duration::from_secs(1);
        let entries = self.entries.clone();
        // Replacing an unused preparation on the same device never resends input.
        let mut pending = entries.lock().unwrap();
        pending.retain(|_, previous| previous.selection != selection);
        pending.insert(
            id,
            Prepared {
                selection,
                functions,
                socket,
                deadline,
                _slot: slot,
            },
        );
        drop(pending);
        tokio::spawn(async move {
            tokio::time::sleep_until(deadline).await;
            entries.lock().unwrap().remove(&id);
        });
        Some((id, deadline.saturating_duration_since(Deadline::now())))
    }

    pub(super) async fn claim(
        &self,
        id: Uuid,
        selection: Selection,
        functions: &[Value],
        request_id: Uuid,
        events: mpsc::Sender<Value>,
    ) -> Option<Session> {
        let prepared = {
            let mut entries = self.entries.lock().unwrap();
            if entries.get(&id)?.selection != selection {
                return None;
            }
            entries.remove(&id)?
        };
        if prepared.deadline <= Deadline::now() || prepared.functions != functions {
            return None;
        }
        let mut session = Session::new(prepared.socket, events);
        timeout(CLAIM_TIMEOUT, async {
            session.send(Command::Claim { request_id }).await.ok()?;
            match receive(&mut session.socket).await.ok()? {
                Reply::Ready => Some(session),
                _ => None,
            }
        })
        .await
        .ok()
        .flatten()
    }
}

pub(super) struct Session {
    socket: Socket,
    events: mpsc::Sender<Value>,
    pub(super) transcript: String,
    sent_images: usize,
}

impl Session {
    fn new(socket: Socket, events: mpsc::Sender<Value>) -> Self {
        Self {
            socket,
            events,
            transcript: String::new(),
            sent_images: 0,
        }
    }

    pub(super) async fn start(
        socket: Socket,
        request_id: Uuid,
        functions: Vec<Value>,
        events: mpsc::Sender<Value>,
    ) -> Result<Self, ApiError> {
        let mut session = Self::new(socket, events);
        session
            .send(Command::Start {
                request_id,
                functions,
                prepare: false,
            })
            .await?;
        match receive(&mut session.socket).await? {
            Reply::Ready => Ok(session),
            _ => Err(failed()),
        }
    }

    pub(super) async fn step(
        &mut self,
        prompt: String,
        images: &[Vec<u8>],
        wav: Option<&[u8]>,
        trace: &mut Option<voice_metrics::Trace>,
    ) -> Result<String, ApiError> {
        let encoded = images[self.sent_images..]
            .iter()
            .map(|image| BASE64_STANDARD.encode(image))
            .collect();
        self.sent_images = images.len();
        self.send(Command::Step {
            prompt,
            images: encoded,
            wav: wav.map(|wav| BASE64_STANDARD.encode(wav)),
        })
        .await?;
        loop {
            match receive(&mut self.socket).await? {
                Reply::Event { event } => {
                    if let Some(trace) = trace {
                        match event["type"].as_str() {
                            Some("audio") => trace.milestone("first_audio_received"),
                            Some("voice_text") => trace.milestone("first_text_received"),
                            _ => return Err(failed()),
                        }
                    }
                    let started = Instant::now();
                    self.events.send(event).await.map_err(|_| failed())?;
                    if let Some(trace) = trace {
                        trace.observe("app_event_enqueue", started);
                    }
                }
                Reply::Step { output, transcript } => {
                    self.transcript = transcript;
                    return Ok(output);
                }
                _ => return Err(failed()),
            }
        }
    }

    async fn send(&mut self, cmd: Command) -> Result<(), ApiError> {
        send(&mut self.socket, cmd).await
    }
}

async fn send(socket: &mut Socket, command: Command) -> Result<(), ApiError> {
    let text = serde_json::to_string(&command).map_err(|_| failed())?;
    socket
        .send(Message::Text(text.into()))
        .await
        .map_err(|_| failed())
}

/// Exercise both paths through the installed worker without creating a dialog.
pub async fn verify_worker(path: &Path) -> anyhow::Result<()> {
    verify_turn(path, false).await?;
    verify_turn(path, true).await
}

async fn verify_turn(path: &Path, prepared: bool) -> anyhow::Result<()> {
    let request_id = Uuid::new_v4();
    let probe = async {
        let mut started = std::time::Instant::now();
        let (socket, model) = connect(path)
            .await
            .map_err(|error| anyhow::anyhow!(error.code))?;
        let (send, mut events) = mpsc::channel(8);
        let mut session = if prepared {
            drop(socket);
            let preparations = Preparations::default();
            let selection = Selection {
                owner: "release-verification".to_owned(),
                device: Uuid::new_v4(),
                revision: 0,
            };
            let (id, _) = preparations
                .prepare(path, selection.clone(), Vec::new())
                .await
                .ok_or_else(|| anyhow::anyhow!("Could not prepare a Gemini Live session"))?;
            tokio::time::sleep(Duration::from_secs(1)).await;
            started = std::time::Instant::now();
            preparations
                .claim(id, selection, &[], request_id, send)
                .await
                .ok_or_else(|| {
                    anyhow::anyhow!("Could not claim the prepared Gemini Live session")
                })?
        } else {
            Session::start(socket, request_id, Vec::new(), send)
                .await
                .map_err(|error| anyhow::anyhow!(error.code))?
        };
        let mut trace = None;
        let step = session.step(
            serde_json::json!({"question":"Say only: GarageAid voice is ready."}).to_string(),
            &[],
            None,
            &mut trace,
        );
        tokio::pin!(step);
        let mut first_audio = None;
        let output = loop {
            tokio::select! {
                biased;
                Some(event) = events.recv() => {
                    if event["type"] == "audio"
                        && event["sample_rate"] == 24000
                        && event["data"].as_str().is_some_and(|pcm| !pcm.is_empty())
                    {
                        first_audio.get_or_insert_with(|| started.elapsed());
                    }
                }
                output = &mut step => break output.map_err(|error| anyhow::anyhow!(error.code))?,
            }
        };
        let first_audio = first_audio
            .or_else(|| {
                std::iter::from_fn(|| events.try_recv().ok())
                    .any(|event| {
                        event["type"] == "audio"
                            && event["sample_rate"] == 24000
                            && event["data"].as_str().is_some_and(|pcm| !pcm.is_empty())
                    })
                    .then(|| started.elapsed())
            })
            .ok_or_else(|| anyhow::anyhow!("Live voice did not return audio"))?;
        let result: Value = serde_json::from_str(&output)?;
        anyhow::ensure!(
            result["tool"] == "none"
                && result["answer"]
                    .as_str()
                    .is_some_and(|answer| !answer.trim().is_empty()),
            "Live voice did not complete the verification turn"
        );
        let mode = if prepared { "prepared" } else { "cold" };
        println!(
            "Verified {mode} Gemini Live model {model}, request {request_id}, first audio {} ms, completed in {} ms.",
            first_audio.as_millis(),
            started.elapsed().as_millis(),
        );
        Ok(())
    };
    timeout(Duration::from_secs(45), probe).await?
}
