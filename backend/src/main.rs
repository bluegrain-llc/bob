use garageaid_backend::{Config, app};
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
    axum::serve(listener, app(config)?)
        .with_graceful_shutdown(async {
            let _ = tokio::signal::ctrl_c().await;
        })
        .await?;
    Ok(())
}
