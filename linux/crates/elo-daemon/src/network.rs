//! Descoberta e conexões: anuncia por UDP, conecta a quem se anuncia e atende quem conecta.

use std::collections::HashMap;
use std::net::IpAddr;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use elo_link::{Discovery, accept_from, bind_tcp_listener, connect_to};
use tokio::net::TcpListener;

use crate::daemon::Daemon;

const ANNOUNCE_INTERVAL: Duration = Duration::from_secs(60);
/// Um mesmo aparelho não dispara mais de uma tentativa de conexão nesse intervalo.
const RECONNECT_COOLDOWN: Duration = Duration::from_secs(5);

pub struct Network {
    discovery: Discovery,
    tcp_port: u16,
}

impl Network {
    pub async fn start(daemon: Arc<Daemon>) -> anyhow::Result<Arc<Network>> {
        let (listener, tcp_port) = bind_tcp_listener().await?;
        let network = Arc::new(Network { discovery: Discovery::bind()?, tcp_port });
        tracing::info!("escutando TCP {tcp_port} e UDP {}", elo_link::UDP_PORT);
        tokio::spawn(accept_connections(daemon.clone(), listener));
        tokio::spawn(network.clone().receive_announcements(daemon.clone()));
        tokio::spawn(network.clone().announce_periodically(daemon));
        Ok(network)
    }

    pub async fn announce(&self, daemon: &Daemon) {
        let extra = daemon.config.lock().map_or_default(|config| config.extra_addresses.clone());
        self.discovery.announce(&daemon.local.identity, self.tcp_port, &extra).await;
    }

    pub async fn announce_to(&self, daemon: &Daemon, address: IpAddr) -> anyhow::Result<()> {
        Ok(self.discovery.announce_to(&daemon.local.identity, self.tcp_port, address).await?)
    }

    async fn announce_periodically(self: Arc<Self>, daemon: Arc<Daemon>) {
        loop {
            self.announce(&daemon).await;
            tokio::time::sleep(ANNOUNCE_INTERVAL).await;
        }
    }

    async fn receive_announcements(self: Arc<Self>, daemon: Arc<Daemon>) {
        let attempts: Mutex<HashMap<String, Instant>> = Mutex::default();
        loop {
            let (address, announcement) = match self.discovery.receive(&daemon.local.identity.device_id).await {
                Ok(received) => received,
                Err(error) => {
                    tracing::warn!("descoberta UDP: {error}");
                    tokio::time::sleep(Duration::from_secs(1)).await;
                    continue;
                }
            };
            if daemon.is_connected(&announcement.device_id) || is_cooling_down(&attempts, &announcement.device_id) {
                continue;
            }
            let daemon = daemon.clone();
            let network = self.clone();
            tokio::spawn(async move {
                match connect_to(&daemon.local, daemon.trust.as_ref(), address, &announcement).await {
                    Ok(link) => daemon.attach_link(link),
                    Err(error) => {
                        tracing::debug!("conexão com {address} falhou: {error}; pedindo a conexão reversa");
                        let _ = network.announce_to(&daemon, address).await;
                    }
                }
            });
        }
    }
}

fn is_cooling_down(attempts: &Mutex<HashMap<String, Instant>>, device_id: &str) -> bool {
    let mut attempts = attempts.lock().unwrap_or_else(std::sync::PoisonError::into_inner);
    let now = Instant::now();
    let recent = attempts.get(device_id).is_some_and(|last| now.duration_since(*last) < RECONNECT_COOLDOWN);
    if !recent {
        attempts.insert(device_id.to_owned(), now);
    }
    recent
}

async fn accept_connections(daemon: Arc<Daemon>, listener: TcpListener) {
    loop {
        let Ok((stream, peer)) = listener.accept().await else {
            continue;
        };
        let daemon = daemon.clone();
        tokio::spawn(async move {
            match accept_from(&daemon.local, daemon.trust.as_ref(), stream, peer).await {
                Ok(link) => daemon.attach_link(link),
                Err(error) => tracing::debug!("conexão de {peer} recusada: {error}"),
            }
        });
    }
}
