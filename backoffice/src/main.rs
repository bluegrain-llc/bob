mod auth;
mod catalog;
mod ingest;
mod repair_import;
mod source_api;
mod storage;
mod web;

use anyhow::{Context, Result};
use std::{collections::BTreeMap, env, net::SocketAddr, sync::Arc, time::Duration};
use tokio::sync::Mutex;
use tokio_postgres::{Client, NoTls};

struct Settings {
    bind: SocketAddr,
    origin: reqwest::Url,
    dev: bool,
    staff: BTreeMap<String, Vec<String>>,
    google_id: String,
    google_secret: String,
    consumer_key: Option<String>,
    bucket: Option<String>,
    cache_bucket: Option<String>,
    api_connectors: BTreeMap<String, source_api::Connector>,
    dev_storage: Option<reqwest::Url>,
    gemini_key: Option<String>,
    gemini_model: String,
    dev_gemini: Option<reqwest::Url>,
}

impl Settings {
    fn read() -> Result<Self> {
        let bind = env::var("BACKOFFICE_BIND")
            .unwrap_or_else(|_| "127.0.0.1:8080".into())
            .parse::<SocketAddr>()?;
        let origin = reqwest::Url::parse(
            &env::var("BACKOFFICE_ORIGIN").unwrap_or_else(|_| format!("http://{bind}")),
        )?;
        let dev = env::var("BACKOFFICE_DEV_LOGIN").as_deref() == Ok("true");
        anyhow::ensure!(
            origin.path() == "/"
                && origin.query().is_none()
                && origin.fragment().is_none()
                && origin.username().is_empty()
                && origin.password().is_none(),
            "BACKOFFICE_ORIGIN must be an origin"
        );
        if dev {
            anyhow::ensure!(
                bind.ip().is_loopback()
                    && origin
                        .host_str()
                        .is_some_and(|s| ["localhost", "127.0.0.1", "[::1]"].contains(&s)),
                "Development sign-in requires loopback"
            );
        } else {
            anyhow::ensure!(
                origin.scheme() == "https",
                "Set the HTTPS BACKOFFICE_ORIGIN"
            );
        }
        let staff: BTreeMap<String, Vec<String>> =
            serde_json::from_str(&env::var("BACKOFFICE_STAFF").unwrap_or_else(|_| "{}".into()))
                .context("BACKOFFICE_STAFF must map Google subjects to roles")?;
        let google_id = env::var("BACKOFFICE_GOOGLE_CLIENT_ID").unwrap_or_default();
        let google_secret = env::var("BACKOFFICE_GOOGLE_CLIENT_SECRET").unwrap_or_default();
        if !dev {
            anyhow::ensure!(
                !staff.is_empty()
                    && staff.values().all(|roles| !roles.is_empty()
                        && roles
                            .iter()
                            .all(|r| ["operator", "reviewer", "admin"].contains(&r.as_str()))),
                "Configure valid backoffice staff and roles"
            );
            anyhow::ensure!(
                !google_id.is_empty() && !google_secret.is_empty(),
                "Configure Google sign-in"
            );
        }
        Ok(Self {
            bind,
            origin,
            dev,
            staff,
            google_id,
            google_secret,
            consumer_key: env::var("BACKOFFICE_CONSUMER_KEY")
                .ok()
                .filter(|s| s.len() >= 32),
            bucket: env::var("BACKOFFICE_RAW_BUCKET")
                .ok()
                .filter(|s| !s.is_empty()),
            cache_bucket: env::var("BACKOFFICE_API_CACHE_BUCKET")
                .ok()
                .filter(|s| !s.is_empty()),
            api_connectors: source_api::connectors(dev)?,
            dev_storage: fixture_origin(dev, "BACKOFFICE_DEV_STORAGE_ORIGIN")?,
            gemini_key: env::var("GEMINI_API_KEY").ok().filter(|s| !s.is_empty()),
            gemini_model: env::var("BACKOFFICE_GEMINI_MODEL")
                .unwrap_or_else(|_| "gemini-3.5-flash-lite".into()),
            dev_gemini: fixture_origin(dev, "BACKOFFICE_DEV_GEMINI_ORIGIN")?,
        })
    }
}

fn fixture_origin(dev: bool, name: &str) -> Result<Option<reqwest::Url>> {
    let Ok(value) = env::var(name) else {
        return Ok(None);
    };
    let url = reqwest::Url::parse(&value)?;
    anyhow::ensure!(
        dev && url.origin().is_tuple()
            && url.scheme() == "http"
            && url.host_str() == Some("127.0.0.1")
            && url.path() == "/"
            && url.query().is_none()
            && url.fragment().is_none()
            && url.username().is_empty()
            && url.password().is_none(),
        "{name} requires a development loopback origin",
    );
    Ok(Some(url))
}

struct State {
    settings: Settings,
    db: Mutex<Client>,
    repair_dispatch_db: Mutex<Client>,
    repair_write_db: Mutex<Client>,
    http: reqwest::Client,
    cache_locks: [Mutex<()>; 32],
}
type Shared = Arc<State>;

async fn database_client(config: &tokio_postgres::Config) -> Result<Client> {
    let (client, stream) = config
        .connect(NoTls)
        .await
        .context("Could not connect to the backoffice database")?;
    tokio::spawn(async move {
        if stream.await.is_err() {
            eprintln!("Backoffice database connection closed");
            std::process::exit(1);
        }
    });
    Ok(client)
}

#[tokio::main]
async fn main() -> Result<()> {
    dotenvy::dotenv().ok();
    let settings = Settings::read()?;
    let address = settings.bind;
    let db_url = env::var("BACKOFFICE_DATABASE_URL").context("Set BACKOFFICE_DATABASE_URL")?;
    let connection = db_url
        .parse::<tokio_postgres::Config>()
        .context("Invalid BACKOFFICE_DATABASE_URL")?;
    anyhow::ensure!(
        !connection.get_hosts().is_empty()
            && connection.get_hosts().iter().all(|host| match host {
                tokio_postgres::config::Host::Tcp(host) =>
                    ["localhost", "127.0.0.1", "::1"].contains(&host.as_str()),
                tokio_postgres::config::Host::Unix(path) => path.is_absolute(),
            }),
        "Use a local PostgreSQL socket or Cloud SQL Auth Proxy"
    );
    let client = database_client(&connection).await?;
    client.batch_execute(include_str!("schema.sql")).await?;
    catalog::seed(&client).await?;
    let state = Arc::new(State {
        settings,
        db: Mutex::new(client),
        repair_dispatch_db: Mutex::new(database_client(&connection).await?),
        repair_write_db: Mutex::new(database_client(&connection).await?),
        cache_locks: std::array::from_fn(|_| Mutex::new(())),
        http: reqwest::Client::builder()
            .redirect(reqwest::redirect::Policy::none())
            .connect_timeout(Duration::from_secs(8))
            .timeout(Duration::from_secs(30))
            .build()?,
    });
    tokio::spawn(ingest::worker(state.clone()));
    tokio::spawn(source_api::cleanup_worker(state.clone()));
    let listener = tokio::net::TcpListener::bind(address).await?;
    eprintln!("GarageAid Backoffice listening on {address}");
    axum::serve(listener, web::router(state))
        .with_graceful_shutdown(async {
            let _ = tokio::signal::ctrl_c().await;
        })
        .await?;
    Ok(())
}
