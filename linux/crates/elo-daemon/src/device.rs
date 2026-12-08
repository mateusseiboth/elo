use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::time::Duration;

use anyhow::{Context, anyhow};
use elo_link::{CertificateDer, PayloadOffer, TlsStream, open_payload};
use elo_protocol::{Identity, Packet};
use serde_json::Value;

use crate::daemon::Daemon;
use crate::events::DaemonEvent;

/// O que um plugin enxerga de um aparelho.
#[derive(Clone)]
pub struct DeviceHandle {
    pub daemon: Arc<Daemon>,
    pub id: String,
}

impl DeviceHandle {
    pub fn new(daemon: Arc<Daemon>, device_id: &str) -> DeviceHandle {
        DeviceHandle { daemon, id: device_id.to_owned() }
    }

    pub fn identity(&self) -> Option<Identity> {
        self.daemon.with_entry(&self.id, |entry| entry.identity.clone())
    }

    pub fn name(&self) -> String {
        self.identity().map_or_default(|identity| identity.device_name)
    }

    pub fn can_receive(&self, kind: &str) -> bool {
        self.identity().is_some_and(|identity| identity.can_receive(kind))
    }

    /// Enfileira o pacote. Falso se o aparelho não está conectado e pareado.
    pub fn send(&self, packet: Packet) -> bool {
        self.daemon.queue_packet(&self.id, packet)
    }

    /// Abre a porta do payload, manda o pacote e espera o outro lado buscar os bytes.
    pub async fn send_with_payload(
        &self,
        packet: Packet,
        source: impl tokio::io::AsyncRead + Unpin,
        size: i64,
    ) -> anyhow::Result<u64> {
        let offer = PayloadOffer::open(&self.daemon.local.credentials, self.certificate()?).await?;
        let packet = packet.with_payload(size, offer.port);
        if !self.send(packet) {
            return Err(anyhow!("aparelho desconectado"));
        }
        Ok(offer.send(source).await?)
    }

    pub async fn send_file(&self, packet: Packet, path: &Path) -> anyhow::Result<u64> {
        let file = tokio::fs::File::open(path).await.with_context(|| path.display().to_string())?;
        let size = i64::try_from(file.metadata().await?.len())?;
        self.send_with_payload(packet, file, size).await
    }

    pub async fn send_bytes(&self, packet: Packet, bytes: Vec<u8>) -> anyhow::Result<u64> {
        let size = i64::try_from(bytes.len())?;
        self.send_with_payload(packet, std::io::Cursor::new(bytes), size).await
    }

    /// Abre o fluxo do payload anunciado no pacote.
    pub async fn open_payload(&self, packet: &Packet) -> anyhow::Result<TlsStream> {
        let port = packet.payload_port().ok_or_else(|| anyhow!("pacote sem payload"))?;
        let address = self.daemon.with_entry(&self.id, |entry| entry.address).flatten().ok_or_else(|| anyhow!("sem endereço"))?;
        Ok(open_payload(&self.daemon.local.credentials, self.certificate()?, address.ip(), port).await?)
    }

    /// Baixa o payload inteiro para `path` (gravando antes num `.part`).
    pub async fn download_to(&self, packet: &Packet, path: &Path) -> anyhow::Result<PathBuf> {
        let mut stream = self.open_payload(packet).await?;
        let partial = path.with_extension("part");
        let mut file = tokio::fs::File::create(&partial).await?;
        tokio::io::copy(&mut stream, &mut file).await?;
        tokio::fs::rename(&partial, path).await?;
        Ok(path.to_path_buf())
    }

    /// Manda e espera a resposta marcada com `key` (ver `PendingReplies`).
    pub async fn request(&self, packet: Packet, key: &str, timeout: Duration) -> anyhow::Result<Packet> {
        let waiter = self.daemon.pending.register(&self.id, key);
        if !self.send(packet) {
            return Err(anyhow!("aparelho desconectado"));
        }
        tokio::time::timeout(timeout, waiter)
            .await
            .map_err(|_| anyhow!("o aparelho não respondeu"))?
            .map_err(|_| anyhow!("pedido cancelado"))
    }

    /// Entrega a resposta a quem a espera. Falso se ninguém esperava.
    pub fn resolve(&self, key: &str, packet: Packet) -> bool {
        self.daemon.pending.resolve(&self.id, key, packet)
    }

    pub fn set_status(&self, key: &str, value: Value) {
        self.daemon.set_status(&self.id, key, value);
    }

    pub fn status(&self, key: &str) -> Option<Value> {
        self.daemon.with_entry(&self.id, |entry| entry.status.get(key).cloned()).flatten()
    }

    pub fn notice(&self, kind: &str, data: Value) {
        self.daemon.emit(DaemonEvent::Notice { device_id: self.id.clone(), kind: kind.to_owned(), data });
    }

    fn certificate(&self) -> anyhow::Result<CertificateDer<'static>> {
        self.daemon
            .with_entry(&self.id, |entry| entry.certificate.clone())
            .flatten()
            .ok_or_else(|| anyhow!("aparelho sem certificado"))
    }
}
