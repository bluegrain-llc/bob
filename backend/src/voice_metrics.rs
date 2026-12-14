use axum::{Router, extract::State, http::StatusCode, response::IntoResponse, routing::get};
use prometheus::{
    Encoder, HistogramOpts, HistogramVec, IntCounterVec, IntGauge, Opts, Registry, TextEncoder,
};
use std::{collections::BTreeMap, net::SocketAddr, path::PathBuf, time::Instant};
use uuid::Uuid;

#[derive(Clone)]
pub struct VoiceMetrics {
    service: &'static str,
    registry: Registry,
    durations: HistogramVec,
    outcomes: IntCounterVec,
    active: IntGauge,
}

impl VoiceMetrics {
    pub fn new(service: &'static str) -> anyhow::Result<Self> {
        let registry = Registry::new();
        #[cfg(target_os = "linux")]
        registry.register(Box::new(
            prometheus::process_collector::ProcessCollector::for_self(),
        ))?;
        let durations = HistogramVec::new(
            HistogramOpts::new(
                "garageaid_live_stage_duration_seconds",
                "Live voice stage latency",
            )
            .buckets(vec![
                0.005, 0.02, 0.05, 0.1, 0.25, 0.5, 1., 2., 3., 5., 10., 20., 45., 90., 150.,
            ]),
            &["stage"],
        )?;
        let outcomes = IntCounterVec::new(
            Opts::new(
                "garageaid_live_requests_total",
                "Finished live voice requests by outcome",
            ),
            &["outcome"],
        )?;
        let active = IntGauge::new(
            "garageaid_live_active_requests",
            "Active live voice requests",
        )?;
        registry.register(Box::new(durations.clone()))?;
        registry.register(Box::new(outcomes.clone()))?;
        registry.register(Box::new(active.clone()))?;
        Ok(Self {
            service,
            registry,
            durations,
            outcomes,
            active,
        })
    }

    pub fn router(&self, worker_socket: Option<PathBuf>) -> anyhow::Result<Router> {
        let worker = if let Some(socket) = worker_socket {
            let reachable = IntGauge::new(
                "garageaid_live_worker_reachable",
                "Whether the backend can reach a compatible live voice worker",
            )?;
            self.registry.register(Box::new(reachable.clone()))?;
            Some((socket, reachable))
        } else {
            None
        };
        Ok(Router::new()
            .route("/metrics", get(Self::scrape))
            .route("/readyz", get(|| async { StatusCode::NO_CONTENT }))
            .with_state((self.clone(), worker)))
    }

    async fn scrape(
        State((metrics, worker)): State<(Self, Option<(PathBuf, IntGauge)>)>,
    ) -> impl IntoResponse {
        if let Some((socket, reachable)) = worker {
            reachable.set(i64::from(super::live_voice::connect(&socket).await.is_ok()));
        }
        let encoder = TextEncoder::new();
        let mut body = Vec::new();
        match encoder.encode(&metrics.registry.gather(), &mut body) {
            Ok(()) => (
                StatusCode::OK,
                [("content-type", "text/plain; version=0.0.4")],
                body,
            ),
            Err(_) => (
                StatusCode::INTERNAL_SERVER_ERROR,
                [("content-type", "text/plain")],
                Vec::new(),
            ),
        }
    }

    pub(crate) fn observe(&self, stage: &'static str, started: Instant) {
        self.durations
            .with_label_values(&[stage])
            .observe(started.elapsed().as_secs_f64());
    }

    pub async fn listen(addr: SocketAddr) -> anyhow::Result<tokio::net::TcpListener> {
        anyhow::ensure!(
            addr.ip().is_loopback(),
            "Voice monitoring must bind to loopback"
        );
        Ok(tokio::net::TcpListener::bind(addr).await?)
    }

    pub(crate) fn track(&self, request_id: Uuid) -> Trace {
        self.active.inc();
        Trace {
            metrics: self.clone(),
            request_id,
            started: Instant::now(),
            last_stage: "start",
            pending_preparation: false,
            timings: BTreeMap::new(),
            outcome: None,
        }
    }
}

pub(crate) struct Trace {
    metrics: VoiceMetrics,
    request_id: Uuid,
    started: Instant,
    last_stage: &'static str,
    pending_preparation: bool,
    timings: BTreeMap<&'static str, u64>,
    outcome: Option<&'static str>,
}

impl Trace {
    pub(crate) fn begin(&mut self, stage: &'static str) -> Instant {
        self.last_stage = stage;
        Instant::now()
    }

    pub(crate) fn observe(&mut self, stage: &'static str, started: Instant) {
        let elapsed = started.elapsed();
        self.metrics
            .durations
            .with_label_values(&[stage])
            .observe(elapsed.as_secs_f64());
        *self.timings.entry(stage).or_default() += elapsed.as_millis() as u64;
    }

    pub(crate) fn milestone(&mut self, stage: &'static str) {
        self.milestone_since(stage, self.started);
    }

    pub(crate) fn milestone_since(&mut self, stage: &'static str, started: Instant) {
        if !self.timings.contains_key(stage) {
            self.observe(stage, started);
        }
    }

    pub(crate) fn mark_preparation(&mut self) {
        self.pending_preparation = true;
    }

    pub(crate) fn activate_prepared(&mut self, request_id: Uuid) {
        self.pending_preparation = false;
        self.request_id = request_id;
        self.started = Instant::now();
        self.last_stage = "prepared_session";
    }

    pub(crate) fn outcome(&mut self, outcome: &'static str) {
        self.outcome = Some(outcome);
    }

    pub(crate) fn finish(&mut self, outcome: &'static str) {
        self.outcome.get_or_insert(outcome);
    }
}

impl Drop for Trace {
    fn drop(&mut self) {
        let total_stage = if self.pending_preparation {
            "preparation_total"
        } else {
            "total"
        };
        self.observe(total_stage, self.started);
        let outcome = self.outcome.unwrap_or("cancelled");
        self.metrics.active.dec();
        self.metrics.outcomes.with_label_values(&[outcome]).inc();
        eprintln!(
            "{}",
            serde_json::json!({
                "event": "live_voice_request",
                "service": self.metrics.service,
                "request_id": self.request_id,
                "outcome": outcome,
                "last_stage": self.last_stage,
                "durations_ms": self.timings,
            })
        );
    }
}
