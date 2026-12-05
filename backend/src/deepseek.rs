//! Stateless provider adapter. Only complete, validated Bob envelopes reach the
//! existing authenticated tool executor. Dropping this future cancels the HTTP
//! exchange; it cannot resume or replay app actions after cancellation.
use super::*;
use base64::{Engine, prelude::BASE64_STANDARD};
use serde_json::{Value, json};

pub(super) const MODEL: &str = "deepseek-flash";
pub(super) const MODELS: &[&str] = &[MODEL, "deepseek-v4-pro"];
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
    model: &str,
    prompt: &str,
    images: &[Vec<u8>],
) -> Result<String, ApiError> {
    if !MODELS.contains(&model) {
        return Err(failed());
    }
    if model != MODEL && !images.is_empty() {
        return Err(ApiError::new(
            StatusCode::UNPROCESSABLE_ENTITY,
            "model_vision_unsupported",
            "Выбранная модель DeepSeek не поддерживает изображения. Выберите deepseek-flash; файл сохранён на телефоне",
        ));
    }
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
        let mut body = json!({
            "model":model,
            "messages":[
                {"role":"system","content":format!("{}\nJSON Schema:\n{}",include_str!("bob_instructions.txt"),include_str!("answer_schema.json"))},
                {"role":"user","content":content}
            ],
            "thinking":{"type":"disabled"},
            "reasoning_effort":"none",
            "max_tokens":2048,
            "stream":false
        });
        if model == MODEL {
            body["tools"] = json!([{"type":"function","function":{
                "name":"bob_response",
                "description":"Return Bob's answer or requested app action.",
                "strict":true,
                "parameters":serde_json::from_str::<Value>(include_str!("answer_schema.json")).map_err(|_|failed())?
            }}]);
            body["tool_choice"] = json!({"type":"function","function":{"name":"bob_response"}});
        } else {
            // Pro's forced function responses can violate the encoded argument
            // shape. Use explicit JSON output, with the same complete local
            // envelope validation and tool authorization; never retry/fallback.
            body["response_format"] = json!({"type":"json_object"});
            body["messages"][0]["content"] = json!(format!(
                "{}\nПримеры JSON: {{\"answer\":\"Четыре\",\"tool\":\"none\",\"arguments\":\"{{}}\"}}; {{\"answer\":\"\",\"tool\":\"capture.video_start\",\"arguments\":\"{{}}\"}}. Никаких других полей, null или Markdown.",
                body["messages"][0]["content"].as_str().ok_or_else(failed)?
            ));
        }
        let response = state
            .client
            .post(endpoint)
            .bearer_auth(key)
            .json(&body)
            .send()
            .await
            .map_err(|_| failed())?;
        if response.status() != StatusCode::OK {
            // Do not echo upstream bodies, authentication headers or SDK errors.
            eprintln!("Боб: DeepSeek вернул HTTP {}", response.status());
            return Err(failed());
        }
        let bytes = model_output::read(response).await.map_err(|_| failed())?;
        let parsed = if model == MODEL {
            parse(&bytes)
        } else {
            parse_json(&bytes)
        };
        if parsed.is_err() {
            eprintln!("Боб: DeepSeek вернул недопустимый структурированный ответ");
        }
        parsed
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

fn parse_json(bytes: &[u8]) -> Result<String, ApiError> {
    let result: Value = serde_json::from_slice(bytes).map_err(|_| failed())?;
    let choices = result["choices"].as_array().ok_or_else(failed)?;
    if choices.len() != 1 || choices[0]["index"] != 0 || choices[0]["finish_reason"] != "stop" {
        return Err(failed());
    }
    let message = &choices[0]["message"];
    if message["role"] != "assistant"
        || message
            .get("refusal")
            .is_some_and(|v| !v.is_null() && v != "")
        || message
            .get("tool_calls")
            .is_some_and(|v| !v.is_null() && v.as_array().is_none_or(|a| !a.is_empty()))
    {
        return Err(failed());
    }
    model_output::validate(message["content"].as_str().ok_or_else(failed)?).map_err(|_| failed())
}

fn parse(bytes: &[u8]) -> Result<String, ApiError> {
    let result: Value = serde_json::from_slice(bytes).map_err(|_| failed())?;
    let choices = result["choices"].as_array().ok_or_else(failed)?;
    if choices.len() != 1 || choices[0]["index"] != 0 || choices[0]["finish_reason"] != "tool_calls"
    {
        eprintln!("Боб: DeepSeek: неполный или неоднозначный результат функции");
        return Err(failed());
    }
    let message = &choices[0]["message"];
    if message["role"] != "assistant"
        || !(message["content"].is_null() || message["content"] == "")
        || message
            .get("refusal")
            .is_some_and(|value| !value.is_null() && value != "")
    {
        eprintln!("Боб: DeepSeek: текст вне функции или отказ");
        return Err(failed());
    }
    let calls = message["tool_calls"].as_array().ok_or_else(failed)?;
    if calls.len() != 1
        || calls[0]["type"] != "function"
        || calls[0]["function"]["name"] != "bob_response"
        || calls[0]["id"].as_str().is_none_or(|id| id.is_empty())
    {
        eprintln!("Боб: DeepSeek: неверный список функций");
        return Err(failed());
    }
    let raw = calls[0]["function"]["arguments"]
        .as_str()
        .ok_or_else(failed)?;
    if raw.len() > 64 * 1024 {
        return Err(failed());
    }
    model_output::validate(raw).map_err(|_| {
        eprintln!("Боб: DeepSeek: неверная схема ответа Боба");
        failed()
    })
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
    fn json_mode_still_rejects_partial_mixed_and_invalid_actions() {
        let valid = json!({"choices":[{"index":0,"finish_reason":"stop","message":{"role":"assistant","content":json!({"answer":"","tool":"capture.video_start","arguments":"{}"}).to_string()}}]});
        assert!(parse_json(valid.to_string().as_bytes()).is_ok());
        for reason in ["length", "tool_calls", "content_filter"] {
            let mut bad = valid.clone();
            bad["choices"][0]["finish_reason"] = json!(reason);
            assert!(parse_json(bad.to_string().as_bytes()).is_err());
        }
        let mut bad = valid.clone();
        bad["choices"][0]["message"]["tool_calls"] = json!([{"type":"function"}]);
        assert!(parse_json(bad.to_string().as_bytes()).is_err());
        let mut bad = valid;
        bad["choices"][0]["message"]["content"] =
            json!("{\"answer\":\"\",\"tool\":\"capture.video_start\",\"arguments\":\"null\"}");
        assert!(parse_json(bad.to_string().as_bytes()).is_err());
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
