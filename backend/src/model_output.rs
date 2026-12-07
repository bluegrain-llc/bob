use super::*;
use serde_json::Value;

fn invalid() -> ApiError {
    ApiError::new(
        StatusCode::BAD_GATEWAY,
        "agent_failed",
        "The AI service returned an incomplete or invalid answer. Repeat your question",
    )
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Envelope {
    answer: String,
    tool: String,
    arguments: String,
}

pub(super) async fn read(mut response: reqwest::Response) -> Result<Vec<u8>, ApiError> {
    const LIMIT: usize = 2 * 1024 * 1024;
    if response
        .content_length()
        .is_some_and(|length| length > LIMIT as u64)
    {
        return Err(invalid());
    }
    let mut bytes = Vec::new();
    while let Some(chunk) = response.chunk().await.map_err(|_| invalid())? {
        if bytes.len() + chunk.len() > LIMIT {
            return Err(invalid());
        }
        bytes.extend_from_slice(&chunk);
    }
    Ok(bytes)
}

pub(super) fn validate(raw: &str) -> Result<String, ApiError> {
    if raw.len() > 64 * 1024 {
        return Err(invalid());
    }
    let output: Envelope = serde_json::from_str(raw).map_err(|error| {
        // Only a parser category, never model content or the parser's message.
        eprintln!("GarageAid: response schema: {:?}", error.classify());
        invalid()
    })?;
    let schema: Value =
        serde_json::from_str(include_str!("answer_schema.json")).map_err(|_| invalid())?;
    if output.answer.len() > 32_000 || output.arguments.len() > 32_000 {
        eprintln!("GarageAid: response schema: field size exceeded");
        return Err(invalid());
    }
    if !schema["properties"]["tool"]["enum"]
        .as_array()
        .ok_or_else(invalid)?
        .iter()
        .any(|tool| tool == &output.tool)
    {
        eprintln!("GarageAid: response schema: unknown tool");
        return Err(invalid());
    }
    if !serde_json::from_str::<Value>(&output.arguments)
        .map_err(|_| {
            eprintln!("GarageAid: response schema: invalid arguments JSON");
            invalid()
        })?
        .is_object()
    {
        eprintln!("GarageAid: response schema: arguments are not an object");
        return Err(invalid());
    }
    Ok(raw.to_owned())
}

pub(super) fn valid_model(model: &str, prefix: &str) -> bool {
    model.starts_with(prefix)
        && model.len() > prefix.len()
        && model.len() <= 128
        && model
            .bytes()
            .all(|c| c.is_ascii_alphanumeric() || b"-_.".contains(&c))
}
