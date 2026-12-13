//! Stateless provider adapter. Only complete, validated GarageAid envelopes reach the
//! existing authenticated tool executor. Dropping this future cancels the HTTP
//! exchange; it cannot resume or replay app actions after cancellation.
use super::*;
use base64::{Engine, prelude::BASE64_STANDARD};
use serde_json::{Value, json};

pub(super) const MODEL: &str = "deepseek-flash";
pub(super) const MODELS: &[&str] = &[MODEL, "deepseek-v4-pro"];
const ENVELOPE_RULE: &str = "Use only JSON with this schema: answer, tool (none for an answer), arguments (a JSON object encoded as a string).";
const SPLIT_RULE: &str = "For an answer call garageaid_answer(answer). For one action call garageaid_action(tool,arguments); arguments is a JSON object encoded as a string.";
fn failed() -> ApiError {
    ApiError::new(
        StatusCode::BAD_GATEWAY,
        "agent_failed",
        "GarageAid could not answer. Check server access to DeepSeek and repeat your question",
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
            "The selected DeepSeek model does not support images. Choose deepseek-flash; your file is saved on the phone",
        ));
    }
    let operation = async {
        let split = model == MODEL
            && matches!(
                config.conversation_provider,
                ConversationProvider::DeepSeek {
                    output: DeepSeekOutput::Split,
                    ..
                }
            );
        let mut content = vec![json!({"type":"text","text":prompt})];
        for image in images {
            content.push(json!({"type":"image_url","image_url":{
                "url":format!("data:image/jpeg;base64,{}", BASE64_STANDARD.encode(image))
            }}));
        }
        // The forced function is an output channel, never an executable tool.
        // Non-streaming avoids exposing incomplete JSON and permits HTTP pool
        // reuse without a second CLI process or native conversation state.
        let schema = model_output::schema_for_prompt(prompt)?;
        let mut body = json!({
            "model":model,
            "messages":[
                {"role":"system","content":format!("{}\nJSON Schema:\n{}",include_str!("garageaid_instructions.txt"),schema)},
                {"role":"user","content":content}
            ],
            "thinking":{"type":"disabled"},
            "reasoning_effort":"none",
            "max_tokens":2048,
            "stream":false
        });
        if split {
            let rules = include_str!("garageaid_instructions.txt");
            if rules.matches(ENVELOPE_RULE).count() != 1 {
                return Err(failed());
            }
            body["messages"][0]["content"] = json!(rules.replacen(ENVELOPE_RULE, SPLIT_RULE, 1));
            body["tools"] = split_tools(&schema)?;
            body["tool_choice"] = json!("required");
            body["parallel_tool_calls"] = json!(false);
        } else if model == MODEL {
            body["tools"] = json!([{"type":"function","function":{
                "name":"garageaid_response",
                "description":"Return GarageAid's answer or requested app action.",
                "strict":true,
                "parameters":schema
            }}]);
            body["tool_choice"] =
                json!({"type":"function","function":{"name":"garageaid_response"}});
        } else {
            // Pro's forced function responses can violate the encoded argument
            // shape. Use explicit JSON output, with the same complete local
            // envelope validation and tool authorization; never retry/fallback.
            body["response_format"] = json!({"type":"json_object"});
            body["messages"][0]["content"] = json!(format!(
                "{}\nJSON examples: {{\"answer\":\"Four\",\"tool\":\"none\",\"arguments\":\"{{}}\"}}; {{\"answer\":\"\",\"tool\":\"capture.video_start\",\"arguments\":\"{{}}\"}}. No other fields, null, or Markdown.",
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
            eprintln!("GarageAid: DeepSeek returned HTTP {}", response.status());
            return Err(failed());
        }
        let bytes = model_output::read(response).await.map_err(|_| failed())?;
        let parsed = if split {
            parse_split(&bytes)
        } else if model == MODEL {
            parse(&bytes)
        } else {
            parse_json(&bytes)
        };
        if parsed.is_err() {
            eprintln!("GarageAid: DeepSeek returned an invalid structured response");
        }
        parsed
    };
    timeout(config.codex_timeout, operation)
        .await
        .map_err(|_| {
            ApiError::new(
                StatusCode::GATEWAY_TIMEOUT,
                "agent_timeout",
                "GarageAid timed out. Repeat your question",
            )
        })?
}

fn split_tools(schema: &Value) -> Result<Value, ApiError> {
    let actions = schema["properties"]["tool"]["enum"]
        .as_array()
        .ok_or_else(failed)?
        .iter()
        .filter(|v| *v != "none")
        .cloned()
        .collect::<Vec<_>>();
    Ok(json!([
        {"type":"function","function":{"name":"garageaid_answer","description":"Answer the user when no app action is needed.","strict":true,
            "parameters":{"type":"object","properties":{"answer":{"type":"string"}},"required":["answer"],"additionalProperties":false}}},
        {"type":"function","function":{"name":"garageaid_action","description":"Request one app action.","strict":true,
            "parameters":{"type":"object","properties":{"tool":{"type":"string","enum":actions},"arguments":{"type":"string"}},"required":["tool","arguments"],"additionalProperties":false}}}
    ]))
}

fn parse_split(bytes: &[u8]) -> Result<String, ApiError> {
    #[derive(Deserialize)]
    #[serde(deny_unknown_fields)]
    struct Answer {
        answer: String,
    }
    #[derive(Deserialize)]
    #[serde(deny_unknown_fields)]
    struct Action {
        tool: String,
        arguments: String,
    }
    let function = response_function(bytes)?;
    let raw = function["arguments"].as_str().ok_or_else(failed)?;
    let output = match function["name"].as_str() {
        Some("garageaid_answer") => {
            let answer: Answer = serde_json::from_str(raw).map_err(|_| failed())?;
            json!({"answer":answer.answer,"tool":"none","arguments":"{}"})
        }
        Some("garageaid_action") => {
            let action: Action = serde_json::from_str(raw).map_err(|_| failed())?;
            if action.tool == "none" {
                return Err(failed());
            }
            json!({"answer":"","tool":action.tool,"arguments":action.arguments})
        }
        _ => return Err(failed()),
    };
    model_output::validate(&output.to_string()).map_err(|_| failed())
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
    let function = response_function(bytes)?;
    if function["name"] != "garageaid_response" {
        return Err(failed());
    }
    model_output::validate(function["arguments"].as_str().ok_or_else(failed)?).map_err(|_| failed())
}

fn response_function(bytes: &[u8]) -> Result<Value, ApiError> {
    let result: Value = serde_json::from_slice(bytes).map_err(|_| failed())?;
    let choices = result["choices"].as_array().ok_or_else(failed)?;
    if choices.len() != 1 || choices[0]["index"] != 0 || choices[0]["finish_reason"] != "tool_calls"
    {
        eprintln!("GarageAid: DeepSeek: incomplete or ambiguous function result");
        return Err(failed());
    }
    let message = &choices[0]["message"];
    if message["role"] != "assistant"
        || !(message["content"].is_null() || message["content"] == "")
        || message
            .get("refusal")
            .is_some_and(|value| !value.is_null() && value != "")
    {
        eprintln!("GarageAid: DeepSeek: text outside a function or refusal");
        return Err(failed());
    }
    let calls = message["tool_calls"].as_array().ok_or_else(failed)?;
    if calls.len() != 1
        || calls[0]["type"] != "function"
        || calls[0]["id"].as_str().is_none_or(|id| id.is_empty())
    {
        eprintln!("GarageAid: DeepSeek: invalid function list");
        return Err(failed());
    }
    let raw = calls[0]["function"]["arguments"]
        .as_str()
        .ok_or_else(failed)?;
    if raw.len() > 64 * 1024 {
        return Err(failed());
    }
    Ok(calls[0]["function"].clone())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn split_result(name: &str, raw: &str) -> Value {
        let mut value = result(json!({}));
        value["choices"][0]["message"]["tool_calls"][0]["function"] =
            json!({"name":name,"arguments":raw});
        value
    }

    #[test]
    fn split_functions_preserve_all_actions_and_reject_partial_or_invalid_output() {
        assert_eq!(
            include_str!("garageaid_instructions.txt")
                .matches(ENVELOPE_RULE)
                .count(),
            1
        );
        let workshop = json!({"device_context":{"app_ui":{"view":"WORKSHOP"},"capabilities":{"workshop":true,"agent_status":true}}});
        let tools =
            split_tools(&model_output::schema_for_prompt(&workshop.to_string()).unwrap()).unwrap();
        assert_eq!(tools.as_array().unwrap().len(), 2);
        let mut actions: Vec<Value> = serde_json::from_str::<Value>(include_str!(
            "answer_schema.json"
        ))
        .unwrap()["properties"]["tool"]["enum"]
            .as_array()
            .unwrap()
            .clone();
        actions.retain(|v| v != "none");
        assert_eq!(
            tools[1]["function"]["parameters"]["properties"]["tool"]["enum"],
            json!(actions)
        );
        for (name, raw, tool) in [
            ("garageaid_answer", r#"{"answer":"Four"}"#, "none"),
            (
                "garageaid_action",
                r#"{"tool":"capture.photo","arguments":"{}"}"#,
                "capture.photo",
            ),
            (
                "garageaid_action",
                r#"{"tool":"sessions.search","arguments":"{\"query\":\"alternator\"}"}"#,
                "sessions.search",
            ),
        ] {
            let output = parse_split(split_result(name, raw).to_string().as_bytes()).unwrap();
            assert_eq!(
                serde_json::from_str::<Value>(&output).unwrap()["tool"],
                tool
            );
        }
        for (name, raw) in [
            (
                "garageaid_response",
                r#"{"answer":"ok","tool":"none","arguments":"{}"}"#,
            ),
            ("garageaid_answer", r#"{"answer":null}"#),
            ("garageaid_answer", r#"{"answer":"a","answer":"b"}"#),
            (
                "garageaid_answer",
                r#"{"answer":"ok","tool":"capture.photo"}"#,
            ),
            ("garageaid_action", r#"{"tool":"none","arguments":"{}"}"#),
            ("garageaid_action", r#"{"tool":"shell","arguments":"{}"}"#),
            (
                "garageaid_action",
                r#"{"tool":"capture.photo","arguments":"[]"}"#,
            ),
            (
                "garageaid_action",
                r#"{"tool":"capture.photo","arguments":{}}"#,
            ),
            (
                "garageaid_action",
                r#"{"tool":"capture.photo","arguments":"{}","answer":"ok"}"#,
            ),
        ] {
            assert!(
                parse_split(split_result(name, raw).to_string().as_bytes()).is_err(),
                "{name}: {raw}"
            );
        }
        let good = split_result("garageaid_answer", r#"{"answer":"Four"}"#);
        for reason in ["stop", "length", "content_filter"] {
            let mut bad = good.clone();
            bad["choices"][0]["finish_reason"] = json!(reason);
            assert!(parse_split(bad.to_string().as_bytes()).is_err());
        }
        let mut mixed = good.clone();
        mixed["choices"][0]["message"]["content"] = json!("outside function");
        assert!(parse_split(mixed.to_string().as_bytes()).is_err());
        let mut duplicate = good.clone();
        duplicate["choices"][0]["message"]["tool_calls"]
            .as_array_mut()
            .unwrap()
            .push(good["choices"][0]["message"]["tool_calls"][0].clone());
        assert!(parse_split(duplicate.to_string().as_bytes()).is_err());
        assert!(parse_split(b"{\"choices\":[").is_err());
    }

    fn result(output: Value) -> Value {
        json!({"choices":[{"index":0,"finish_reason":"tool_calls","message":{
            "role":"assistant","content":null,"tool_calls":[{"id":"call-fixture","type":"function",
            "function":{"name":"garageaid_response","arguments":output.to_string()}}]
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
    fn accepts_only_one_complete_validated_garageaid_envelope() {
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
