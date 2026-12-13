use crate::{
    Shared,
    web::{Error, WebResult},
};
use axum::{body::Bytes, http::StatusCode};
use serde::Deserialize;

#[derive(Deserialize)]
struct Token {
    access_token: String,
}
#[derive(Deserialize)]
struct Object {
    generation: String,
}

pub async fn put(s: &Shared, bucket: &str, object: &str, bytes: Bytes) -> WebResult<String> {
    if !bucket
        .bytes()
        .all(|b| b.is_ascii_lowercase() || b.is_ascii_digit() || matches!(b, b'-' | b'.' | b'_'))
    {
        return Err(Error::new(
            StatusCode::SERVICE_UNAVAILABLE,
            "The private bucket is not configured correctly.",
        ));
    }
    let token:Token=s.http.get("http://metadata.google.internal/computeMetadata/v1/instance/service-accounts/default/token")
        .header("Metadata-Flavor","Google").send().await.map_err(Error::upstream)?.error_for_status().map_err(Error::upstream)?.json().await.map_err(Error::upstream)?;
    let response = s
        .http
        .post(format!(
            "https://storage.googleapis.com/upload/storage/v1/b/{bucket}/o"
        ))
        .query(&[
            ("uploadType", "media"),
            ("name", object),
            ("ifGenerationMatch", "0"),
        ])
        .bearer_auth(&token.access_token)
        .header("content-type", "application/octet-stream")
        .body(bytes)
        .send()
        .await
        .map_err(Error::upstream)?;
    let object: Object = if response.status() == StatusCode::PRECONDITION_FAILED {
        let mut url = reqwest::Url::parse(&format!(
            "https://storage.googleapis.com/storage/v1/b/{bucket}/o/"
        ))
        .expect("validated GCS bucket");
        url.path_segments_mut()
            .expect("GCS URL")
            .pop_if_empty()
            .push(object);
        s.http
            .get(url)
            .bearer_auth(&token.access_token)
            .send()
            .await
            .map_err(Error::upstream)?
            .error_for_status()
            .map_err(Error::upstream)?
            .json()
            .await
            .map_err(Error::upstream)?
    } else {
        response
            .error_for_status()
            .map_err(Error::upstream)?
            .json()
            .await
            .map_err(Error::upstream)?
    };
    Ok(object.generation)
}
