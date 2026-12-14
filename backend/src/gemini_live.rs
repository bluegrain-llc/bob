//! Standalone Gemini Live worker. The API retains authorization, tools and storage.
use super::*;
use base64::{Engine, prelude::BASE64_STANDARD};
use futures_util::{SinkExt, StreamExt};
use live_voice::{Command, PREPARATION_TTL, Reply, SERVICE_DEADLINE, Socket, socket_config};
use serde_json::{Value, json};
use tokio::{net::UnixListener, sync::mpsc};
use tokio_tungstenite::{
    MaybeTlsStream, WebSocketStream,
    tungstenite::{Error, Message, client::IntoClientRequest, protocol::WebSocketConfig},
};
use voice_metrics::{Trace, VoiceMetrics};

struct Session {
    socket: WebSocketStream<MaybeTlsStream<tokio::net::TcpStream>>,
    pending: Option<PendingCall>,
    typed_functions: Vec<String>,
    suppress_audio: bool,
    sent_images: usize,
    first_input: Option<std::time::Instant>,
    pub transcript: String,
    spoken: String,
    audio_bytes: usize,
    events: tokio::sync::mpsc::Sender<Value>,
    request_id: Uuid,
}

struct PendingCall {
    id: String,
    name: String,
    deferred_ui_calls: Vec<String>,
}

type VoiceError = &'static str;

fn failed() -> VoiceError {
    "upstream_protocol_error"
}

fn upstream_error(error: Error) -> VoiceError {
    match error {
        Error::Http(response) => match response.status().as_u16() {
            401 | 403 => "upstream_auth",
            429 => "upstream_rate_limit",
            500..=599 => "upstream_server_error",
            _ => "upstream_http_error",
        },
        Error::ConnectionClosed | Error::AlreadyClosed => "upstream_closed",
        Error::Io(_) => "upstream_io_error",
        Error::Tls(_) => "upstream_tls_error",
        _ => failed(),
    }
}

fn setup(config: &GeminiLiveConfig, typed_functions: &[Value]) -> Value {
    // Reuse the tool policy, replacing only the JSON-only presentation contract.
    let policy = include_str!("garageaid_instructions.txt").replace(
        "Use only JSON with this schema: answer, tool (none for an answer), arguments (a JSON object encoded as a string).",
        "Reply with speech, without JSON. For native UI actions use app_ui when declared, with operation and path plus the fields needed by the operation. Use agent_status in a separate call when declared to report silent progress. For other actions call garageaid_action with tool and arguments (a JSON object encoded as a string). Wait for the function result before answering. Do not claim an action succeeded until its result arrives. The question text in context is an approximate local hint; use the user's audio as the primary question. Do not speak technical context.",
    );
    let grounding = "Visual grounding: You do not have a continuous camera stream. Every GarageAid request starts a new Live session. History and previous_tool_results are text and metadata only, not visible images. Never claim to see an object from those descriptions. For a request to inspect what the user is pointing at now, retake, or recheck the current scene, call garageaid_action with tool capture.photo and arguments {} in THIS request before answering, even when history contains an earlier successful capture. For a saved-photo question, reopen that photo with media.view_photo if its image is absent. Only describe actual image bytes supplied in this session, including images inside the matching function response. A previous assistant identification can be wrong; never use it as visual evidence. If no usable image is available, say so without inventing an object. Do not say you took a new photo until this request's capture result confirms it.";
    let mut value = json!({"setup":{
        "model":format!("models/{}", config.model),
        "generationConfig":{"responseModalities":["AUDIO"],"speechConfig":{"voiceConfig":{"prebuiltVoiceConfig":{"voiceName":config.voice}}}},
        "systemInstruction":{"parts":[{"text":grounding},{"text":policy}]},
        "inputAudioTranscription":{},"outputAudioTranscription":{},
        "realtimeInputConfig":{"automaticActivityDetection":{"disabled":true}},
        "tools":[{"functionDeclarations":[{"name":"garageaid_action","description":"Request an allowed GarageAid action. Tool names and restrictions are listed in the system instructions.","behavior":"BLOCKING","parameters":{"type":"OBJECT","properties":{"tool":{"type":"STRING"},"arguments":{"type":"STRING"}},"required":["tool","arguments"]}}]}]
    }});
    for function in typed_functions {
        let mut parameters = function["parameters"].clone();
        if function["name"] == "app_ui" {
            parameters["required"] = json!(["operation", "path"]);
        }
        value["setup"]["tools"][0]["functionDeclarations"]
            .as_array_mut()
            .unwrap()
            .push(json!({
                "name":function["name"], "description":function["description"], "behavior":"BLOCKING",
                "parametersJsonSchema":parameters
            }));
    }
    value
}

impl Session {
    async fn connect(
        config: &GeminiLiveConfig,
        events: tokio::sync::mpsc::Sender<Value>,
        request_id: Uuid,
        typed_functions: Vec<Value>,
        trace: &mut Trace,
    ) -> Result<Self, VoiceError> {
        let mut request = config
            .endpoint
            .as_str()
            .into_client_request()
            .map_err(|_| failed())?;
        request.headers_mut().insert(
            "x-goog-api-key",
            config.api_key.parse().map_err(|_| failed())?,
        );
        let started = trace.begin("upstream_connect");
        let ws_config = WebSocketConfig::default()
            .max_message_size(Some(2_000_000))
            .max_frame_size(Some(2_000_000));
        let connected = timeout(
            Duration::from_secs(15),
            tokio_tungstenite::connect_async_with_config(request, Some(ws_config), false),
        )
        .await;
        trace.observe("upstream_connect", started);
        let (socket, _) = connected
            .map_err(|_| "upstream_connect_timeout")?
            .map_err(upstream_error)?;
        let mut session = Self {
            socket,
            pending: None,
            typed_functions: typed_functions
                .iter()
                .filter_map(|function| function["name"].as_str().map(str::to_owned))
                .collect(),
            suppress_audio: false,
            sent_images: 0,
            first_input: None,
            transcript: String::new(),
            spoken: String::new(),
            audio_bytes: 0,
            events,
            request_id,
        };
        let started = trace.begin("upstream_setup");
        let response = timeout(Duration::from_secs(15), async {
            session.send(setup(config, &typed_functions)).await?;
            session.message().await
        })
        .await;
        trace.observe("upstream_setup", started);
        let response = response.map_err(|_| "upstream_setup_timeout")??;
        if response.get("setupComplete").is_none() {
            return Err(failed());
        }
        Ok(session)
    }

    async fn send(&mut self, value: Value) -> Result<(), VoiceError> {
        self.socket
            .send(Message::Text(value.to_string().into()))
            .await
            .map_err(upstream_error)
    }

    async fn message(&mut self) -> Result<Value, VoiceError> {
        loop {
            let value: Value = match self.socket.next().await {
                Some(Ok(Message::Text(text))) if text.len() <= 2_000_000 => {
                    serde_json::from_str(&text).map_err(|_| failed())?
                }
                // Google also sends UTF-8 JSON in binary WebSocket frames.
                Some(Ok(Message::Binary(bytes))) if bytes.len() <= 2_000_000 => {
                    serde_json::from_slice(&bytes).map_err(|_| failed())?
                }
                Some(Ok(Message::Ping(_) | Message::Pong(_))) => continue,
                Some(Ok(Message::Close(_))) | None => return Err("upstream_closed"),
                Some(Err(error)) => return Err(upstream_error(error)),
                _ => return Err(failed()),
            };
            if let Some(error) = value.get("error") {
                return Err(match error["code"].as_u64() {
                    Some(401 | 403) => "upstream_auth",
                    Some(429) => "upstream_rate_limit",
                    Some(500..=599) => "upstream_server_error",
                    _ => "upstream_rejected",
                });
            }
            if value.get("goAway").is_some() {
                return Err("upstream_go_away");
            }
            return Ok(value);
        }
    }

    async fn step(
        &mut self,
        prompt: &str,
        images: Vec<String>,
        wav: Option<&[u8]>,
        first: bool,
        trace: &mut Trace,
    ) -> Result<String, VoiceError> {
        let started = trace.begin("upstream_input");
        let pending = self.pending.take();
        let mut parts = if first && pending.is_none() {
            vec![json!({"text":format!(
                "CURRENT REQUEST VISUAL EVIDENCE: {} image(s) supplied in this request. History and previous_tool_results do not supply image bytes. A fresh view requires a new capture.photo call; never reuse a historical capture or identification as the current view.\n\n{prompt}",
                images.len()
            )})]
        } else {
            Vec::new()
        };
        let mut image_refs = Vec::new();
        let image_count = images.len();
        for (offset, image) in images.into_iter().enumerate() {
            let index = self.sent_images + offset;
            let mut data = json!({"mimeType":"image/jpeg","data":image});
            if pending.is_some() {
                let name = format!("image-{index}.jpg");
                data["displayName"] = json!(name);
                image_refs.push(json!({"$ref":name}));
            }
            parts.push(json!({"inlineData":data}));
        }
        self.sent_images += image_count;
        if pending.is_none() && !parts.is_empty() {
            self.send(json!({"clientContent":{"turns":[{"role":"user","parts":parts}],"turnComplete":first && wav.is_none()}})).await?;
        }
        if let Some(PendingCall {
            id,
            name,
            deferred_ui_calls,
        }) = pending
        {
            let mut context: Value = serde_json::from_str(prompt).map_err(|_| failed())?;
            let suppress = context["tool_results"]
                .as_array()
                .is_some_and(|results| super::ui_filesystem::last_failure(results).is_some());
            if suppress != self.suppress_audio {
                self.spoken.clear();
            }
            self.suppress_audio = suppress;
            // This connection already has the question and history. Send only
            // updated context/results rather than billing for the history twice.
            if let Some(object) = context.as_object_mut() {
                for key in [
                    "history",
                    "question",
                    "previous_tool_results",
                    "settings",
                    "configuration_dialog",
                ] {
                    object.remove(key);
                }
            }
            let mut response = if matches!(name.as_str(), "app_ui" | "agent_status") {
                json!({"id":id,"name":name,"response":context["tool_results"].as_array()
                    .and_then(|results| results.last()).map(|entry| &entry["result"])})
            } else {
                json!({"id":id,"name":name,"response":{"context":context}})
            };
            if !parts.is_empty() {
                // Keep the returned images in the matching tool result. A separate
                // user-content update can leave the resumed tool call without them.
                response["parts"] = json!(parts);
                response["response"]["images"] = json!(image_refs);
            }
            let mut responses = vec![response];
            responses.extend(deferred_ui_calls.into_iter().map(|id| {
                json!({"id":id,"name":"app_ui","response":
                    {"error":"This call was deferred. Use the preceding result and send one UI call at a time."}})
            }));
            self.send(json!({"toolResponse":{"functionResponses":responses}}))
                .await?;
        } else if first && let Some(wav) = wav {
            let mut reader = hound::WavReader::new(Cursor::new(wav)).map_err(|_| failed())?;
            let pcm: Vec<u8> = reader
                .samples::<i16>()
                .collect::<Result<Vec<_>, _>>()
                .map_err(|_| failed())?
                .iter()
                .flat_map(|sample| sample.to_le_bytes())
                .collect();
            self.send(json!({"realtimeInput":{"activityStart":{}}}))
                .await?;
            for chunk in pcm.chunks(3200) {
                self.send(json!({"realtimeInput":{"audio":{"mimeType":"audio/pcm;rate=16000","data":BASE64_STANDARD.encode(chunk)}}})).await?;
            }
            self.send(json!({"realtimeInput":{"activityEnd":{}}}))
                .await?;
        }
        trace.observe("upstream_input", started);
        let waiting = trace.begin("upstream_response");
        let first_input = *self.first_input.get_or_insert(waiting);
        loop {
            let message = self.message().await?;
            let content = &message["serverContent"];
            if content["interrupted"] == true || message.get("toolCallCancellation").is_some() {
                return Err("upstream_interrupted");
            }
            if let Some(text) = content["inputTranscription"]["text"].as_str() {
                trace.milestone_since("upstream_first_input_text", first_input);
                self.transcript.push_str(text);
            }
            if self.transcript.len() > 16_000 {
                return Err(failed());
            }
            if let Some(text) = content["outputTranscription"]["text"].as_str() {
                self.spoken.push_str(text);
                if self.spoken.len() > 16_000 {
                    return Err(failed());
                }
                if !self.suppress_audio {
                    trace.milestone_since("upstream_first_text", first_input);
                    self.events.send(json!({"type":"voice_text","request_id":self.request_id,"text":self.spoken})).await.map_err(|_| failed())?;
                }
            }
            if let Some(parts) = content["modelTurn"]["parts"].as_array() {
                for part in parts {
                    if let Some(audio) = part.get("inlineData") {
                        let mime = audio["mimeType"].as_str().ok_or_else(failed)?;
                        if mime != "audio/pcm;rate=24000"
                            && mime != "audio/pcm;rate=24000;channels=1"
                        {
                            return Err(failed());
                        }
                        let data = audio["data"].as_str().ok_or_else(failed)?;
                        let bytes = BASE64_STANDARD.decode(data).map_err(|_| failed())?;
                        self.audio_bytes += bytes.len();
                        if bytes.len() % 2 != 0 || self.audio_bytes > 5_760_000 {
                            return Err(failed());
                        }
                        for chunk in bytes.chunks(24000).filter(|_| !self.suppress_audio) {
                            trace.milestone_since("upstream_first_audio", first_input);
                            self.events.send(json!({"type":"audio","request_id":self.request_id,"sample_rate":24000,"data":BASE64_STANDARD.encode(chunk)})).await.map_err(|_| failed())?;
                        }
                    }
                }
            }
            if let Some(calls) = message["toolCall"]["functionCalls"].as_array() {
                let [call, deferred @ ..] = calls.as_slice() else {
                    return Err(failed());
                };
                let name = call["name"].as_str().ok_or_else(failed)?;
                let typed = self.typed_functions.iter().any(|value| value == name);
                if (name != "garageaid_action" && !typed)
                    || (!deferred.is_empty()
                        && (name != "app_ui"
                            || calls.len() > 8
                            || deferred.iter().any(|call| call["name"] != "app_ui")))
                {
                    return Err(failed());
                }
                let call_id = |call: &Value| -> Result<String, VoiceError> {
                    call["id"]
                        .as_str()
                        .filter(|id| !id.is_empty() && id.len() <= 256)
                        .map(str::to_owned)
                        .ok_or_else(failed)
                };
                let id = call_id(call)?;
                let mut seen = std::collections::HashSet::from([id.clone()]);
                let deferred_ui_calls = deferred
                    .iter()
                    .map(call_id)
                    .collect::<Result<Vec<_>, _>>()?;
                if deferred_ui_calls.iter().any(|id| !seen.insert(id.clone())) {
                    return Err(failed());
                }
                self.pending = Some(PendingCall {
                    id,
                    name: name.into(),
                    deferred_ui_calls,
                });
                let tool = match name {
                    "app_ui" => "app.ui",
                    "agent_status" => "agent.status",
                    _ => call["args"]["tool"]
                        .as_str()
                        .filter(|name| *name != "none")
                        .ok_or_else(failed)?,
                };
                let arguments: Value = if typed {
                    call["args"].clone()
                } else {
                    serde_json::from_str(call["args"]["arguments"].as_str().ok_or_else(failed)?)
                        .map_err(|_| failed())?
                };
                if !typed && !arguments.is_object() {
                    return Err(failed());
                }
                trace.milestone_since("upstream_first_tool", first_input);
                trace.observe("upstream_response", waiting);
                return Ok(
                    json!({"answer":self.spoken,"tool":tool,"arguments":arguments.to_string()})
                        .to_string(),
                );
            }
            if content["turnComplete"] == true {
                if !self.suppress_audio && (self.spoken.trim().is_empty() || self.audio_bytes == 0)
                {
                    return Err("upstream_empty_response");
                }
                trace.observe("upstream_response", waiting);
                return Ok(json!({"answer":self.spoken,"tool":"none","arguments":"{}"}).to_string());
            }
        }
    }
}

impl GeminiLiveConfig {
    pub fn from_env() -> anyhow::Result<Self> {
        let api_key = env::var("GEMINI_API_KEY")
            .or_else(|_| env::var("GOOGLE_API_KEY"))
            .ok()
            .filter(|key| !key.trim().is_empty())
            .ok_or_else(|| anyhow::anyhow!("Set GEMINI_API_KEY for the Live voice worker"))?;
        Ok(Self {
            api_key,
            endpoint: "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent".into(),
            model: crate::environment::var("GARAGEAID_GEMINI_LIVE_MODEL")
                .unwrap_or_else(|_| "gemini-4-live".into()),
            voice: crate::environment::var("GARAGEAID_GEMINI_LIVE_VOICE")
                .unwrap_or_else(|_| "Kore".into()),
        })
    }

    pub fn validate(&self) -> anyhow::Result<()> {
        anyhow::ensure!(
            model_output::valid_model(&self.model, "gemini-")
                && !self.voice.trim().is_empty()
                && self.voice.len() <= 100
                && !self.api_key.trim().is_empty()
                && self.api_key.parse::<axum::http::HeaderValue>().is_ok(),
            "Invalid Gemini Live model, voice or credentials"
        );
        Ok(())
    }
}

pub async fn serve(
    listener: UnixListener,
    config: GeminiLiveConfig,
    metrics: VoiceMetrics,
) -> anyhow::Result<()> {
    config.validate()?;
    let config = Arc::new(config);
    let mut sessions = tokio::task::JoinSet::new();
    loop {
        tokio::select! {
            stream = listener.accept() => {
                let (stream, _) = stream?;
                let config = config.clone();
                let metrics = metrics.clone();
                sessions.spawn(async move {
                    if let Ok(Ok(socket)) = timeout(
                        Duration::from_secs(2),
                        tokio_tungstenite::accept_async_with_config(stream, Some(socket_config())),
                    ).await {
                        serve_session(socket, &config, &metrics).await;
                    }
                });
            }
            _ = sessions.join_next(), if !sessions.is_empty() => {}
        }
    }
}

async fn send(
    sink: &mut futures_util::stream::SplitSink<Socket, Message>,
    reply: Reply,
) -> Result<(), VoiceError> {
    let text = serde_json::to_string(&reply).map_err(|_| "worker_protocol_error")?;
    timeout(
        Duration::from_secs(5),
        sink.send(Message::Text(text.into())),
    )
    .await
    .map_err(|_| "backend_write_timeout")?
    .map_err(|_| "backend_disconnected")
}

fn command(message: Option<Result<Message, Error>>) -> Result<Command, VoiceError> {
    match message {
        Some(Ok(Message::Text(text))) => {
            serde_json::from_str(&text).map_err(|_| "worker_protocol_error")
        }
        _ => Err("backend_disconnected"),
    }
}

async fn serve_session(socket: Socket, config: &GeminiLiveConfig, metrics: &VoiceMetrics) {
    let (mut sink, mut incoming) = socket.split();
    if send(
        &mut sink,
        Reply::Hello {
            protocol: live_voice::PROTOCOL,
            model: config.model.clone(),
        },
    )
    .await
    .is_err()
    {
        return;
    }
    // Readiness clients disconnect after Hello, before acquiring an upstream session.
    let Ok(Ok(Command::Start {
        request_id,
        functions,
        prepare,
    })) = timeout(Duration::from_secs(5), async {
        command(incoming.next().await)
    })
    .await
    else {
        return;
    };
    let mut trace = metrics.track(request_id);
    if prepare {
        trace.mark_preparation();
    }
    let run = async {
        let (send_events, mut events) = mpsc::channel(8);
        let mut session = tokio::select! {
            biased;
            _ = incoming.next() => return Err("backend_disconnected"),
            session = Session::connect(config, send_events, request_id, functions, &mut trace) => session?,
        };
        send(&mut sink, Reply::Ready).await?;
        if prepare {
            let waiting = trace.begin("preparation_wait");
            let claim = timeout(PREPARATION_TTL, async {
                loop {
                    tokio::select! {
                        biased;
                        result = session.message() => {
                            let message = result?;
                            if message.as_object().is_none_or(|fields| {
                                fields.is_empty() || fields.keys().any(|key| {
                                    !matches!(key.as_str(), "usageMetadata" | "sessionResumptionUpdate")
                                })
                            }) {
                                return Err("upstream_unsolicited_message");
                            }
                        }
                        next = incoming.next() => return command(next),
                    }
                }
            }).await.map_err(|_| "preparation_expired")??;
            let Command::Claim { request_id } = claim else {
                return Err("worker_protocol_error");
            };
            trace.observe("preparation_wait", waiting);
            trace.activate_prepared(request_id);
            session.request_id = request_id;
            send(&mut sink, Reply::Ready).await?;
        }
        timeout(SERVICE_DEADLINE, async {
        let mut first = true;
        loop {
            let waiting = trace.begin("backend_step_wait");
            let next = command(incoming.next().await)?;
            trace.observe("backend_step_wait", waiting);
            let Command::Step {
                prompt,
                images,
                wav,
            } = next
            else {
                return Err("worker_protocol_error");
            };
            if session.sent_images + images.len() > 12 || (!first && wav.is_some()) {
                return Err("worker_protocol_error");
            }
            let wav = wav
                .map(|wav| BASE64_STANDARD.decode(wav))
                .transpose()
                .map_err(|_| "worker_protocol_error")?;
            // The API validates media before dispatch. Only one command may be in
            // flight, so a disconnect can stop Google's session even mid-response.
            let output = {
                let response = session.step(&prompt, images, wav.as_deref(), first, &mut trace);
                tokio::pin!(response);
                loop {
                    tokio::select! {
                        biased;
                        message = incoming.next() => {
                            return Err(if command(message).is_ok() { "worker_protocol_error" } else { "backend_disconnected" });
                        }
                        Some(event) = events.recv() => {
                            let started = Instant::now();
                            let sent = send(&mut sink, Reply::Event { event }).await;
                            metrics.observe("worker_event_write", started);
                            sent?;
                        }
                        result = &mut response => break result?,
                    }
                }
            };
            while let Ok(event) = events.try_recv() {
                let started = Instant::now();
                let sent = send(&mut sink, Reply::Event { event }).await;
                metrics.observe("worker_event_write", started);
                sent?;
            }
            send(
                &mut sink,
                Reply::Step {
                    output,
                    transcript: session.transcript.clone(),
                },
            )
            .await?;
            if session.pending.is_none() {
                return Ok(());
            }
            first = false;
        }
        }).await.map_err(|_| "worker_timeout")?
    };
    let outcome = match run.await {
        Ok(()) => "success",
        Err(outcome) => outcome,
    };
    trace.outcome(outcome);
    if !matches!(
        outcome,
        "success" | "backend_disconnected" | "backend_write_timeout"
    ) {
        let _ = send(&mut sink, Reply::Failed).await;
    }
}
