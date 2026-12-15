use axum::{
    Json,
    extract::{Path, Query, State},
    http::{StatusCode, header},
    response::{IntoResponse, Response},
};
use serde::Deserialize;
use serde_json::Value;
use std::time::Duration;

use crate::{ApiError, AppState};

#[derive(Deserialize)]
pub(crate) struct Search {
    q: Option<String>,
    stage: Option<String>,
}

pub(crate) async fn published(
    State(state): State<AppState>,
    Path(id): Path<String>,
    Query(search): Query<Search>,
) -> Result<Json<Value>, ApiError> {
    validate_scope(&id)?;
    if search.q.as_ref().is_some_and(|q| q.len() > 200)
        || search.stage.as_ref().is_some_and(|stage| stage.len() > 64)
    {
        return Err(ApiError::new(
            StatusCode::BAD_REQUEST,
            "invalid_information_search",
            "Shorten the vehicle information search",
        ));
    }
    let response = backoffice_request(&state, &id, "")?
        .query(
            &[("q", search.q), ("stage", search.stage)]
                .into_iter()
                .filter_map(|(key, value)| value.map(|value| (key, value)))
                .collect::<Vec<_>>(),
        )
        .send()
        .await
        .map_err(|_| unavailable())?;
    if response.status() == StatusCode::NOT_FOUND {
        return Err(ApiError::new(
            StatusCode::NOT_FOUND,
            "vehicle_information_not_published",
            "No published information is available for this vehicle scope",
        ));
    }
    if response.status() != StatusCode::OK {
        return Err(unavailable());
    }
    response.json().await.map(Json).map_err(|_| unavailable())
}

pub(crate) async fn asset(
    State(state): State<AppState>,
    Path((id, run, index)): Path<(String, uuid::Uuid, usize)>,
) -> Result<Response, ApiError> {
    validate_scope(&id)?;
    let mut upstream =
        backoffice_request(&state, &id, &format!("/documents/{run}/assets/{index}"))?
            .send()
            .await
            .map_err(|_| unavailable())?;
    if upstream.status() == StatusCode::NOT_FOUND {
        return Err(ApiError::new(
            StatusCode::NOT_FOUND,
            "repair_file_unavailable",
            "The requested repair file is unavailable",
        ));
    }
    if upstream.status() != StatusCode::OK {
        return Err(unavailable());
    }
    let media_type = upstream
        .headers()
        .get(header::CONTENT_TYPE)
        .cloned()
        .filter(|value| {
            matches!(
                value.to_str(),
                Ok("application/pdf" | "image/png" | "image/jpeg")
            )
        })
        .ok_or_else(unavailable)?;
    let disposition = upstream
        .headers()
        .get(header::CONTENT_DISPOSITION)
        .cloned()
        .ok_or_else(unavailable)?;
    const LIMIT: usize = 8 * 1024 * 1024;
    let mut bytes = Vec::new();
    while let Some(chunk) = upstream.chunk().await.map_err(|_| unavailable())? {
        if chunk.len() > LIMIT - bytes.len() {
            return Err(unavailable());
        }
        bytes.extend_from_slice(&chunk);
    }
    Ok((
        [
            (header::CONTENT_TYPE, media_type),
            (header::CONTENT_DISPOSITION, disposition),
            (
                header::CACHE_CONTROL,
                header::HeaderValue::from_static("private, no-store"),
            ),
            (
                header::X_CONTENT_TYPE_OPTIONS,
                header::HeaderValue::from_static("nosniff"),
            ),
        ],
        bytes,
    )
        .into_response())
}

fn validate_scope(id: &str) -> Result<(), ApiError> {
    if id.is_empty() || id.len() > 64 || !id.bytes().all(|c| c.is_ascii_alphanumeric() || c == b'-')
    {
        return Err(ApiError::new(
            StatusCode::BAD_REQUEST,
            "invalid_vehicle_scope",
            "Choose a valid vehicle information scope",
        ));
    }
    Ok(())
}

fn backoffice_request(
    state: &AppState,
    id: &str,
    suffix: &str,
) -> Result<reqwest::RequestBuilder, ApiError> {
    let key = crate::environment::var("BACKOFFICE_CONSUMER_KEY")
        .ok()
        .filter(|value| value.len() >= 32)
        .ok_or_else(unavailable)?;
    let port = crate::environment::var("BACKOFFICE_LOCAL_PORT")
        .map(|port| port.parse::<u16>())
        .unwrap_or(Ok(8080))
        .map_err(|_| unavailable())?;
    Ok(state
        .client
        .get(format!(
            "http://127.0.0.1:{port}/v1/vehicle-information/{id}{suffix}"
        ))
        .bearer_auth(key)
        .timeout(Duration::from_secs(5)))
}

fn unavailable() -> ApiError {
    ApiError::new(
        StatusCode::SERVICE_UNAVAILABLE,
        "vehicle_information_unavailable",
        "Published vehicle information is currently unavailable",
    )
}
