//! API D-Bus `br.com.capivapp.connect.Daemon` em `/br/com/capivapp/connect/Daemon`, usada pelo app GTK e pela linha de comando.
//!
//! Dados estruturados vão como JSON em texto: a interface muda com os plugins, e o JSON evita
//! uma assinatura D-Bus nova a cada campo.

use std::net::IpAddr;
use std::sync::Arc;

use serde_json::{Value, json};
use zbus::interface;
use zbus::object_server::SignalEmitter;

use crate::daemon::Daemon;
use crate::events::DaemonEvent;
use crate::network::Network;

pub const BUS_NAME: &str = "br.com.capivapp.connect.Daemon";
pub const OBJECT_PATH: &str = "/br/com/capivapp/connect/Daemon";

pub struct DaemonInterface {
    pub daemon: Arc<Daemon>,
    pub network: Arc<Network>,
}

fn to_fdo(error: &anyhow::Error) -> zbus::fdo::Error {
    zbus::fdo::Error::Failed(error.to_string())
}

#[interface(name = "br.com.capivapp.connect.Daemon")]
impl DaemonInterface {
    /// `{id, name, type}` deste computador.
    fn local_device(&self) -> String {
        let identity = &self.daemon.local.identity;
        json!({ "id": identity.device_id, "name": identity.device_name, "type": identity.device_type.as_str() }).to_string()
    }

    /// Lista de aparelhos com estado de pareamento, conexão e o `status` de cada plugin.
    fn list_devices(&self) -> String {
        self.daemon.describe_devices().to_string()
    }

    fn list_actions(&self) -> Vec<String> {
        self.daemon.plugins.action_names()
    }

    fn request_pairing(&self, device_id: &str) -> bool {
        self.daemon.request_pairing(device_id)
    }

    fn accept_pairing(&self, device_id: &str) -> bool {
        self.daemon.accept_pairing(device_id)
    }

    fn reject_pairing(&self, device_id: &str) -> bool {
        self.daemon.reject_pairing(device_id)
    }

    fn unpair(&self, device_id: &str) -> bool {
        self.daemon.unpair(device_id)
    }

    /// Anuncia de novo na rede, para achar aparelhos que acabaram de chegar.
    async fn refresh(&self) {
        self.network.announce(&self.daemon).await;
    }

    /// Anuncia direto para um endereço (aparelho em outra sub-rede ou VPN).
    async fn connect_address(&self, address: &str) -> zbus::fdo::Result<()> {
        let address: IpAddr = address.parse().map_err(|_| zbus::fdo::Error::InvalidArgs("endereço inválido".into()))?;
        self.network.announce_to(&self.daemon, address).await.map_err(|error| to_fdo(&error))
    }

    /// Chama a ação `<plugin>.<ação>` com argumentos em JSON e devolve o resultado em JSON.
    async fn invoke(&self, device_id: &str, action: &str, args: &str) -> zbus::fdo::Result<String> {
        let device =
            self.daemon.device(device_id).ok_or_else(|| zbus::fdo::Error::InvalidArgs("aparelho desconhecido".into()))?;
        let args: Value = serde_json::from_str(args).unwrap_or(Value::Null);
        let result = self.daemon.plugins.invoke(device, action, args).await.map_err(|error| to_fdo(&error))?;
        Ok(result.to_string())
    }

    #[zbus(signal)]
    async fn devices_changed(emitter: &SignalEmitter<'_>) -> zbus::Result<()>;

    #[zbus(signal)]
    async fn device_changed(emitter: &SignalEmitter<'_>, device_id: &str) -> zbus::Result<()>;

    #[zbus(signal)]
    async fn pair_requested(emitter: &SignalEmitter<'_>, device_id: &str, name: &str, code: &str) -> zbus::Result<()>;

    #[zbus(signal)]
    async fn notice(emitter: &SignalEmitter<'_>, device_id: &str, kind: &str, data: &str) -> zbus::Result<()>;
}

/// Repassa os eventos do daemon como sinais D-Bus.
pub async fn forward_events(daemon: Arc<Daemon>) -> zbus::Result<()> {
    let emitter = SignalEmitter::new(&daemon.bus, OBJECT_PATH)?.into_owned();
    let mut events = daemon.events.subscribe();
    loop {
        let event = match events.recv().await {
            Ok(event) => event,
            Err(tokio::sync::broadcast::error::RecvError::Lagged(_)) => DaemonEvent::DevicesChanged,
            Err(tokio::sync::broadcast::error::RecvError::Closed) => return Ok(()),
        };
        let result = match &event {
            DaemonEvent::DevicesChanged => DaemonInterface::devices_changed(&emitter).await,
            DaemonEvent::DeviceChanged { device_id } => DaemonInterface::device_changed(&emitter, device_id).await,
            DaemonEvent::PairRequested { device_id, name, code } => {
                DaemonInterface::pair_requested(&emitter, device_id, name, code).await
            }
            DaemonEvent::Notice { device_id, kind, data } => {
                DaemonInterface::notice(&emitter, device_id, kind, &data.to_string()).await
            }
        };
        if let Err(error) = result {
            tracing::debug!("sinal D-Bus falhou: {error}");
        }
    }
}
