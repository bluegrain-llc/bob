//! Native audio in/out, proxied through the authenticated GarageAid turn connection.
//! Each turn has one Google session; tools share GarageAid's existing validation and receipts.
use super::*;
use base64::{Engine, prelude::BASE64_STANDARD};
use futures_util::{SinkExt, StreamExt};
use serde_json::{Value, json};
use tokio_tungstenite::{
    MaybeTlsStream, WebSocketStream,
    tungstenite::{Message, client::IntoClientRequest},
};

pub(super) struct Session {
    socket: WebSocketStream<MaybeTlsStream<tokio::net::TcpStream>>,
    pending: Option<PendingCall>,
    typed_functions: Vec<String>,
    suppress_audio: bool,
    sent_images: usize,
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

fn failed() -> ApiError {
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
        "The AI service is not configured. Choose the local voice or contact the server administrator",
    )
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
    pub async fn connect(
        config: &GeminiLiveConfig,
        events: tokio::sync::mpsc::Sender<Value>,
        request_id: Uuid,
        typed_functions: Vec<Value>,
    ) -> Result<Self, ApiError> {
        if !model_output::valid_model(&config.model, "gemini-")
            || config.voice.is_empty()
            || config.voice.len() > 100
        {
            return Err(failed());
        }
        let mut request = config
            .endpoint
            .as_str()
            .into_client_request()
            .map_err(|_| failed())?;
        request.headers_mut().insert(
            "x-goog-api-key",
            config.api_key.parse().map_err(|_| failed())?,
        );
        let (socket, _) = timeout(
            Duration::from_secs(15),
            tokio_tungstenite::connect_async(request),
        )
        .await
        .map_err(|_| failed())?
        .map_err(|_| failed())?;
        let mut session = Self {
            socket,
            pending: None,
            typed_functions: typed_functions
                .iter()
                .filter_map(|function| function["name"].as_str().map(str::to_owned))
                .collect(),
            suppress_audio: false,
            sent_images: 0,
            transcript: String::new(),
            spoken: String::new(),
            audio_bytes: 0,
            events,
            request_id,
        };
        session.send(setup(config, &typed_functions)).await?;
        let response = session.message().await?;
        if response.get("setupComplete").is_none() {
            return Err(failed());
        }
        Ok(session)
    }

    async fn send(&mut self, value: Value) -> Result<(), ApiError> {
        self.socket
            .send(Message::Text(value.to_string().into()))
            .await
            .map_err(|_| failed())
    }

    async fn message(&mut self) -> Result<Value, ApiError> {
        loop {
            let value: Value = match self.socket.next().await {
                Some(Ok(Message::Text(text))) if text.len() <= 2_000_000 => {
                    serde_json::from_str(&text).map_err(|_| failed())?
                }
                // Google also sends UTF-8 JSON in binary WebSocket frames.
                Some(Ok(Message::Binary(bytes))) if bytes.len() <= 2_000_000 => {
                    serde_json::from_slice(&bytes).map_err(|_| failed())?
                }
                Some(Ok(Message::Ping(data))) => {
                    self.socket
                        .send(Message::Pong(data))
                        .await
                        .map_err(|_| failed())?;
                    continue;
                }
                Some(Ok(Message::Pong(_))) => continue,
                _ => return Err(failed()),
            };
            if value.get("error").is_some() || value.get("goAway").is_some() {
                return Err(failed());
            }
            return Ok(value);
        }
    }

    pub async fn step(
        &mut self,
        prompt: &str,
        images: &[Vec<u8>],
        wav: Option<&[u8]>,
        first: bool,
    ) -> Result<String, ApiError> {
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
        for (index, image) in images.iter().enumerate().skip(self.sent_images) {
            let mut data = json!({"mimeType":"image/jpeg","data":BASE64_STANDARD.encode(image)});
            if pending.is_some() {
                let name = format!("image-{index}.jpg");
                data["displayName"] = json!(name);
                image_refs.push(json!({"$ref":name}));
            }
            parts.push(json!({"inlineData":data}));
        }
        self.sent_images = images.len();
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
        loop {
            let message = self.message().await?;
            let content = &message["serverContent"];
            if content["interrupted"] == true || message.get("toolCallCancellation").is_some() {
                return Err(failed());
            }
            if let Some(text) = content["inputTranscription"]["text"].as_str() {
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
                let call_id = |call: &Value| -> Result<String, ApiError> {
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
                return Ok(
                    json!({"answer":self.spoken,"tool":tool,"arguments":arguments.to_string()})
                        .to_string(),
                );
            }
            if content["turnComplete"] == true {
                if !self.suppress_audio && (self.spoken.trim().is_empty() || self.audio_bytes == 0)
                {
                    return Err(failed());
                }
                return Ok(json!({"answer":self.spoken,"tool":"none","arguments":"{}"}).to_string());
            }
        }
    }
}
