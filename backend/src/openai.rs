//! Stateless Responses API turns with typed native app functions. Results map
//! to the common envelope; application history and Rust authorization still own
//! all context and side effects.
use super::*;
use base64::{Engine, prelude::BASE64_STANDARD};
use serde_json::{Value, json};

pub(super) const MODEL: &str = "gpt-5.4-mini";

fn failed() -> ApiError {
    ApiError::new(
        StatusCode::BAD_GATEWAY,
        "agent_failed",
        "GarageAid could not answer. Check the server API key, model, and OpenAI API access",
    )
}

pub(super) async fn run(
    state: &AppState,
    config: &Config,
    prompt: &str,
    images: &[Vec<u8>],
) -> Result<String, ApiError> {
    let ConversationProvider::OpenAi {
        api_key,
        endpoint,
        model,
        service_tier,
    } = &config.conversation_provider
    else {
        return Err(failed());
    };
    if !model_output::valid_model(model, "gpt-")
        || !["fast", "default"].contains(&service_tier.as_str())
    {
        return Err(failed());
    }
    timeout(config.codex_timeout, async {
        let mut input = vec![json!({"type":"input_text","text":prompt})];
        for image in images {
            input.push(json!({"type":"input_image","image_url":format!("data:image/jpeg;base64,{}",BASE64_STANDARD.encode(image)),"detail":"auto"}));
        }
        let mut body = json!({
            "model":model,"service_tier":service_tier,"instructions":instructions()?,
            "input":[{"role":"user","content":input}],"store":false,"stream":false,
            "max_output_tokens":8192,"parallel_tool_calls":false,
            "tools":tools(prompt)?,"tool_choice":"required"
        });
        // GPT-4.1 has no reasoning parameter. Explicitly configured GPT-5/6
        // models must accept none; failures never silently increase effort.
        if model.starts_with("gpt-5") || model.starts_with("gpt-6") {
            body["reasoning"] = json!({"effort":"none"});
        }
        let response = state.client.post(endpoint).bearer_auth(api_key).json(&body).send().await.map_err(|_|failed())?;
        if response.status() != StatusCode::OK {
            eprintln!("GarageAid: OpenAI API returned HTTP {}",response.status());
            return Err(failed());
        }
        let bytes = model_output::read(response).await.map_err(|_|failed())?;
        parse(&bytes)
    }).await.map_err(|_|ApiError::new(StatusCode::GATEWAY_TIMEOUT,"agent_timeout","GarageAid timed out. Repeat your question"))?
}

#[derive(Deserialize)]
struct Response {
    status: String,
    output: Vec<Output>,
    #[serde(default)]
    error: Option<Value>,
    #[serde(default)]
    incomplete_details: Option<Value>,
}

#[derive(Deserialize)]
#[serde(tag = "type")]
enum Output {
    #[serde(rename = "function_call")]
    FunctionCall {
        name: String,
        status: String,
        arguments: String,
        call_id: String,
    },
    #[serde(rename = "reasoning")]
    Reasoning,
}

fn parse(bytes: &[u8]) -> Result<String, ApiError> {
    let response: Response = serde_json::from_slice(bytes).map_err(|_| failed())?;
    if response.status != "completed"
        || response.error.is_some()
        || response.incomplete_details.is_some()
    {
        return Err(failed());
    }
    let mut answer = None;
    for item in response.output {
        match item {
            Output::FunctionCall {
                name,
                status,
                arguments,
                call_id,
            } => {
                if answer.is_some()
                    || status != "completed"
                    || call_id.is_empty()
                    || call_id.len() > 256
                {
                    return Err(failed());
                }
                answer = Some(convert(&name, &arguments)?);
            }
            Output::Reasoning => {}
        }
    }
    answer.ok_or_else(failed)
}

fn registry() -> Result<Vec<Value>, ApiError> {
    serde_json::from_str(include_str!("openai_tools.json")).map_err(|_| failed())
}

fn instructions() -> Result<String, ApiError> {
    let mut rules = include_str!("garageaid_instructions.txt").to_owned();
    let directive = "Use only JSON with this schema: answer, tool (none for an answer), arguments (a JSON object encoded as a string).";
    if rules.matches(directive).count() != 1 {
        return Err(failed());
    }
    rules = rules.replace(directive,"For an answer without an action call garageaid_answer(answer). For an action call the appropriate function with its typed parameters.");
    let start = rules
        .find("For capture.photo, capture.video_start and capture.video_stop, arguments")
        .ok_or_else(failed)?;
    let end = start + rules[start..].find("Video tools").ok_or_else(failed)?;
    rules.replace_range(start..end, "Capture tools take no parameters. ");
    rules = rules.replace(
        "configuration.propose(settings)",
        "configuration.propose(settings_json)",
    );
    for entry in registry()? {
        if entry["tool"] != "none" {
            rules = rules.replace(
                entry["tool"].as_str().ok_or_else(failed)?,
                entry["function"]["name"].as_str().ok_or_else(failed)?,
            );
        }
    }
    Ok(rules)
}

pub(super) fn tools(prompt: &str) -> Result<Vec<Value>, ApiError> {
    let data: Value = serde_json::from_str(prompt).map_err(|_| failed())?;
    Ok(registry()?
        .into_iter()
        .filter(|entry| {
            if entry["tool"]
                .as_str()
                .is_some_and(|name| name.starts_with("diagnostics.") || name.starts_with("knowledge."))
                && data["configuration_dialog"] == true
            {
                return false;
            }
            if data["device_context"]["setup_guide"] == true && entry["tool"] != "none" {
                return false;
            }
            if data["device_context"]["obd_guide_only"] == true
                && entry["tool"] != "none"
                && entry["tool"] != "obd.guide"
            {
                return false;
            }
            if entry["tool"] == "obd.pair" && data["device_context"]["obd"]["guide"].is_object() {
                return false;
            }
            if entry["tool"] == "workshop.query" && !model_output::workshop_available(&data["device_context"]) {
                return false;
            }
            let capability = match entry["tool"].as_str() {
                Some("agent.status") => Some("agent_status"),
                Some("app.ui") => Some("ui_filesystem"),
                Some("app.navigate" | "vehicles.list" | "vehicles.draft" | "vehicles.save" | "vehicles.select" | "workshop.query") => Some("workbench"),
                Some("knowledge.query" | "knowledge.report") => Some("car_knowledge"),
                Some("obd.guide") => Some("obd_guide"),
                Some("obd.status" | "obd.setup" | "obd.pair") => Some("obd"),
                Some("obd.read" | "obd.monitor" | "obd.present") => Some("obd_telemetry"),
                Some("obd.query") => Some("obd_evidence"),
                Some("cameras.list" | "cameras.inspect" | "cameras.select") => Some("cameras"),
                Some("capture.photo") => Some("capture_photo"),
                Some("media.view_photo") => Some("view_photo"),
                Some("capture.video_start") => Some("video_start"),
                Some("capture.video_stop") => Some("video_stop"),
                _ => None,
            };
            capability.is_none_or(|cap| {
                data["device_context"]["capabilities"][cap] == true
                    && (cap == "obd" || cap == "obd_guide" || data["configuration_dialog"] != true)
            })
        })
        .map(|entry| {
            let mut function = entry["function"].clone();
            if entry["tool"] == "app.navigate" {
                function["parameters"]["properties"]["destination"]["enum"].as_array_mut().unwrap()
                    .retain(|destination| destination.as_str().is_some_and(|destination|
                        model_output::destination_available(&data["device_context"], destination)));
            }
            if entry["tool"] == "obd.present" {
                let capabilities = &data["device_context"]["capabilities"];
                if capabilities["obd_evidence"] != true {
                    function["parameters"]["properties"].as_object_mut().unwrap().remove("focus");
                    function["parameters"]["required"].as_array_mut().unwrap().retain(|field| field != "focus");
                    function["description"] = json!("Display an existing OBD session as a native graph, table or summary. No new reading or upload.");
                    function["parameters"]["properties"]["requests"]["type"] = json!("array");
                } else if capabilities["obd_metric_panels"] != true {
                    remove_panel_argument(&mut function["parameters"]["properties"]["focus"]);
                    function["description"] = json!("Display saved native OBD evidence with a lens, history, sample and comparison.");
                }
            }
            function
        })
        .collect())
}

fn remove_panel_argument(focus: &mut Value) {
    focus["properties"]
        .as_object_mut()
        .unwrap()
        .remove("panel_id");
    focus["required"]
        .as_array_mut()
        .unwrap()
        .retain(|field| field != "panel_id");
}

// Reject duplicate outer keys before Value would keep the last value.
// The module function also validates its typed nested discovery objects.
struct Arguments(serde_json::Map<String, Value>);
impl<'de> Deserialize<'de> for Arguments {
    fn deserialize<D: serde::Deserializer<'de>>(deserializer: D) -> Result<Self, D::Error> {
        struct Visitor;
        impl<'de> serde::de::Visitor<'de> for Visitor {
            type Value = Arguments;
            fn expecting(&self, f: &mut std::fmt::Formatter) -> std::fmt::Result {
                f.write_str("unique argument object")
            }
            fn visit_map<M: serde::de::MapAccess<'de>>(
                self,
                mut map: M,
            ) -> Result<Self::Value, M::Error> {
                let mut result = serde_json::Map::new();
                while let Some((key, value)) = map.next_entry::<String, Value>()? {
                    if result.insert(key, value).is_some() {
                        return Err(serde::de::Error::custom("duplicate argument"));
                    }
                }
                Ok(Arguments(result))
            }
        }
        deserializer.deserialize_map(Visitor)
    }
}

fn convert(name: &str, raw: &str) -> Result<String, ApiError> {
    if raw.len() > 32_000 {
        return Err(failed());
    }
    let entry = registry()?
        .into_iter()
        .find(|e| e["function"]["name"] == name)
        .ok_or_else(failed)?;
    if entry["tool"] == "diagnostics.module_reads" && !module_reads::valid_argument_structure(raw) {
        return Err(failed());
    }
    let Arguments(mut arguments) = serde_json::from_str(raw).map_err(|_| failed())?;
    // Older phones are deliberately offered the original three-field presentation schema.
    if entry["tool"] == "obd.present" && !arguments.contains_key("focus") {
        arguments.insert("focus".to_owned(), Value::Null);
    }
    let properties = entry["function"]["parameters"]["properties"]
        .as_object()
        .ok_or_else(failed)?;
    if arguments.len() != properties.len() {
        return Err(failed());
    }
    for (key, spec) in properties {
        let value = arguments.get(key).ok_or_else(failed)?;
        if spec["enum"]
            .as_array()
            .is_some_and(|choices| !choices.contains(value))
        {
            return Err(failed());
        }
        let kind = if let Some(kind) = spec["type"].as_str() {
            kind
        } else {
            let types = spec["type"].as_array().ok_or_else(failed)?;
            if types.len() != 2 || types[1] != "null" {
                return Err(failed());
            }
            if value.is_null() {
                continue;
            }
            types[0].as_str().ok_or_else(failed)?
        };
        let length = match kind {
            "boolean" => {
                if !value.is_boolean() {
                    return Err(failed());
                }
                continue;
            }
            "string" => {
                let text = value.as_str().ok_or_else(failed)?;
                if let Some(pattern) = spec["pattern"].as_str()
                    && (pattern != "^(?:[0-9A-Fa-f]{2})+$"
                        || text.is_empty()
                        || !text.len().is_multiple_of(2)
                        || !text.bytes().all(|b| b.is_ascii_hexdigit()))
                {
                    return Err(failed());
                }
                text.chars().count()
            }
            "integer" => {
                let number = value.as_i64().ok_or_else(failed)?;
                if spec["minimum"].as_i64().is_some_and(|min| number < min)
                    || spec["maximum"].as_i64().is_some_and(|max| number > max)
                {
                    return Err(failed());
                }
                continue;
            }
            "array" => {
                let items = value.as_array().ok_or_else(failed)?;
                if spec["items"]["type"] == "object" {
                    for item in items {
                        validate_object_item(item, &spec["items"])?;
                    }
                } else if items.iter().any(|x| !x.is_string()) {
                    return Err(failed());
                }
                items.len()
            }
            "object" => {
                if entry["tool"] == "obd.present"
                    && key == "focus"
                    && value.get("panel_id").is_none()
                {
                    // Older clients receive the same focus schema without the panel field.
                    let mut legacy = spec.clone();
                    remove_panel_argument(&mut legacy);
                    validate_object_item(value, &legacy)?;
                } else {
                    validate_object_item(value, spec)?;
                }
                continue;
            }
            _ => return Err(failed()),
        };
        for limit in ["minLength", "minItems"] {
            if spec[limit]
                .as_u64()
                .is_some_and(|min| length < min as usize)
            {
                return Err(failed());
            }
        }
        for limit in ["maxLength", "maxItems"] {
            if spec[limit]
                .as_u64()
                .is_some_and(|max| length > max as usize)
            {
                return Err(failed());
            }
        }
    }
    let tool = entry["tool"].as_str().ok_or_else(failed)?;
    let envelope = if tool == "none" {
        json!({"answer":arguments["answer"],"tool":"none","arguments":"{}"})
    } else {
        let args = if tool == "configuration.propose" {
            let settings: Value =
                serde_json::from_str(arguments["settings_json"].as_str().ok_or_else(failed)?)
                    .map_err(|_| failed())?;
            if !settings.is_object() {
                return Err(failed());
            }
            json!({"settings":settings})
        } else {
            Value::Object(arguments)
        };
        json!({"answer":"","tool":tool,"arguments":args.to_string()})
    };
    model_output::validate(&envelope.to_string()).map_err(|_| failed())
}

fn validate_object_item(value: &Value, spec: &Value) -> Result<(), ApiError> {
    let fields = value.as_object().ok_or_else(failed)?;
    let properties = spec["properties"].as_object().ok_or_else(failed)?;
    if spec["additionalProperties"] != false || fields.len() != properties.len() {
        return Err(failed());
    }
    for (key, field) in properties {
        let value = fields.get(key).ok_or_else(failed)?;
        if field["enum"]
            .as_array()
            .is_some_and(|choices| !choices.contains(value))
        {
            return Err(failed());
        }
        let kind = if let Some(kind) = field["type"].as_str() {
            kind
        } else {
            let types = field["type"].as_array().ok_or_else(failed)?;
            if types.len() != 2 || types[1] != "null" {
                return Err(failed());
            }
            if value.is_null() {
                continue;
            }
            types[0].as_str().ok_or_else(failed)?
        };
        match Some(kind) {
            Some("string") => {
                let text = value.as_str().ok_or_else(failed)?;
                let length = text.chars().count();
                if field["minLength"]
                    .as_u64()
                    .is_some_and(|n| length < n as usize)
                    || field["maxLength"]
                        .as_u64()
                        .is_some_and(|n| length > n as usize)
                {
                    return Err(failed());
                }
            }
            Some("integer") => {
                let number = value.as_i64().ok_or_else(failed)?;
                if field["minimum"].as_i64().is_some_and(|n| number < n)
                    || field["maximum"].as_i64().is_some_and(|n| number > n)
                {
                    return Err(failed());
                }
            }
            _ => return Err(failed()),
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn evidence_focus_converts_typed_nullable_fields_and_legacy_presentations() {
        let legacy = json!({"session_id":"","requests":[],"format":"table"});
        assert!(convert("obd_present", &legacy.to_string()).is_ok());
        let mut current = legacy.clone();
        current["requests"] = Value::Null;
        current["focus"] = json!({"lens":"READINESS","audience":"owner","before_seq":0,"selected_seq":null,"comparison_session":null});
        let converted: Value =
            serde_json::from_str(&convert("obd_present", &current.to_string()).unwrap()).unwrap();
        let args: Value = serde_json::from_str(converted["arguments"].as_str().unwrap()).unwrap();
        assert_eq!(args, current);
        let mut panel = current.clone();
        panel["focus"]["panel_id"] = json!("FUEL");
        assert!(convert("obd_present", &panel.to_string()).is_ok());
        for (key, value) in [
            ("lens", json!("other")),
            ("audience", json!(true)),
            ("before_seq", json!(-1)),
            ("selected_seq", json!(1.5)),
            ("unknown", json!("field")),
        ] {
            let mut invalid = current.clone();
            invalid["focus"][key] = value;
            assert!(
                convert("obd_present", &invalid.to_string()).is_err(),
                "{invalid}"
            );
        }
    }
    #[test]
    fn evidence_tools_require_new_client_capability_and_keep_legacy_presentation() {
        let mut prompt = json!({"device_context":{"capabilities":{"obd_telemetry":true}}});
        let legacy = tools(&prompt.to_string()).unwrap();
        assert!(!legacy.iter().any(|tool| tool["name"] == "obd_query"));
        let present = legacy
            .iter()
            .find(|tool| tool["name"] == "obd_present")
            .unwrap();
        assert!(present["parameters"]["properties"].get("focus").is_none());
        assert_eq!(
            present["parameters"]["properties"]["requests"]["type"],
            "array"
        );
        prompt["device_context"]["capabilities"]["obd_evidence"] = json!(true);
        let current = tools(&prompt.to_string()).unwrap();
        assert!(current.iter().any(|tool| tool["name"] == "obd_query"));
        let focus = &current
            .iter()
            .find(|tool| tool["name"] == "obd_present")
            .unwrap()["parameters"]["properties"]["focus"];
        assert!(focus.is_object());
        assert!(focus["properties"].get("panel_id").is_none());
        prompt["device_context"]["capabilities"]["obd_metric_panels"] = json!(true);
        let current = tools(&prompt.to_string()).unwrap();
        let focus = &current
            .iter()
            .find(|tool| tool["name"] == "obd_present")
            .unwrap()["parameters"]["properties"]["focus"];
        assert_eq!(
            focus["properties"]["panel_id"]["type"],
            json!(["string", "null"])
        );
        prompt["configuration_dialog"] = json!(true);
        assert!(
            !tools(&prompt.to_string())
                .unwrap()
                .iter()
                .any(|tool| ["obd_query", "obd_present"].contains(&tool["name"].as_str().unwrap()))
        );
    }
    #[test]
    fn workshop_tools_and_legacy_destinations_follow_the_device_view() {
        let mut prompt = json!({"device_context": {
            "capabilities": {"workbench": true, "workshop": true},
            "app_ui": {"view": "PERSONAL", "destinations": ["home", "vehicles"]}
        }});
        for workshop in [false, true] {
            if workshop {
                prompt["device_context"]["app_ui"] = json!({"view": "WORKSHOP", "destinations": ["home", "vehicles", "clients", "worklog"]});
            }
            let input = prompt.to_string();
            let declared = tools(&input).unwrap();
            assert_eq!(
                declared.iter().any(|tool| tool["name"] == "workshop_query"),
                workshop
            );
            let navigate = declared
                .iter()
                .find(|tool| tool["name"] == "app_navigate")
                .unwrap();
            let destinations = navigate["parameters"]["properties"]["destination"]["enum"]
                .as_array()
                .unwrap();
            assert!(destinations.contains(&json!("vehicles")));
            assert_eq!(destinations.contains(&json!("clients")), workshop);
            assert_eq!(destinations.contains(&json!("worklog")), workshop);
            let schema = model_output::schema_for_prompt(&input).unwrap();
            assert_eq!(
                schema["properties"]["tool"]["enum"]
                    .as_array()
                    .unwrap()
                    .contains(&json!("workshop.query")),
                workshop
            );
        }
    }

    #[test]
    fn native_registry_preserves_every_app_tool_and_validates_parameters() {
        let entries = registry().unwrap();
        let schema: Value = serde_json::from_str(include_str!("answer_schema.json")).unwrap();
        let expected: std::collections::HashSet<_> = schema["properties"]["tool"]["enum"]
            .as_array()
            .unwrap()
            .iter()
            .map(|x| x.as_str().unwrap())
            .collect();
        let actual: std::collections::HashSet<_> = entries
            .iter()
            .map(|x| x["tool"].as_str().unwrap())
            .collect();
        assert_eq!(expected, actual);
        assert_eq!(expected.len(), entries.len());
        let mut names = std::collections::HashSet::new();
        for entry in &entries {
            let function = &entry["function"];
            let name = function["name"].as_str().unwrap();
            assert!(names.insert(name));
            assert_eq!(function["strict"], true);
            assert_eq!(function["parameters"]["additionalProperties"], false);
            let properties = function["parameters"]["properties"].as_object().unwrap();
            let required: std::collections::HashSet<_> = function["parameters"]["required"]
                .as_array()
                .unwrap()
                .iter()
                .map(|x| x.as_str().unwrap())
                .collect();
            assert_eq!(
                properties
                    .keys()
                    .map(String::as_str)
                    .collect::<std::collections::HashSet<_>>(),
                required
            );
            let args: serde_json::Map<String, Value> = properties
                .iter()
                .map(|(key, spec)| {
                    let value = if spec["type"].is_array() {
                        Value::Null
                    } else {
                        match spec["type"].as_str().unwrap() {
                            "boolean" => json!(false),
                            "array" => json!(["11111111-1111-4111-8111-111111111111"]),
                            "integer" => spec["minimum"].clone(),
                            "string" if key == "capture_id" => json!("0".repeat(64)),
                            "string" if key == "vin" => json!("123456789ABCDEFGH"),
                            "string" => json!(if key == "settings_json" {
                                "{\"answer_style\":\"brief\"}"
                            } else if key == "year" {
                                "2000"
                            } else if let Some(value) =
                                spec["enum"].as_array().and_then(|values| values.first())
                            {
                                value.as_str().unwrap()
                            } else {
                                "fixture"
                            }),
                            _ => panic!("unsupported native schema"),
                        }
                    };
                    (key.clone(), value)
                })
                .collect();
            let converted: Value =
                serde_json::from_str(&convert(name, &Value::Object(args).to_string()).unwrap())
                    .unwrap();
            assert_eq!(converted["tool"], entry["tool"]);
            if entry["tool"] == "configuration.propose" {
                assert_eq!(
                    serde_json::from_str::<Value>(converted["arguments"].as_str().unwrap())
                        .unwrap(),
                    json!({"settings":{"answer_style":"brief"}})
                );
            }
        }
        let diagnostics = entries
            .iter()
            .find(|e| e["tool"] == "diagnostics.query")
            .unwrap();
        assert!(
            diagnostics["function"]["parameters"]["properties"]["operation"]["enum"]
                .as_array()
                .unwrap()
                .contains(&json!("coverage_card"))
        );
        let coverage: Value = serde_json::from_str(&convert("diagnostics_query",
            &json!({"operation":"coverage_card","query":"","dataset":"Ford-F-150","year":"2000"}).to_string()).unwrap()).unwrap();
        assert_eq!(coverage["tool"], "diagnostics.query");
        assert!(
            diagnostics["function"]["parameters"]["properties"]["operation"]["enum"]
                .as_array()
                .unwrap()
                .contains(&json!("phone_captures"))
        );
        assert!(
            convert(
                "diagnostics_query",
                &json!({"operation":"phone_captures","query":"","dataset":"","year":""})
                    .to_string()
            )
            .is_ok()
        );
        for (name, args) in [
            ("sessions_search", "{\"id\":\"wrong-key\"}"),
            ("capture_photo", "{\"extra\":1}"),
            ("garageaid_answer", "{\"answer\":null}"),
            ("sessions_delete_preview", "{\"ids\":[4]}"),
            ("configuration_propose", "{\"settings_json\":\"[]\"}"),
            ("sessions_search", "{\"query\":\"a\",\"query\":\"b\"}"),
            (
                "diagnostics_query",
                "{\"operation\":\"flash\",\"query\":\"\",\"dataset\":\"\",\"year\":\"\"}",
            ),
        ] {
            assert!(convert(name, args).is_err(), "{name}");
        }
        assert!(convert("not_a_tool", "{}").is_err());
    }
    #[test]
    fn capability_filter_and_native_instructions_do_not_enable_disabled_capture() {
        let disabled=tools(&json!({"device_context":{"capabilities":{"capture_photo":false,"video_start":false,"video_stop":false}}}).to_string()).unwrap();
        assert!(
            disabled
                .iter()
                .all(|x| !x["name"].as_str().unwrap().starts_with("capture_"))
        );
        let enabled =
            tools(&json!({"device_context":{"capabilities":{"capture_photo":true}}}).to_string())
                .unwrap();
        assert!(enabled.iter().any(|x| x["name"] == "capture_photo"));
        assert!(enabled.iter().all(|x| x["name"] != "media_view_photo"));
        let reading = tools(
            &json!({"device_context":{"capabilities":{"view_photo":true,"capture_photo":false}}})
                .to_string(),
        )
        .unwrap();
        assert!(reading.iter().any(|x| x["name"] == "media_view_photo"));
        assert!(reading.iter().all(|x| x["name"] != "capture_photo"));
        let configuration=tools(&json!({"configuration_dialog":true,"device_context":{"capabilities":{"capture_photo":true}}}).to_string()).unwrap();
        assert!(
            configuration
                .iter()
                .all(|x| !x["name"].as_str().unwrap().starts_with("capture_"))
        );
        let configuration = tools(
            &json!({"configuration_dialog":true,"device_context":{"capabilities":{"view_photo":true}}})
                .to_string(),
        )
        .unwrap();
        assert!(
            configuration
                .iter()
                .all(|x| x["name"] != "media_view_photo")
        );
        assert!(
            configuration
                .iter()
                .all(|x| !x["name"].as_str().unwrap().starts_with("diagnostics_"))
        );
        let rules = instructions().unwrap();
        assert!(rules.contains("sessions_search(query)"));
        assert!(rules.contains("configuration_propose(settings_json)"));
        assert!(rules.contains("Deletion always requires preview first"));
        assert!(!rules.contains("Use only JSON with this schema"));
    }
    #[test]
    fn retired_vin_scanner_tool_is_never_advertised() {
        for context in [
            json!({}),
            json!({"device_context":{"capabilities":{"vin_scanner":true,"ui_filesystem":true}}}),
        ] {
            assert!(
                tools(&context.to_string())
                    .unwrap()
                    .iter()
                    .all(|tool| tool["name"] != "vehicles_scan_vin")
            );
        }
    }
    #[test]
    fn obd_tools_require_capability_and_are_hidden_in_read_only_guides() {
        for context in [
            json!({}),
            json!({"device_context":{"capabilities":{"obd":false}}}),
            json!({"device_context":{"setup_guide":true,"capabilities":{"obd":true}}}),
        ] {
            assert!(
                tools(&context.to_string())
                    .unwrap()
                    .iter()
                    .all(|tool| !tool["name"].as_str().unwrap().starts_with("obd_"))
            );
        }
        for configuration in [false, true] {
            let enabled = tools(&json!({"configuration_dialog":configuration,"device_context":{"capabilities":{"obd":true}}}).to_string()).unwrap();
            for name in ["obd_status", "obd_setup", "obd_pair"] {
                assert!(enabled.iter().any(|tool| tool["name"] == name));
            }
        }
    }
    #[test]
    fn dongle_guide_only_exposes_its_page_tool_with_explicit_capability() {
        let enabled = tools(&json!({"configuration_dialog":true,"device_context":{"obd_guide_only":true,"capabilities":{"obd_guide":true,"obd":true,"cameras":true}}}).to_string()).unwrap();
        let names: Vec<_> = enabled
            .iter()
            .map(|tool| tool["name"].as_str().unwrap())
            .collect();
        assert_eq!(names.len(), 2);
        assert!(names.contains(&"obd_guide") && names.contains(&"garageaid_answer"));
        let active = tools(&json!({"device_context":{"obd":{"guide":{"page":"PAIR"}},"capabilities":{"obd":true,"obd_guide":true}}}).to_string()).unwrap();
        assert!(active.iter().all(|tool| tool["name"] != "obd_pair"));
        assert!(active.iter().any(|tool| tool["name"] == "obd_guide"));
        for context in [
            json!({}),
            json!({"device_context":{"setup_guide":true,"capabilities":{"obd_guide":true}}}),
        ] {
            assert!(
                tools(&context.to_string())
                    .unwrap()
                    .iter()
                    .all(|tool| tool["name"] != "obd_guide")
            );
        }
        assert!(
            convert(
                "obd_guide",
                &json!({"token":"t","operation":"next","value":"","detail":""}).to_string()
            )
            .is_ok()
        );
        assert!(
            convert(
                "obd_guide",
                &json!({"token":"t","operation":"upload","value":"","detail":""}).to_string()
            )
            .is_err()
        );
    }
    #[test]
    fn native_toyota_tool_preserves_bounded_integers_and_nullable_fields() {
        let valid = json!({"operation":"decode","region":"NA","category_id":395,"did":4289,"definition_id":3625,
            "protocol":6,"application_response":"6210C17800","query":null,"limit":null});
        let envelope: Value =
            serde_json::from_str(&convert("diagnostics_toyota_did", &valid.to_string()).unwrap())
                .unwrap();
        assert_eq!(envelope["tool"], "diagnostics.toyota_did");
        let restored: Value =
            serde_json::from_str(envelope["arguments"].as_str().unwrap()).unwrap();
        assert_eq!(restored, valid);
        for (key, value) in [
            ("did", json!(65536)),
            ("did", json!(1.0)),
            ("did", json!(true)),
            ("category_id", json!(null)),
            ("category_id", json!(0)),
            ("limit", json!(21)),
            ("application_response", json!("0")),
            ("application_response", json!("62 10 C1")),
            ("application_response", json!("00".repeat(4099))),
            ("owner", json!("someone")),
            ("region", json!("US")),
        ] {
            let mut args = valid.clone();
            args[key] = value;
            assert!(
                convert("diagnostics_toyota_did", &args.to_string()).is_err(),
                "{key}"
            );
        }
        let duplicate = valid
            .to_string()
            .replacen("\"did\":4289", "\"did\":4289,\"did\":4289", 1);
        assert!(convert("diagnostics_toyota_did", &duplicate).is_err());
        let mut missing = valid;
        missing.as_object_mut().unwrap().remove("did");
        assert!(convert("diagnostics_toyota_did", &missing.to_string()).is_err());
    }
    #[test]
    fn module_discovery_arrays_validate_each_complete_object() {
        let proof = json!({"request":"228000","outcome":"reply","application_response":"62800001",
            "protocol":7,"transmit_id":"18DA53F1","response_ecu":"18DAF153"});
        let valid = json!({"operation":"decode","recipe_id":"honda_vcan_cansrs_dtcs","protocol":7,
            "transmit_id":"18DA53F1","response_ecu":"18DAF153","session_action":"none",
            "application_response":"5902FF80011308","outcome":"reply","prerequisites":[proof]});
        assert!(convert("diagnostics_module_reads", &valid.to_string()).is_ok());
        let duplicate = valid.to_string().replacen(
            "\"request\":\"228000\"",
            "\"request\":\"228000\",\"request\":\"222400\"",
            1,
        );
        assert!(convert("diagnostics_module_reads", &duplicate).is_err());
        for (key, value) in [
            ("protocol", json!(true)),
            ("protocol", json!(10)),
            ("request", json!("2280")),
            ("outcome", json!("invented")),
            ("application_response", json!("00".repeat(8193))),
            ("owner", json!("other")),
        ] {
            let mut bad = valid.clone();
            bad["prerequisites"][0][key] = value;
            assert!(
                convert("diagnostics_module_reads", &bad.to_string()).is_err(),
                "{key}"
            );
        }
        let mut missing = valid.clone();
        missing["prerequisites"][0]
            .as_object_mut()
            .unwrap()
            .remove("response_ecu");
        assert!(convert("diagnostics_module_reads", &missing.to_string()).is_err());
        let mut many = valid;
        many["prerequisites"] = json!(vec![proof; 17]);
        assert!(convert("diagnostics_module_reads", &many.to_string()).is_err());
    }

    #[test]
    fn only_one_complete_native_call_can_request_an_action() {
        let valid = json!({"status":"completed","error":null,"incomplete_details":null,"output":[{"type":"function_call","name":"capture_photo","status":"completed","arguments":"{}","call_id":"fixture-call"}]});
        assert_eq!(
            serde_json::from_str::<Value>(&parse(valid.to_string().as_bytes()).unwrap()).unwrap()["tool"],
            "capture.photo"
        );
        for status in ["incomplete", "in_progress", "failed", "cancelled"] {
            let mut bad = valid.clone();
            bad["status"] = json!(status);
            assert!(parse(bad.to_string().as_bytes()).is_err());
        }
        let mut bad = valid.clone();
        bad["output"]
            .as_array_mut()
            .unwrap()
            .push(valid["output"][0].clone());
        assert!(parse(bad.to_string().as_bytes()).is_err());
        for (key, value) in [
            ("name", json!("capture.photo")),
            ("status", json!("in_progress")),
            ("call_id", json!("")),
            ("arguments", json!("{\"owner\":\"someone\"}")),
        ] {
            let mut bad = valid.clone();
            bad["output"][0][key] = value;
            assert!(parse(bad.to_string().as_bytes()).is_err());
        }
        for item in [
            json!({"type":"message","role":"assistant","content":[{"type":"refusal","refusal":"no"}]}),
            json!({"type":"web_search_call"}),
        ] {
            let mut bad = valid.clone();
            bad["output"].as_array_mut().unwrap().push(item);
            assert!(parse(bad.to_string().as_bytes()).is_err());
        }
        for key in ["error", "incomplete_details"] {
            let mut bad = valid.clone();
            bad[key] = json!({"reason":"fixture"});
            assert!(parse(bad.to_string().as_bytes()).is_err());
        }
        let duplicate = valid.to_string().replace(
            "\"status\":\"completed\"",
            "\"status\":\"failed\",\"status\":\"completed\"",
        );
        assert!(parse(duplicate.as_bytes()).is_err());
    }
    #[test]
    fn ui_filesystem_is_exposed_only_to_capable_normal_clients_with_a_small_schema() {
        for context in [
            json!({}),
            json!({"configuration_dialog":true,"device_context":{"capabilities":{"ui_filesystem":true}}}),
            json!({"device_context":{"setup_guide":true,"capabilities":{"ui_filesystem":true}}}),
            json!({"device_context":{"obd_guide_only":true,"capabilities":{"ui_filesystem":true}}}),
        ] {
            assert!(
                tools(&context.to_string())
                    .unwrap()
                    .iter()
                    .all(|tool| tool["name"] != "app_ui")
            );
        }
        let enabled =
            tools(&json!({"device_context":{"capabilities":{"ui_filesystem":true}}}).to_string())
                .unwrap();
        let tool = enabled
            .iter()
            .find(|tool| tool["name"] == "app_ui")
            .unwrap();
        assert!(tool.to_string().len() < 3000);
        assert!(!tool.to_string().contains("Save car"));
        assert!(instructions().unwrap().contains("app_ui"));
    }
}
