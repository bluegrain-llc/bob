use crate::{
    Shared,
    web::{Error, WebResult},
};
use axum::{body::Bytes, http::StatusCode};
use reqwest::Url;
use serde::Deserialize;
use tokio_postgres::GenericClient;

#[derive(Deserialize)]
struct Token {
    access_token: String,
}
#[derive(Deserialize)]
struct Object {
    generation: String,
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

fn valid_bucket(bucket: &str) -> bool {
    !bucket.is_empty()
        && bucket.bytes().all(|b| {
            b.is_ascii_lowercase() || b.is_ascii_digit() || matches!(b, b'-' | b'.' | b'_')
        })
}

fn endpoint(s: &Shared, bucket: &str, prefix: &str) -> WebResult<Url> {
    if !valid_bucket(bucket) {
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

pub async fn read_bounded(mut response: reqwest::Response, limit: usize) -> WebResult<Bytes> {
    let mut bytes = Vec::new();
    while let Some(chunk) = response.chunk().await.map_err(Error::upstream)? {
        if chunk.len() > limit - bytes.len() {
            return Err(Error::provider_result());
        }
        bytes.extend_from_slice(&chunk);
    }
    Ok(bytes.into())
}

pub fn raw_bucket(s: &Shared) -> WebResult<&str> {
    s.settings
        .bucket
        .as_deref()
        .filter(|bucket| valid_bucket(bucket))
        .ok_or_else(|| {
            Error::new(
                StatusCode::SERVICE_UNAVAILABLE,
                "Configure the private evidence bucket before retaining source files.",
            )
        })
}

/// The caller locks and verifies the source policy in the same transaction.
pub async fn archive_raw(
    s: &Shared,
    db: &impl GenericClient,
    actor: &str,
    source_id: &str,
    bytes: Bytes,
) -> WebResult<String> {
    let hash = crate::auth::hash(&bytes);
    if db
        .query_opt(
            "SELECT 1 FROM raw_artifacts WHERE source_id=$1 AND sha256=$2 LIMIT 1",
            &[&source_id, &hash],
        )
        .await?
        .is_none()
    {
        archive_original(s, db, actor, source_id, raw_bucket(s)?, &hash, bytes).await?;
    }
    Ok(hash)
}

/// Recheck the actual object for a repair upload or recovery.
pub async fn archive_original(
    s: &Shared,
    db: &impl GenericClient,
    actor: &str,
    source_id: &str,
    bucket: &str,
    hash: &str,
    bytes: Bytes,
) -> WebResult<()> {
    let generation = put(s, bucket, &raw_object(source_id, hash), bytes).await?;
    index_original(
        db,
        actor,
        source_id,
        hash,
        &ArchiveLocation {
            bucket: bucket.into(),
            generation,
        },
    )
    .await
}

pub struct ArchiveLocation {
    pub bucket: String,
    pub generation: String,
}

pub async fn index_original(
    db: &impl GenericClient,
    actor: &str,
    source_id: &str,
    hash: &str,
    location: &ArchiveLocation,
) -> WebResult<()> {
    let object = raw_object(source_id, hash);
    if db.execute(
        "INSERT INTO raw_artifacts (source_id,sha256,generation,object_name,bucket) VALUES ($1,$2,$3,$4,$5)
         ON CONFLICT (source_id,sha256,bucket) DO UPDATE SET generation=excluded.generation
         WHERE raw_artifacts.generation<>excluded.generation",
        &[&source_id, &hash, &location.generation, &object, &location.bucket],
    ).await? == 1 {
        crate::web::audit(db, actor, "archive_raw", source_id).await?;
    }
    Ok(())
}

fn raw_object(source: &str, hash: &str) -> String {
    format!("sources/{source}/{hash}")
}

pub async fn record_repair_raw(
    db: &impl GenericClient,
    run: &str,
    source: &str,
    bucket: &str,
    request_key: &str,
    hash: &str,
) -> WebResult<()> {
    db.execute(
        "INSERT INTO repair_raw_intents (run_id,source_id,bucket,request_key,sha256) VALUES ($1,$2,$3,$4,$5) ON CONFLICT DO NOTHING",
        &[&run, &source, &bucket, &request_key, &hash],
    ).await?;
    Ok(())
}

pub async fn finish_repair_raw(
    db: &impl GenericClient,
    run: &str,
    bucket: &str,
    request_key: &str,
    hash: &str,
) -> WebResult<()> {
    db.execute(
        "DELETE FROM repair_raw_intents WHERE run_id=$1 AND bucket=$2 AND request_key=$3 AND sha256=$4",
        &[&run, &bucket, &request_key, &hash],
    ).await?;
    Ok(())
}

pub struct PendingRepair {
    pub object: Option<(reqwest::Response, ArchiveLocation)>,
    pub hash: String,
}

pub async fn open_pending_repair(
    s: &Shared,
    db: &impl GenericClient,
    run: &str,
    source: &str,
    request_key: &str,
) -> WebResult<Option<PendingRepair>> {
    let Some(row) = db.query_opt(
        "SELECT sha256 FROM repair_raw_intents WHERE run_id=$1 AND source_id=$2 AND request_key=$3
         ORDER BY created_at,bucket,sha256 LIMIT 1",
        &[&run,&source,&request_key],
    ).await? else {
        return Ok(None);
    };
    let hash: String = row.get(0);
    let current = raw_bucket(s)?;
    // The first intent pins the bytes. Later writes can record the same checksum in other buckets.
    let retired = db.query(
        "SELECT bucket FROM repair_raw_intents WHERE run_id=$1 AND source_id=$2 AND request_key=$3
         AND sha256=$4 AND bucket<>$5 ORDER BY created_at,bucket",
        &[&run,&source,&request_key,&hash,&current],
    ).await?;
    for row in retired {
        let bucket: String = row.get(0);
        if let Some(object) = open_raw_checksum(s, &bucket, source, &hash, true).await? {
            return Ok(Some(PendingRepair {
                object: Some(object),
                hash,
            }));
        }
    }
    let object = open_raw_checksum(s, current, source, &hash, false).await?;
    Ok(Some(PendingRepair { object, hash }))
}

async fn open_raw_checksum(
    s: &Shared,
    bucket: &str,
    source: &str,
    hash: &str,
    retired: bool,
) -> WebResult<Option<(reqwest::Response, ArchiveLocation)>> {
    let name = raw_object(source, hash);
    let url = object_url(s, bucket, &name)?;
    let token = token(s).await?;
    let metadata = s
        .http
        .get(url.clone())
        .bearer_auth(&token)
        .send()
        .await
        .map_err(Error::upstream)?;
    if unavailable_original(metadata.status(), retired) {
        return Ok(None);
    }
    let object: Object = metadata
        .error_for_status()
        .map_err(Error::upstream)?
        .json()
        .await
        .map_err(Error::upstream)?;
    // Pin the generation before downloading so finalization can index the
    // exact verified object without uploading it to a retired bucket again.
    let response = s
        .http
        .get(url)
        .query(&[("alt", "media"), ("generation", object.generation.as_str())])
        .bearer_auth(token)
        .send()
        .await
        .map_err(Error::upstream)?;
    if unavailable_original(response.status(), retired) {
        return Ok(None);
    }
    Ok(Some((
        response.error_for_status().map_err(Error::upstream)?,
        ArchiveLocation {
            bucket: bucket.into(),
            generation: object.generation,
        },
    )))
}

fn unavailable_original(status: StatusCode, retired: bool) -> bool {
    status == StatusCode::NOT_FOUND || retired && status == StatusCode::FORBIDDEN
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
