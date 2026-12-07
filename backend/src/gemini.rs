//! Stateless Gemini Interactions API. No server-side conversation continuation,
//! remote agent, executable tools, or provider fallback is enabled.
use super::*;
use base64::{Engine, prelude::BASE64_STANDARD};
use serde_json::{Value, json};

pub(super) const MODEL: &str = "gemini-3.5-flash-lite";

fn failed() -> ApiError {
    ApiError::new(
        StatusCode::BAD_GATEWAY,
        "agent_failed",
        "GarageAid could not answer. Check the connection or contact the AI service administrator",
    )
}

pub(super) async fn run(
    state: &AppState,
    config: &Config,
    key: &str,
    endpoint: &str,
    model: &str,
    prompt: &str,
    images: &[Vec<u8>],
) -> Result<String, ApiError> {
    if !model_output::valid_model(model, "gemini-") {
        return Err(failed());
    }
    timeout(config.codex_timeout, async {
        let mut input = vec![json!({"type":"text","text":prompt})];
        for image in images {
            input.push(json!({"type":"image","mime_type":"image/jpeg","data":BASE64_STANDARD.encode(image)}));
        }
        let thinking = if ["gemini-3.5-flash-lite","gemini-3.6-flash"].contains(&model) { "minimal" } else { "low" };
        let body = json!({
            "model":model,"input":input,"system_instruction":include_str!("garageaid_instructions.txt"),
            "response_format":{"type":"text","mime_type":"application/json","schema":serde_json::from_str::<Value>(include_str!("answer_schema.json")).map_err(|_|failed())?},
            "generation_config":{"thinking_level":thinking,"max_output_tokens":8192},
            "store":false,"stream":false
        });
        let response = state.client.post(endpoint).header("x-goog-api-key",key).header("Api-Revision","2026-05-20")
            .json(&body).send().await.map_err(|_|failed())?;
        if response.status() != StatusCode::OK {
            eprintln!("GarageAid: Gemini returned HTTP {}",response.status());
            return Err(failed());
        }
        let bytes = model_output::read(response).await.map_err(|_|failed())?;
        parse(&bytes)
    }).await.map_err(|_|ApiError::new(StatusCode::GATEWAY_TIMEOUT,"agent_timeout","GarageAid timed out. Repeat your question"))?
}

fn parse(bytes: &[u8]) -> Result<String, ApiError> {
    let response: Value = serde_json::from_slice(bytes).map_err(|_| failed())?;
    if response["status"] != "completed" || response.get("error").is_some_and(|e| !e.is_null()) {
        return Err(failed());
    }
    let mut answer = String::new();
    let mut outputs = 0;
    for step in response["steps"].as_array().ok_or_else(failed)? {
        match step["type"].as_str() {
            Some("model_output") => {
                outputs += 1;
                for part in step["content"].as_array().ok_or_else(failed)? {
                    if part["type"] != "text" {
                        return Err(failed());
                    }
                    answer.push_str(part["text"].as_str().ok_or_else(failed)?);
                }
            }
            Some("thought") | Some("user_input") => {}
            _ => return Err(failed()),
        }
    }
    if outputs != 1 {
        return Err(failed());
    }
    model_output::validate(&answer).map_err(|_| failed())
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn incomplete_or_tool_output_cannot_execute_an_action() {
        let answer = json!({"answer":"","tool":"capture.photo","arguments":"{}"}).to_string();
        let valid = json!({"status":"completed","steps":[{"type":"model_output","content":[{"type":"text","text":answer}]}]});
        assert!(parse(valid.to_string().as_bytes()).is_ok());
        for status in [
            "incomplete",
            "in_progress",
            "requires_action",
            "failed",
            "cancelled",
        ] {
            let mut bad = valid.clone();
            bad["status"] = json!(status);
            assert!(parse(bad.to_string().as_bytes()).is_err());
        }
        let mut bad = valid.clone();
        bad["steps"]
            .as_array_mut()
            .unwrap()
            .push(json!({"type":"function_call","name":"capture.photo"}));
        assert!(parse(bad.to_string().as_bytes()).is_err());
        let mut bad = valid;
        bad["steps"][0]["content"][0]["text"] = json!("{\"tool\":\"capture.photo\"}");
        assert!(parse(bad.to_string().as_bytes()).is_err());
    }
}
