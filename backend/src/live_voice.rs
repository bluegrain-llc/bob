//! Private protocol between the authenticated API and the Gemini Live worker.
use super::*;
use base64::{Engine, prelude::BASE64_STANDARD};
use futures_util::{SinkExt, StreamExt};
use serde_json::Value;
use std::path::Path;
use tokio::{net::UnixStream, sync::mpsc};
use tokio_tungstenite::{
    WebSocketStream,
    tungstenite::{Message, protocol::WebSocketConfig},
};

pub(super) const PROTOCOL: u32 = 1;
pub(super) const SERVICE_DEADLINE: Duration = Duration::from_secs(155);
const IPC_TIMEOUT: Duration = Duration::from_secs(2);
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

pub(super) struct Session {
    socket: Socket,
    events: mpsc::Sender<Value>,
    pub(super) transcript: String,
    sent_images: usize,
}

impl Session {
    pub(super) async fn start(
        socket: Socket,
        request_id: Uuid,
        functions: Vec<Value>,
        events: mpsc::Sender<Value>,
    ) -> Result<Self, ApiError> {
        let mut session = Self {
            socket,
            events,
            transcript: String::new(),
            sent_images: 0,
        };
        session
            .send(Command::Start {
                request_id,
                functions,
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
        let text = serde_json::to_string(&cmd).map_err(|_| failed())?;
        self.socket
            .send(Message::Text(text.into()))
            .await
            .map_err(|_| failed())
    }
}

/// Exercise the installed worker with one spoken reply, without creating a dialog.
pub async fn verify_worker(path: &Path) -> anyhow::Result<()> {
    let request_id = Uuid::new_v4();
    let started = std::time::Instant::now();
    let probe = async {
        let (socket, model) = connect(path)
            .await
            .map_err(|error| anyhow::anyhow!(error.code))?;
        let (send, mut events) = mpsc::channel(8);
        let mut session = Session::start(socket, request_id, Vec::new(), send)
            .await
            .map_err(|error| anyhow::anyhow!(error.code))?;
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
        println!(
            "Verified Gemini Live model {model}, request {request_id}, first audio {} ms, completed in {} ms.",
            first_audio.as_millis(),
            started.elapsed().as_millis(),
        );
        Ok(())
    };
    timeout(Duration::from_secs(45), probe).await?
}
