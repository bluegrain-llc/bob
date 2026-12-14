use garageaid_backend::{Config, app_with_live_metrics, voice_metrics::VoiceMetrics};
use std::{io::Read, path::Path};

#[tokio::main]
async fn main() -> anyhow::Result<()> {
    let args: Vec<_> = std::env::args_os().skip(1).collect();
    if let [mode, case, capture, candidate, catalog] = args.as_slice()
        && mode == "--review-obd-definition"
    {
        fn bounded(path: &Path, limit: u64) -> anyhow::Result<Vec<u8>> {
            let mut bytes = Vec::new();
            std::fs::File::open(path)?
                .take(limit + 1)
                .read_to_end(&mut bytes)?;
            anyhow::ensure!(
                bytes.len() as u64 <= limit,
                "Review input exceeds its size limit"
            );
            Ok(bytes)
        }
        return garageaid_backend::review_obd_definition(
            &bounded(Path::new(case), 32 * 1024)?,
            &bounded(Path::new(capture), 256 * 1024)?,
            &bounded(Path::new(candidate), 64 * 1024)?,
            Path::new(catalog),
        );
    }
    anyhow::ensure!(args.is_empty(), "Unknown arguments");
    dotenvy::dotenv().ok();
    let config = Config::from_env()?;
    let address = config.bind.clone();
    let listener = tokio::net::TcpListener::bind(&address).await?;
    eprintln!("GarageAid: server listening {address}");
    let metrics = VoiceMetrics::new("backend")?;
    let monitoring = if let Some(addr) = std::env::var_os("GARAGEAID_LIVE_BACKEND_METRICS_BIND") {
        let addr = addr
            .to_str()
            .ok_or_else(|| anyhow::anyhow!("Invalid metrics bind address"))?;
        let listener = VoiceMetrics::listen(addr.parse()?).await?;
        Some(tokio::spawn(
            axum::serve(listener, metrics.router(config.live_voice_socket.clone())?).into_future(),
        ))
    } else {
        None
    };
    let server = axum::serve(listener, app_with_live_metrics(config, metrics)?)
        .with_graceful_shutdown(async {
            let _ = tokio::signal::ctrl_c().await;
        });
    if let Some(monitoring) = monitoring {
        tokio::select! {
            result = server => result?,
            result = monitoring => result??,
        }
    } else {
        server.await?;
    }
    Ok(())
}
