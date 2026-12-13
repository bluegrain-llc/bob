use crate::{
    Shared,
    web::{Error, WebResult},
};
use axum::{
    extract::{Query, State},
    http::{HeaderMap, HeaderValue, StatusCode, header},
    response::{IntoResponse, Redirect, Response},
};
use base64::{Engine, engine::general_purpose::URL_SAFE_NO_PAD};
use ring::signature::{RSA_PKCS1_2048_8192_SHA256, RsaPublicKeyComponents};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use uuid::Uuid;

#[derive(Clone, Serialize)]
pub struct Staff {
    pub subject: String,
    pub email: String,
    pub roles: Vec<String>,
}
impl Staff {
    pub fn require(&self, role: &str) -> WebResult<()> {
        if self.roles.iter().any(|r| r == "admin" || r == role) {
            Ok(())
        } else {
            Err(Error::forbidden(
                "This action requires a different staff role.",
            ))
        }
    }
}

pub fn token() -> String {
    format!("{}{}", Uuid::new_v4().simple(), Uuid::new_v4().simple())
}
pub fn hash(value: &[u8]) -> String {
    format!("{:x}", Sha256::digest(value))
}

fn cookie_name(s: &Shared, role: &str) -> String {
    if s.settings.dev {
        format!("garageaid-{role}")
    } else {
        format!("__Host-garageaid-{role}")
    }
}
fn read_cookie(headers: &HeaderMap, name: &str) -> Option<String> {
    headers
        .get_all(header::COOKIE)
        .iter()
        .filter_map(|h| h.to_str().ok())
        .flat_map(|h| h.split(';'))
        .filter_map(|p| p.trim().split_once('='))
        .find(|(k, v)| *k == name && v.len() <= 128)
        .map(|(_, v)| v.into())
}
fn set_cookie(s: &Shared, role: &str, value: &str, age: u64) -> HeaderValue {
    let secure = if s.settings.dev { "" } else { "; Secure" };
    HeaderValue::from_str(&format!(
        "{}={value}; Path=/; Max-Age={age}; HttpOnly; SameSite=Lax{secure}",
        cookie_name(s, role)
    ))
    .expect("server-generated cookie")
}
fn callback(s: &Shared) -> String {
    s.settings
        .origin
        .join("/auth/google/callback")
        .expect("validated origin")
        .to_string()
}
pub fn origin(s: &Shared, headers: &HeaderMap) -> WebResult<()> {
    if headers.get(header::ORIGIN).and_then(|h| h.to_str().ok())
        == Some(s.settings.origin.origin().ascii_serialization().as_str())
    {
        Ok(())
    } else {
        Err(Error::forbidden(
            "Reload the backoffice before trying again.",
        ))
    }
}
fn roles(s: &Shared, subject: &str) -> Option<Vec<String>> {
    if s.settings.dev && subject == "local-development" {
        Some(vec!["admin".into()])
    } else {
        s.settings.staff.get(subject).cloned()
    }
}
pub async fn staff(s: &Shared, headers: &HeaderMap) -> WebResult<Staff> {
    let token = read_cookie(headers, &cookie_name(s, "session")).ok_or_else(Error::unauthorized)?;
    let row =
        s.db.lock()
            .await
            .query_opt(
                "SELECT subject,email FROM identities WHERE token_hash=$1 AND expires_at>now()",
                &[&hash(token.as_bytes())],
            )
            .await?
            .ok_or_else(Error::unauthorized)?;
    let subject: String = row.get(0);
    let roles = roles(s, &subject).ok_or_else(Error::unauthorized)?;
    Ok(Staff {
        subject,
        email: row.get(1),
        roles,
    })
}
async fn session(s: &Shared, subject: &str, email: &str) -> WebResult<Response> {
    roles(s, subject).ok_or_else(|| {
        Error::forbidden("This Google account is not in the GarageAid staff allowlist.")
    })?;
    let token = token();
    s.db.lock().await.execute("INSERT INTO identities (token_hash,subject,email,expires_at) VALUES ($1,$2,$3,now()+interval '8 hours')",&[&hash(token.as_bytes()),&subject,&email]).await?;
    let mut response = Redirect::to("/onboarding").into_response();
    response
        .headers_mut()
        .append(header::SET_COOKIE, set_cookie(s, "session", &token, 28800));
    response
        .headers_mut()
        .append(header::SET_COOKIE, set_cookie(s, "login", "", 0));
    Ok(response)
}
pub async fn dev(State(s): State<Shared>, headers: HeaderMap) -> WebResult<Response> {
    if !s.settings.dev {
        return Err(Error::new(StatusCode::NOT_FOUND, "Unavailable"));
    }
    origin(&s, &headers)?;
    session(&s, "local-development", "Local development").await
}
pub async fn begin(State(s): State<Shared>) -> WebResult<Response> {
    if s.settings.dev {
        return Err(Error::new(
            StatusCode::NOT_FOUND,
            "Use local development sign-in.",
        ));
    }
    let state = token();
    let verifier = token();
    let nonce = token();
    s.db.lock().await.execute("INSERT INTO sign_in (state_hash,verifier,nonce,expires_at) VALUES ($1,$2,$3,now()+interval '10 minutes')",
        &[&hash(state.as_bytes()),&verifier,&nonce]).await?;
    let mut url = reqwest::Url::parse("https://accounts.google.com/o/oauth2/v2/auth")
        .expect("Google auth endpoint");
    url.query_pairs_mut().extend_pairs([
        ("client_id", s.settings.google_id.as_str()),
        ("redirect_uri", &callback(&s)),
        ("response_type", "code"),
        ("scope", "openid email"),
        ("state", &state),
        ("nonce", &nonce),
        ("code_challenge_method", "S256"),
        (
            "code_challenge",
            &URL_SAFE_NO_PAD.encode(Sha256::digest(verifier.as_bytes())),
        ),
    ]);
    let mut response = Redirect::to(url.as_str()).into_response();
    response
        .headers_mut()
        .insert(header::SET_COOKIE, set_cookie(&s, "login", &state, 600));
    Ok(response)
}
#[derive(Deserialize)]
pub struct Callback {
    code: Option<String>,
    state: Option<String>,
}
#[derive(Deserialize)]
struct IdToken {
    id_token: String,
}
#[derive(Deserialize)]
struct Header {
    alg: String,
    kid: String,
}
#[derive(Deserialize)]
struct Claims {
    iss: String,
    aud: String,
    exp: u64,
    iat: u64,
    nonce: String,
    sub: String,
    email: Option<String>,
    email_verified: Option<bool>,
    azp: Option<String>,
}
#[derive(Deserialize)]
struct KeySet {
    keys: Vec<Key>,
}
#[derive(Deserialize)]
struct Key {
    kid: String,
    n: String,
    e: String,
    kty: String,
}

pub async fn finish(
    State(s): State<Shared>,
    headers: HeaderMap,
    Query(params): Query<Callback>,
) -> WebResult<Response> {
    let (Some(code), Some(state)) = (params.code, params.state) else {
        return Err(Error::unauthorized());
    };
    if s.settings.dev
        || code.len() > 4096
        || read_cookie(&headers, &cookie_name(&s, "login")).as_deref() != Some(state.as_str())
    {
        return Err(Error::unauthorized());
    }
    let row = s
        .db
        .lock()
        .await
        .query_opt(
            "DELETE FROM sign_in WHERE state_hash=$1 AND expires_at>now() RETURNING verifier,nonce",
            &[&hash(state.as_bytes())],
        )
        .await?
        .ok_or_else(Error::unauthorized)?;
    let verifier: String = row.get(0);
    let nonce: String = row.get(1);
    let response = s
        .http
        .post("https://oauth2.googleapis.com/token")
        .form(&[
            ("code", code),
            ("client_id", s.settings.google_id.clone()),
            ("client_secret", s.settings.google_secret.clone()),
            ("redirect_uri", callback(&s)),
            ("grant_type", "authorization_code".into()),
            ("code_verifier", verifier),
        ])
        .send()
        .await
        .map_err(Error::upstream)?
        .error_for_status()
        .map_err(Error::upstream)?;
    let token: IdToken = response.json().await.map_err(Error::upstream)?;
    let claims = validate_google(&s, &token.id_token, &nonce).await?;
    session(
        &s,
        &claims.sub,
        &claims
            .email
            .filter(|_| claims.email_verified == Some(true))
            .unwrap_or_default(),
    )
    .await
}
async fn validate_google(s: &Shared, encoded: &str, nonce: &str) -> WebResult<Claims> {
    let (message, signature) = encoded.rsplit_once('.').ok_or_else(Error::unauthorized)?;
    let (header, claims) = message.split_once('.').ok_or_else(Error::unauthorized)?;
    let header: Header =
        serde_json::from_slice(&decode(header)?).map_err(|_| Error::unauthorized())?;
    if header.alg != "RS256" {
        return Err(Error::unauthorized());
    }
    let keys: KeySet = s
        .http
        .get("https://www.googleapis.com/oauth2/v3/certs")
        .send()
        .await
        .map_err(Error::upstream)?
        .error_for_status()
        .map_err(Error::upstream)?
        .json()
        .await
        .map_err(Error::upstream)?;
    let key = keys
        .keys
        .into_iter()
        .find(|key| key.kid == header.kid && key.kty == "RSA")
        .ok_or_else(Error::unauthorized)?;
    RsaPublicKeyComponents {
        n: decode(&key.n)?,
        e: decode(&key.e)?,
    }
    .verify(
        &RSA_PKCS1_2048_8192_SHA256,
        message.as_bytes(),
        &decode(signature)?,
    )
    .map_err(|_| Error::unauthorized())?;
    let claims: Claims =
        serde_json::from_slice(&decode(claims)?).map_err(|_| Error::unauthorized())?;
    let now = std::time::UNIX_EPOCH
        .elapsed()
        .map_err(|_| Error::unauthorized())?
        .as_secs();
    if !["accounts.google.com", "https://accounts.google.com"].contains(&claims.iss.as_str())
        || claims.aud != s.settings.google_id
        || claims
            .azp
            .as_ref()
            .is_some_and(|a| a != &s.settings.google_id)
        || claims.exp <= now
        || claims.iat > now + 60
        || claims.nonce != nonce
        || claims.sub.is_empty()
    {
        return Err(Error::unauthorized());
    }
    Ok(claims)
}
fn decode(value: &str) -> WebResult<Vec<u8>> {
    URL_SAFE_NO_PAD
        .decode(value)
        .map_err(|_| Error::unauthorized())
}

pub async fn logout(State(s): State<Shared>, headers: HeaderMap) -> WebResult<Response> {
    origin(&s, &headers)?;
    if let Some(token) = read_cookie(&headers, &cookie_name(&s, "session")) {
        s.db.lock()
            .await
            .execute(
                "DELETE FROM identities WHERE token_hash=$1",
                &[&hash(token.as_bytes())],
            )
            .await?;
    }
    let mut response = StatusCode::NO_CONTENT.into_response();
    response
        .headers_mut()
        .insert(header::SET_COOKIE, set_cookie(&s, "session", "", 0));
    Ok(response)
}
