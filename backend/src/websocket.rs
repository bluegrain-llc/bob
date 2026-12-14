use super::*;
use axum::extract::{
    Extension, Path,
    ws::{Message, WebSocket, WebSocketUpgrade},
};
use conversation::{Identity, ToolResult, Turn};
use serde_json::{Value, json};
use std::{future::Future, pin::Pin};
use tokio::sync::mpsc;

#[derive(Deserialize)]
#[serde(tag = "type", rename_all = "snake_case", deny_unknown_fields)]
enum Input {
    Turn { request: Turn },
    ToolResult { request: ToolResult },
    Cancel { id: Uuid },
}
type TurnFuture = Pin<Box<dyn Future<Output = Result<Json<Value>, ApiError>> + Send>>;
struct Running {
    id: Uuid,
    task: TurnFuture,
}

pub(super) async fn upgrade(
    State(s): State<AppState>,
    Extension(owner): Extension<Identity>,
    ws: WebSocketUpgrade,
) -> Response {
    ws.max_message_size(MAX_BODY)
        .max_frame_size(MAX_BODY)
        .on_upgrade(move |socket| serve(socket, s, owner))
}
fn error(id: Option<Uuid>, e: ApiError) -> Value {
    json!({"type":"error","request_id":id,"error":{"code":e.code,"message":e.message}})
}
async fn send(socket: &mut WebSocket, value: Value) -> Result<(), axum::Error> {
    // A nonreading client must not retain a turn and its capture/subprocess
    // indefinitely while this loop is unable to poll the turn's deadline.
    tokio::time::timeout(
        Duration::from_secs(5),
        socket.send(Message::Text(value.to_string().into())),
    )
    .await
    .map_err(|_| axum::Error::new(std::io::Error::from(std::io::ErrorKind::TimedOut)))?
}
async fn send_event(
    socket: &mut WebSocket,
    metrics: &voice_metrics::VoiceMetrics,
    event: Value,
) -> Result<(), axum::Error> {
    let live = matches!(event["type"].as_str(), Some("audio" | "voice_text"));
    let started = Instant::now();
    let result = send(socket, event).await;
    if live {
        metrics.observe("app_socket_write", started);
    }
    result
}

async fn serve(mut socket: WebSocket, s: AppState, owner: Identity) {
    let (events, mut incoming) = mpsc::channel(16);
    let mut running: Option<Running> = None;
    let mut device = None;
    loop {
        tokio::select! {
            message = socket.recv() => {
                let input = match message {
                    Some(Ok(Message::Text(text))) => serde_json::from_str::<Input>(&text),
                    Some(Ok(Message::Ping(_) | Message::Pong(_))) => continue,
                    _ => break,
                };
                let output = match input {
                    Ok(Input::Turn { request }) => {
                        let id = request.id;
                        if running.is_some() || device.is_some_and(|d| d != request.device_id) {
                            Some(error(Some(id), ApiError::new(StatusCode::CONFLICT, "socket_busy", "Wait for the current answer")))
                        } else {
                            device = Some(request.device_id);
                            running = Some(Running { id, task: Box::pin(conversation::run_turn(s.clone(), owner.clone(), request, Some(events.clone()))) });
                            None
                        }
                    }
                    Ok(Input::ToolResult { request }) => {
                        if running.as_ref().is_some_and(|r| r.id == request.turn_id) {
                            match conversation::tool_result(State(s.clone()), Extension(owner.clone()), Json(request)).await {
                                Ok(_) => None,
                                Err(e) => Some(error(running.as_ref().map(|r| r.id), e)),
                            }
                        } else { Some(error(Some(request.turn_id), ApiError::invalid())) }
                    }
                    Ok(Input::Cancel { id }) => {
                        if running.as_ref().is_some_and(|r| r.id == id) {
                            let _ = conversation::cancel(State(s.clone()), Extension(owner.clone()), Path(id)).await;
                            // Dropping the turn kills its subprocess, removes pending capture,
                            // and marks it cancelled. Nothing is queued for reconnection.
                            running = None;
                        }
                        None
                    }
                    Err(_) => Some(error(None, ApiError::invalid())),
                };
                if let Some(output) = output && send(&mut socket, output).await.is_err() { break; }
            }
            Some(event) = incoming.recv() => {
                // Ignore notifications queued immediately before a cancellation.
                if running.as_ref().is_some_and(|r| event["request_id"] == r.id.to_string())
                    && send_event(&mut socket, &s.live_metrics, event).await.is_err() { break; }
            }
            result = async { running.as_mut().expect("guarded active turn").task.as_mut().await }, if running.is_some() => {
                let id = running.take().expect("completed turn").id;
                // Audio/text events queued by the completed future must precede
                // its result; otherwise the client could miss the final PCM chunk.
                while let Ok(event) = incoming.try_recv() {
                    if event["request_id"] == id.to_string() && send_event(&mut socket, &s.live_metrics, event).await.is_err() { return; }
                }
                let output = match result {
                    Ok(Json(response)) => json!({"type":"result","request_id":id,"response":response}),
                    Err(e) => error(Some(id), e),
                };
                if send(&mut socket, output).await.is_err() { break; }
            }
        }
    }
    // The active future is dropped here. A disconnected socket never replays work.
}
