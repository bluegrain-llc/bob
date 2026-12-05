use bob_backend::{Config, app};

#[tokio::main]
async fn main() -> anyhow::Result<()> {
    dotenvy::dotenv().ok();
    let config = Config::from_env()?;
    let address = config.bind.clone();
    let listener = tokio::net::TcpListener::bind(&address).await?;
    eprintln!("Боб: сервер слушает {address}");
    axum::serve(listener, app(config)?)
        .with_graceful_shutdown(async {
            let _ = tokio::signal::ctrl_c().await;
        })
        .await?;
    Ok(())
}
