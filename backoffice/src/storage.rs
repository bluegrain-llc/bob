use crate::{
    Shared,
    web::{Error, WebResult},
};
use axum::{body::Bytes, http::StatusCode};
use reqwest::Url;
use serde::Deserialize;

#[derive(Deserialize)]
struct Token {
    access_token: String,
}
#[derive(Deserialize)]
struct Object {
    generation: String,
}

pub fn dev_origin(dev: bool) -> anyhow::Result<Option<Url>> {
    let Ok(value) = std::env::var("BACKOFFICE_DEV_STORAGE_ORIGIN") else {
        return Ok(None);
    };
    let url = Url::parse(&value)?;
    anyhow::ensure!(
        dev && url.origin().is_tuple()
            && url.scheme() == "http"
            && url.host_str() == Some("127.0.0.1")
            && url.path() == "/"
            && url.query().is_none()
            && url.fragment().is_none()
            && url.username().is_empty()
            && url.password().is_none(),
        "The storage fixture requires a development loopback origin"
    );
    Ok(Some(url))
}

async fn token(s: &Shared) -> WebResult<String> {
    if s.settings.dev_storage.is_some() {
        return Ok("local-storage-fixture".into());
    }
    let token: Token = s.http
        .get("http://metadata.google.internal/computeMetadata/v1/instance/service-accounts/default/token")
        .header("Metadata-Flavor", "Google")
        .send().await.map_err(Error::upstream)?
        .error_for_status().map_err(Error::upstream)?
        .json().await.map_err(Error::upstream)?;
    Ok(token.access_token)
}

fn endpoint(s: &Shared, bucket: &str, prefix: &str) -> WebResult<Url> {
    if bucket.is_empty()
        || !bucket.bytes().all(|b| {
            b.is_ascii_lowercase() || b.is_ascii_digit() || matches!(b, b'-' | b'.' | b'_')
        })
    {
        return Err(Error::new(
            StatusCode::SERVICE_UNAVAILABLE,
            "The private bucket is not configured correctly.",
        ));
    }
    let base = s
        .settings
        .dev_storage
        .as_ref()
        .map(Url::as_str)
        .unwrap_or("https://storage.googleapis.com/");
    Ok(
        Url::parse(&format!("{base}{prefix}storage/v1/b/{bucket}/o"))
            .expect("validated storage origin and bucket"),
    )
}

fn object_url(s: &Shared, bucket: &str, name: &str) -> WebResult<Url> {
    let mut url = endpoint(s, bucket, "")?;
    url.path_segments_mut().expect("GCS URL").push(name);
    Ok(url)
}

pub async fn put(s: &Shared, bucket: &str, name: &str, bytes: Bytes) -> WebResult<String> {
    let url = endpoint(s, bucket, "upload/")?;
    let token = token(s).await?;
    let response = s
        .http
        .post(url)
        .query(&[
            ("uploadType", "media"),
            ("name", name),
            ("ifGenerationMatch", "0"),
        ])
        .bearer_auth(&token)
        .header("content-type", "application/octet-stream")
        .body(bytes)
        .send()
        .await
        .map_err(Error::upstream)?;
    let response = if response.status() == StatusCode::PRECONDITION_FAILED {
        s.http
            .get(object_url(s, bucket, name)?)
            .bearer_auth(&token)
            .send()
            .await
            .map_err(Error::upstream)?
    } else {
        response
    };
    let object: Object = response
        .error_for_status()
        .map_err(Error::upstream)?
        .json()
        .await
        .map_err(Error::upstream)?;
    Ok(object.generation)
}

pub async fn get(
    s: &Shared,
    bucket: &str,
    name: &str,
    generation: &str,
) -> WebResult<reqwest::Response> {
    s.http
        .get(object_url(s, bucket, name)?)
        .query(&[("alt", "media"), ("generation", generation)])
        .bearer_auth(token(s).await?)
        .send()
        .await
        .map_err(Error::upstream)?
        .error_for_status()
        .map_err(Error::upstream)
}

pub async fn delete(
    s: &Shared,
    bucket: &str,
    name: &str,
    generation: Option<&str>,
) -> WebResult<()> {
    let mut url = object_url(s, bucket, name)?;
    if let Some(generation) = generation {
        url.query_pairs_mut().append_pair("generation", generation);
    }
    let response = s
        .http
        .delete(url)
        .bearer_auth(token(s).await?)
        .send()
        .await
        .map_err(Error::upstream)?;
    if response.status() != StatusCode::NOT_FOUND {
        response.error_for_status().map_err(Error::upstream)?;
    }
    Ok(())
}
