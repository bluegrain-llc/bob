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
}
