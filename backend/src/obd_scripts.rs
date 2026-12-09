//! Read-only exact-byte script origin. Trust/signing live outside this server.
use axum::{
    Router,
    extract::{Path, Query},
    http::{StatusCode, header},
    response::{IntoResponse, Response},
    routing::get,
};
use serde::Deserialize;
use std::path::PathBuf;

pub(crate) fn routes() -> Router<crate::AppState> {
    Router::new()
        .route("/api/obd/scripts/v1/catalog", get(catalog))
        .route("/api/obd/scripts/v1/roots/{version}", get(root))
        .route("/api/obd/scripts/v1/objects/{digest}", get(object))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct CatalogQuery {
    channel: String,
    bridge_major: u32,
}

async fn catalog(Query(query): Query<CatalogQuery>) -> Response {
    if !matches!(query.channel.as_str(), "internal" | "beta" | "stable") || query.bridge_major != 1
    {
        return StatusCode::NOT_FOUND.into_response();
    }
    serve(
        format!("catalog-{}.gaobd", query.channel),
        256 * 1024,
        false,
    )
    .await
}
async fn root(Path(version): Path<String>) -> Response {
    let Some(number) = version
        .strip_suffix(".gaobd")
        .and_then(|v| v.parse::<u32>().ok())
        .filter(|v| *v > 0)
    else {
        return StatusCode::NOT_FOUND.into_response();
    };
    serve(format!("roots/{number}.gaobd"), 64 * 1024, true).await
}
async fn object(Path(digest): Path<String>) -> Response {
    let Some(hash) = digest.strip_suffix(".gaobd").filter(|v| valid_digest(v)) else {
        return StatusCode::NOT_FOUND.into_response();
    };
    serve(format!("objects/{hash}.gaobd"), 1024 * 1024, true).await
}
fn valid_digest(value: &str) -> bool {
    value.len() == 64
        && value
            .bytes()
            .all(|c| c.is_ascii_digit() || (b'a'..=b'f').contains(&c))
}
async fn serve(relative: String, limit: u64, immutable: bool) -> Response {
    let Ok(configured) = crate::environment::var("GARAGEAID_OBD_SCRIPT_ROOT") else {
        return StatusCode::NOT_FOUND.into_response();
    };
    read(PathBuf::from(configured), relative, limit, immutable).await
}
async fn read(directory: PathBuf, relative: String, limit: u64, immutable: bool) -> Response {
    use tokio::io::AsyncReadExt;
    let Ok(base) = tokio::fs::canonicalize(directory).await else {
        return StatusCode::NOT_FOUND.into_response();
    };
    let Ok(path) = tokio::fs::canonicalize(base.join(relative)).await else {
        return StatusCode::NOT_FOUND.into_response();
    };
    if !path.starts_with(&base) {
        return StatusCode::NOT_FOUND.into_response();
    }
    let Ok(file) = tokio::fs::File::open(path).await else {
        return StatusCode::NOT_FOUND.into_response();
    };
    let mut bytes = Vec::new();
    if file.take(limit + 1).read_to_end(&mut bytes).await.is_err()
        || bytes.is_empty()
        || bytes.len() as u64 > limit
    {
        return StatusCode::SERVICE_UNAVAILABLE.into_response();
    }
    (
        [
            (header::CONTENT_TYPE, "application/json"),
            (
                header::CACHE_CONTROL,
                if immutable {
                    "private, max-age=31536000, immutable"
                } else {
                    "no-store"
                },
            ),
        ],
        bytes,
    )
        .into_response()
}

#[cfg(test)]
mod tests {
    use super::*;
    use http_body_util::BodyExt;
    #[test]
    fn digest_is_exact_and_cannot_escape() {
        assert!(valid_digest(&"a".repeat(64)));
        for value in ["../root", &"A".repeat(64), &"a".repeat(63), &"g".repeat(64)] {
            assert!(!valid_digest(value));
        }
    }
    #[tokio::test]
    async fn serves_exact_bytes_and_rejects_oversized_files() {
        let dir = tempfile::tempdir().unwrap();
        let bytes = b"{\"payload\":\"signed exact bytes\"}\n";
        std::fs::write(dir.path().join("catalog.gaobd"), bytes).unwrap();
        let response = read(dir.path().to_owned(), "catalog.gaobd".into(), 256, false).await;
        assert_eq!(response.status(), StatusCode::OK);
        assert_eq!(
            response
                .into_body()
                .collect()
                .await
                .unwrap()
                .to_bytes()
                .as_ref(),
            bytes
        );
        assert_eq!(
            read(dir.path().to_owned(), "catalog.gaobd".into(), 2, false)
                .await
                .status(),
            StatusCode::SERVICE_UNAVAILABLE
        );
    }
}
