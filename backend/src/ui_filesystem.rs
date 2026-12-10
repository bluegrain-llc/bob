//! Small provider-independent UI discovery contract. Native UI owns pages and widgets.
use crate::ApiError;
use axum::http::StatusCode;
use serde_json::Value;

fn invalid() -> ApiError {
    ApiError::new(
        StatusCode::BAD_REQUEST,
        "invalid_ui_tool",
        "Invalid UI discovery request. Refresh the UI and use its returned paths and revision.",
    )
}

/// Older unified provider calls may omit unused discovery fields. Never infer an
/// operation, path, action, revision, or an editable value from those omissions.
pub(crate) fn canonicalize(mut args: Value) -> Value {
    if let Some(object) = args.as_object_mut() {
        let editable = object.get("operation").and_then(Value::as_str) == Some("act")
            && !matches!(
                object.get("action").and_then(Value::as_str),
                Some("click" | "long_click")
            );
        for (key, value) in [
            ("query", serde_json::json!("")),
            ("search_by", serde_json::json!("both")),
            ("cursor", serde_json::json!("")),
            ("limit", serde_json::json!(20)),
            ("revision", serde_json::json!("")),
            ("action", serde_json::json!("")),
        ] {
            object.entry(key).or_insert(value);
        }
        if !editable {
            object.entry("value").or_insert(serde_json::json!(""));
        }
    }
    args
}

pub(crate) fn last_failure(results: &[Value]) -> Option<&Value> {
    let last = results.iter().rev().find(|entry| {
        entry["tool"] == "app.ui"
            && matches!(entry["operation"].as_str(), Some("open" | "point" | "act"))
    })?;
    let result = &last["result"];
    let confirmed = match last["operation"].as_str() {
        Some("open") => result["opened"] == true,
        Some("point") => result["highlighted"] == true,
        Some("act") => result["accepted"] == true,
        _ => false,
    };
    (!confirmed).then_some(result)
}

pub(crate) fn validate(args: &Value) -> Result<(), ApiError> {
    let object = args.as_object().ok_or_else(invalid)?;
    let fields = [
        "operation",
        "path",
        "query",
        "search_by",
        "cursor",
        "limit",
        "revision",
        "action",
        "value",
    ];
    if object.len() != fields.len() || !fields.iter().all(|key| object.contains_key(*key)) {
        return Err(invalid());
    }
    let string = |key: &str| args[key].as_str().ok_or_else(invalid);
    let operation = string("operation")?;
    let path = string("path")?;
    let query = string("query")?;
    let revision = string("revision")?;
    let action = string("action")?;
    let value = string("value")?;
    if !["list", "read", "search", "open", "point", "act"].contains(&operation)
        || !path.starts_with('/')
        || path.len() > 512
        || path.contains("//")
        || path.split('/').any(|part| matches!(part, "." | ".."))
        || path.chars().any(|c| c.is_control() || c == '\\')
        || query.len() > 200
        || (operation == "search" && query.trim().is_empty())
        || !["name", "description", "both"].contains(&string("search_by")?)
        || !string("cursor")?.bytes().all(|b| b.is_ascii_digit())
        || string("cursor")?.len() > 8
        || !args["limit"]
            .as_u64()
            .is_some_and(|n| (1..=50).contains(&n))
        || revision.len() > 128
        || (["point", "act"].contains(&operation) && revision.is_empty())
        || value.chars().count() > 4000
        || ![
            "",
            "click",
            "long_click",
            "set_text",
            "set_value",
            "scroll",
            "custom",
        ]
        .contains(&action)
        || (operation == "act" && action.is_empty())
        || (operation != "act" && (!action.is_empty() || !value.is_empty()))
        || (action == "scroll" && !["up", "down", "left", "right"].contains(&value))
        || (action == "set_value" && !value.parse::<f32>().is_ok_and(f32::is_finite))
    {
        return Err(invalid());
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;
    fn request() -> Value {
        json!({"operation":"list","path":"/","query":"","search_by":"both","cursor":"","limit":20,"revision":"","action":"","value":""})
    }
    #[test]
    fn discovery_is_bounded_and_actions_require_current_identity() {
        assert!(validate(&request()).is_ok());
        for path in [
            "../settings",
            "/cars/../settings",
            "/cars//save",
            "/cars\\save",
            "/cars\nsecret",
        ] {
            let mut r = request();
            r["path"] = json!(path);
            assert!(validate(&r).is_err());
        }
        for by in ["name", "description", "both"] {
            let mut r = request();
            r["operation"] = json!("search");
            r["query"] = json!("maximum duration");
            r["search_by"] = json!(by);
            assert!(validate(&r).is_ok());
        }
        let mut r = request();
        r["operation"] = json!("act");
        r["action"] = json!("set_text");
        r["value"] = json!("Civic");
        assert!(validate(&r).is_err());
        r["revision"] = json!("current-ui");
        assert!(validate(&r).is_ok());
        r["extra"] = json!(true);
        assert!(validate(&r).is_err());
    }
    #[test]
    fn legacy_discovery_defaults_never_invent_an_action_target_or_edit_value() {
        assert!(
            validate(&canonicalize(
                json!({"operation":"search","path":"/","query":"Duration"})
            ))
            .is_ok()
        );
        for args in [
            json!({"operation":"open"}),
            json!({"operation":"act","path":"/cars/make","action":"set_text","revision":"current"}),
            json!({"operation":"act","path":"/cars/save","action":"click"}),
        ] {
            assert!(validate(&canonicalize(args)).is_err());
        }
    }
    #[test]
    fn discovery_does_not_hide_an_unconfirmed_action_but_recovery_clears_it() {
        let mut results =
            vec![json!({"tool":"app.ui","operation":"point","result":{"highlighted":false}})];
        results.push(json!({"tool":"app.ui","operation":"list","result":{"entries":[]}}));
        assert!(last_failure(&results).is_some());
        results.push(json!({"tool":"app.ui","operation":"point","result":{"highlighted":true}}));
        assert!(last_failure(&results).is_none());
    }
}
