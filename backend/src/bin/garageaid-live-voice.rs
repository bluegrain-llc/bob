use garageaid_backend::{GeminiLiveConfig, gemini_live, voice_metrics::VoiceMetrics};
use std::{
    env, fs,
    os::unix::fs::PermissionsExt,
    path::{Path, PathBuf},
};
use tokio::net::UnixListener;

struct SocketPath(PathBuf);

impl Drop for SocketPath {
    fn drop(&mut self) {
        let _ = fs::remove_file(&self.0);
    }
}

#[tokio::main]
async fn main() -> anyhow::Result<()> {
    dotenvy::dotenv().ok();
    let socket = env::var_os("GARAGEAID_LIVE_VOICE_SOCKET")
        .ok_or_else(|| anyhow::anyhow!("Set GARAGEAID_LIVE_VOICE_SOCKET in a private directory"))?;
    let socket = Path::new(&socket);
    let args: Vec<_> = env::args_os().skip(1).collect();
    if let [flag] = args.as_slice()
        && flag == "--verify-worker"
    {
        return garageaid_backend::verify_worker(socket).await;
    }
    anyhow::ensure!(args.is_empty(), "Unknown arguments");
    let config = GeminiLiveConfig::from_env()?;
    config.validate()?;
    let addr =
        env::var("GARAGEAID_LIVE_VOICE_METRICS_BIND").unwrap_or_else(|_| "127.0.0.1:18788".into());
    let metrics = VoiceMetrics::new("live-voice")?;
    let monitoring = VoiceMetrics::listen(addr.parse()?).await?;
    let monitoring_app = metrics.router(None)?;
    let listener = UnixListener::bind(socket)?;
    let _socket_path = SocketPath(socket.to_owned());
    fs::set_permissions(socket, fs::Permissions::from_mode(0o660))?;

    let mut terminate = tokio::signal::unix::signal(tokio::signal::unix::SignalKind::terminate())?;
    eprintln!("GarageAid Live voice worker ready");
    tokio::select! {
        result = gemini_live::serve(listener, config, metrics.clone()) => result?,
        result = axum::serve(monitoring, monitoring_app) => result?,
        _ = tokio::signal::ctrl_c() => {},
        _ = terminate.recv() => {},
    }
    Ok(())
}
