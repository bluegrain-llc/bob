use axum::{
    Json,
    extract::{Path, Query, State},
    http::StatusCode,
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
    if id.is_empty() || id.len() > 64 || !id.bytes().all(|c| c.is_ascii_alphanumeric() || c == b'-')
    {
        return Err(ApiError::new(
            StatusCode::BAD_REQUEST,
            "invalid_vehicle_scope",
            "Choose a valid vehicle information scope",
        ));
    }
    if search.q.as_ref().is_some_and(|q| q.len() > 200)
        || search.stage.as_ref().is_some_and(|stage| stage.len() > 64)
    {
        return Err(ApiError::new(
            StatusCode::BAD_REQUEST,
            "invalid_information_search",
            "Shorten the vehicle information search",
        ));
    }
    let key = crate::environment::var("BACKOFFICE_CONSUMER_KEY")
        .ok()
        .filter(|value| value.len() >= 32)
        .ok_or_else(unavailable)?;
    let port = crate::environment::var("BACKOFFICE_LOCAL_PORT")
        .map(|port| port.parse::<u16>())
        .unwrap_or(Ok(8080))
        .map_err(|_| unavailable())?;
    let response = state
        .client
        .get(format!(
            "http://127.0.0.1:{port}/v1/vehicle-information/{id}"
        ))
        .query(
            &[("q", search.q), ("stage", search.stage)]
                .into_iter()
                .filter_map(|(key, value)| value.map(|value| (key, value)))
                .collect::<Vec<_>>(),
        )
        .bearer_auth(key)
        .timeout(Duration::from_secs(5))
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

fn unavailable() -> ApiError {
    ApiError::new(
        StatusCode::SERVICE_UNAVAILABLE,
        "vehicle_information_unavailable",
        "Published vehicle information is currently unavailable",
    )
}
