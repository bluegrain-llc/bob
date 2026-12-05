//! Stateless provider adapter. Only complete, validated Bob envelopes reach the
//! existing authenticated tool executor. Dropping this future cancels the HTTP
//! exchange; it cannot resume or replay app actions after cancellation.
use super::*;
use base64::{Engine, prelude::BASE64_STANDARD};
use serde_json::{Value, json};

pub(super) const MODEL: &str = "deepseek-flash";
const MAX_RESPONSE: usize = 2 * 1024 * 1024;

fn failed() -> ApiError {
    ApiError::new(
        StatusCode::BAD_GATEWAY,
        "agent_failed",
        "Боб не смог ответить. Проверьте доступ к DeepSeek на сервере и повторите вопрос",
    )
}

pub(super) async fn run(
    state: &AppState,
    config: &Config,
    key: &str,
    endpoint: &str,
    prompt: &str,
    images: &[Vec<u8>],
) -> Result<String, ApiError> {
    let operation = async {
        let mut content = vec![json!({"type":"text","text":prompt})];
        for image in images {
            content.push(json!({"type":"image_url","image_url":{
                "url":format!("data:image/jpeg;base64,{}", BASE64_STANDARD.encode(image))
            }}));
        }
        // The forced function is an output channel, never an executable tool.
        // Non-streaming avoids exposing incomplete JSON and permits HTTP pool
        // reuse without a second CLI process or native conversation state.
        let body = json!({
            "model":MODEL,
            "messages":[
                {"role":"system","content":format!("{}\nJSON Schema:\n{}",include_str!("bob_instructions.txt"),include_str!("answer_schema.json"))},
                {"role":"user","content":content}
            ],
            "thinking":{"type":"disabled"},
            "reasoning_effort":"none",
            "max_tokens":2048,
            "stream":false,
            "tools":[{"type":"function","function":{
                "name":"bob_response",
                "description":"Return Bob's answer or requested app action.",
                "strict":true,
                "parameters":serde_json::from_str::<Value>(include_str!("answer_schema.json")).map_err(|_|failed())?
            }}],
            "tool_choice":{"type":"function","function":{"name":"bob_response"}}
        });
        let mut response = state
            .client
            .post(endpoint)
            .bearer_auth(key)
            .json(&body)
            .send()
            .await
            .map_err(|_| failed())?;
        if response.status() != StatusCode::OK {
            // Do not echo upstream bodies, authentication headers or SDK errors.
            return Err(failed());
        }
        if response
            .content_length()
            .is_some_and(|length| length > MAX_RESPONSE as u64)
        {
            return Err(failed());
        }
        let mut bytes = Vec::new();
        while let Some(chunk) = response.chunk().await.map_err(|_| failed())? {
            if bytes.len() + chunk.len() > MAX_RESPONSE {
                return Err(failed());
            }
            bytes.extend_from_slice(&chunk);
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
    let result: Value = serde_json::from_slice(bytes).map_err(|_| failed())?;
    let choices = result["choices"].as_array().ok_or_else(failed)?;
    if choices.len() != 1 || choices[0]["index"] != 0 || choices[0]["finish_reason"] != "tool_calls"
    {
        return Err(failed());
    }
    let message = &choices[0]["message"];
    if message["role"] != "assistant"
        || !(message["content"].is_null() || message["content"] == "")
        || message
            .get("refusal")
            .is_some_and(|value| !value.is_null() && value != "")
    {
        return Err(failed());
    }
    let calls = message["tool_calls"].as_array().ok_or_else(failed)?;
    if calls.len() != 1
        || calls[0]["type"] != "function"
        || calls[0]["function"]["name"] != "bob_response"
        || calls[0]["id"].as_str().is_none_or(|id| id.is_empty())
    {
        return Err(failed());
    }
    let raw = calls[0]["function"]["arguments"]
        .as_str()
        .ok_or_else(failed)?;
    if raw.len() > 64 * 1024 {
        return Err(failed());
    }
    #[derive(Deserialize)]
    #[serde(deny_unknown_fields)]
    struct Envelope {
        answer: String,
        tool: String,
        arguments: String,
    }
    let output: Envelope = serde_json::from_str(raw).map_err(|_| failed())?;
    let schema: Value =
        serde_json::from_str(include_str!("answer_schema.json")).map_err(|_| failed())?;
    if output.answer.len() > 32_000
        || output.arguments.len() > 32_000
        || !schema["properties"]["tool"]["enum"]
            .as_array()
            .ok_or_else(failed)?
            .iter()
            .any(|tool| tool == &output.tool)
        || !serde_json::from_str::<Value>(&output.arguments)
            .map_err(|_| failed())?
            .is_object()
    {
        return Err(failed());
    }
    Ok(raw.to_owned())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn result(output: Value) -> Value {
        json!({"choices":[{"index":0,"finish_reason":"tool_calls","message":{
            "role":"assistant","content":null,"tool_calls":[{"id":"call-fixture","type":"function",
            "function":{"name":"bob_response","arguments":output.to_string()}}]
        }}]})
    }

    #[test]
    fn accepts_only_one_complete_validated_bob_envelope() {
        let valid = result(json!({"answer":"","tool":"capture.photo","arguments":"{}"}));
        assert!(parse(valid.to_string().as_bytes()).is_ok());
        for field in [
            "stop",
            "length",
            "content_filter",
            "insufficient_system_resource",
        ] {
            let mut value = valid.clone();
            value["choices"][0]["finish_reason"] = json!(field);
            assert!(parse(value.to_string().as_bytes()).is_err());
        }
        for output in [
            json!({"answer":"ok","tool":"none","arguments":"[]"}),
            json!({"answer":"ok","tool":"shell","arguments":"{}"}),
            json!({"answer":null,"tool":"none","arguments":"{}"}),
            json!({"answer":"ok","tool":"none","arguments":"{}","extra":true}),
            json!({"answer":"ok","tool":"none","arguments":"{"}),
        ] {
            assert!(parse(result(output).to_string().as_bytes()).is_err());
        }
        let mut double = valid.clone();
        double["choices"]
            .as_array_mut()
            .unwrap()
            .push(valid["choices"][0].clone());
        assert!(parse(double.to_string().as_bytes()).is_err());
        let mut double = valid.clone();
        let calls = double["choices"][0]["message"]["tool_calls"]
            .as_array_mut()
            .unwrap();
        calls.push(calls[0].clone());
        assert!(parse(double.to_string().as_bytes()).is_err());
        let mut unexpected = valid.clone();
        unexpected["choices"][0]["message"]["tool_calls"][0]["function"]["name"] =
            json!("capture.photo");
        assert!(parse(unexpected.to_string().as_bytes()).is_err());
        let mut mixed = valid;
        mixed["choices"][0]["message"]["content"] = json!("unvalidated text");
        assert!(parse(mixed.to_string().as_bytes()).is_err());
        assert!(parse(b"{\"choices\":[").is_err());
    }
}
