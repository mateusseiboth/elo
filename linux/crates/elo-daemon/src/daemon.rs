//! Estado central: aparelhos conhecidos, links ativos, pareamento e despacho para os plugins.

use std::collections::HashMap;
use std::net::SocketAddr;
use std::sync::{Arc, Mutex, MutexGuard, PoisonError};
use std::time::Duration;

use elo_link::{CertificateDer, Link, LocalDevice, read_public_key};
use elo_protocol::{
    DeviceType, Identity, Packet, PairMessage, PairOutcome, PairState, apply_pair_message, build_pair_request,
    build_pair_response, types, verification_key,
};
use serde_json::{Map, Value, json};
use tokio::sync::{broadcast, mpsc};

use crate::config::Config;
use crate::desktop::Notifier;
use crate::device::DeviceHandle;
use crate::events::DaemonEvent;
use crate::pending::PendingReplies;
use crate::plugins::PluginRegistry;
use crate::trust::{TrustedDevice, TrustedDevices};

const PAIR_TIMEOUT: Duration = Duration::from_secs(30);

pub struct Daemon {
    pub local: LocalDevice,
    pub config: Mutex<Config>,
    pub trust: Arc<TrustedDevices>,
    pub plugins: PluginRegistry,
    pub events: broadcast::Sender<DaemonEvent>,
    pub pending: PendingReplies,
    pub notifier: Arc<Notifier>,
    pub bus: zbus::Connection,
    devices: Mutex<HashMap<String, DeviceEntry>>,
}

pub(crate) struct DeviceEntry {
    pub identity: Identity,
    pub address: Option<SocketAddr>,
    pub certificate: Option<CertificateDer<'static>>,
    pub outbox: Option<mpsc::UnboundedSender<Packet>>,
    pub pair_state: PairState,
    pub status: Map<String, Value>,
    /// Muda a cada link novo: o leitor de um link antigo não derruba o novo.
    pub generation: u64,
}

impl Daemon {
    pub fn new(
        local: LocalDevice,
        config: Config,
        trust: Arc<TrustedDevices>,
        plugins: PluginRegistry,
        notifier: Arc<Notifier>,
        bus: zbus::Connection,
    ) -> Arc<Daemon> {
        let devices = trust.list().into_iter().map(|(id, trusted)| (id.clone(), build_offline_entry(&id, &trusted))).collect();
        Arc::new(Daemon {
            local,
            config: Mutex::new(config),
            trust,
            plugins,
            events: broadcast::channel(256).0,
            pending: PendingReplies::default(),
            notifier,
            bus,
            devices: Mutex::new(devices),
        })
    }

    pub fn emit(&self, event: DaemonEvent) {
        let _ = self.events.send(event);
    }

    pub fn device(self: &Arc<Self>, device_id: &str) -> Option<DeviceHandle> {
        self.lock_devices().contains_key(device_id).then(|| DeviceHandle::new(self.clone(), device_id))
    }

    /// Aparelhos pareados e conectados agora.
    pub fn reachable_devices(self: &Arc<Self>) -> Vec<DeviceHandle> {
        let ids: Vec<String> = self
            .lock_devices()
            .iter()
            .filter(|(_, entry)| entry.pair_state == PairState::Paired && entry.outbox.is_some())
            .map(|(id, _)| id.clone())
            .collect();
        ids.into_iter().map(|id| DeviceHandle::new(self.clone(), &id)).collect()
    }

    pub fn is_connected(&self, device_id: &str) -> bool {
        self.lock_devices().get(device_id).is_some_and(|entry| entry.outbox.is_some())
    }

    pub fn describe_devices(&self) -> Value {
        let devices = self.lock_devices();
        let mut list: Vec<Value> = devices.iter().map(|(id, entry)| self.describe_entry(id, entry)).collect();
        list.sort_by_key(|device| device["name"].as_str().unwrap_or_default().to_lowercase());
        Value::Array(list)
    }

    fn describe_entry(&self, device_id: &str, entry: &DeviceEntry) -> Value {
        json!({
            "id": device_id,
            "name": entry.identity.device_name,
            "type": entry.identity.device_type.as_str(),
            "reachable": entry.outbox.is_some(),
            "paired": entry.pair_state == PairState::Paired,
            "pairState": describe_pair_state(entry.pair_state),
            "verificationCode": self.find_verification_code(entry),
            "address": entry.address.map(|address| address.ip().to_string()),
            "incomingCapabilities": entry.identity.incoming_capabilities,
            "outgoingCapabilities": entry.identity.outgoing_capabilities,
            "status": entry.status,
        })
    }

    fn find_verification_code(&self, entry: &DeviceEntry) -> Option<String> {
        let timestamp = entry.pair_state.pending_timestamp()?;
        let remote_key = read_public_key(entry.certificate.as_ref()?)?;
        Some(verification_key(&self.local.credentials.public_key(), &remote_key, timestamp))
    }

    // ---------------------------------------------------------------- links

    /// Assume um link recém-estabelecido: vira o canal de saída do aparelho e começa a ler.
    pub fn attach_link(self: &Arc<Self>, link: Link) {
        let Link { identity, certificate, address, mut reader, mut writer } = link;
        let device_id = identity.device_id.clone();
        let (outbox, mut queue) = mpsc::unbounded_channel::<Packet>();
        let is_trusted = self.trust.is_trusted(&device_id);

        let generation = {
            let mut devices = self.lock_devices();
            let entry = devices.entry(device_id.clone()).or_insert_with(|| build_entry(identity.clone()));
            entry.identity = identity;
            entry.address = Some(address);
            entry.certificate = Some(certificate);
            entry.outbox = Some(outbox);
            entry.generation += 1;
            entry.pair_state = match is_trusted {
                true => PairState::Paired,
                false => PairState::NotPaired,
            };
            entry.generation
        };
        tracing::info!("conectado: {device_id} em {address}");

        tokio::spawn(async move {
            while let Some(packet) = queue.recv().await {
                if let Err(error) = writer.send(&packet).await {
                    tracing::debug!("envio falhou: {error}");
                    break;
                }
            }
            writer.close().await;
        });

        let daemon = self.clone();
        let reader_id = device_id.clone();
        tokio::spawn(async move {
            loop {
                match reader.read_packet().await {
                    Ok(Some(packet)) => daemon.receive_packet(&reader_id, packet),
                    Ok(None) => break,
                    Err(error) => {
                        tracing::debug!("leitura de {reader_id} terminou: {error}");
                        break;
                    }
                }
            }
            daemon.detach_link(&reader_id, generation);
        });

        if is_trusted {
            self.plugins.notify_connected(&DeviceHandle::new(self.clone(), &device_id));
        }
        self.emit(DaemonEvent::DevicesChanged);
    }

    fn detach_link(self: &Arc<Self>, device_id: &str, generation: u64) {
        let was_paired = {
            let mut devices = self.lock_devices();
            let Some(entry) = devices.get_mut(device_id).filter(|entry| entry.generation == generation) else {
                return;
            };
            entry.outbox = None;
            let was_paired = entry.pair_state == PairState::Paired;
            if !self.trust.is_trusted(device_id) {
                devices.remove(device_id);
            }
            was_paired
        };
        tracing::info!("desconectado: {device_id}");
        if was_paired {
            self.plugins.notify_disconnected(&DeviceHandle::new(self.clone(), device_id));
        }
        self.emit(DaemonEvent::DevicesChanged);
    }

    pub(crate) fn queue_packet(&self, device_id: &str, packet: Packet) -> bool {
        let devices = self.lock_devices();
        let Some(entry) = devices.get(device_id) else {
            return false;
        };
        let may_send = entry.pair_state == PairState::Paired || packet.is(types::PAIR);
        may_send && entry.outbox.as_ref().is_some_and(|outbox| outbox.send(packet).is_ok())
    }

    fn receive_packet(self: &Arc<Self>, device_id: &str, packet: Packet) {
        tracing::debug!("← {device_id} {} {}", packet.kind, truncate_body(&packet));
        if let Some(message) = PairMessage::from_packet(&packet) {
            self.receive_pair_message(device_id, &message);
            return;
        }
        let is_paired = self.lock_devices().get(device_id).is_some_and(|entry| entry.pair_state == PairState::Paired);
        if !is_paired {
            tracing::debug!("{} de aparelho não pareado descartado", packet.kind);
            return;
        }
        self.plugins.dispatch(&DeviceHandle::new(self.clone(), device_id), packet);
    }

    // ------------------------------------------------------------ pareamento

    pub fn request_pairing(self: &Arc<Self>, device_id: &str) -> bool {
        let timestamp = now_seconds();
        let changed = self.update_pair_state(device_id, |state| match state {
            PairState::NotPaired => Some(PairState::Requested { timestamp }),
            _ => None,
        });
        if !changed {
            return self.accept_pairing(device_id);
        }
        self.queue_packet(device_id, build_pair_request(timestamp));
        self.expire_pairing(device_id, timestamp);
        self.emit(DaemonEvent::DevicesChanged);
        true
    }

    pub fn accept_pairing(self: &Arc<Self>, device_id: &str) -> bool {
        let changed = self.update_pair_state(device_id, |state| match state {
            PairState::RequestedByPeer { .. } => Some(PairState::Paired),
            _ => None,
        });
        if !changed {
            return false;
        }
        self.queue_packet(device_id, build_pair_response(true));
        self.complete_pairing(device_id);
        true
    }

    pub fn reject_pairing(self: &Arc<Self>, device_id: &str) -> bool {
        let changed = self.update_pair_state(device_id, |state| match state {
            PairState::RequestedByPeer { .. } | PairState::Requested { .. } => Some(PairState::NotPaired),
            _ => None,
        });
        if changed {
            self.queue_packet(device_id, build_pair_response(false));
            self.emit(DaemonEvent::DevicesChanged);
        }
        changed
    }

    pub fn unpair(self: &Arc<Self>, device_id: &str) -> bool {
        let was_paired = self.update_pair_state(device_id, |state| match state {
            PairState::Paired => Some(PairState::NotPaired),
            _ => None,
        });
        if !was_paired {
            return false;
        }
        self.queue_packet(device_id, build_pair_response(false));
        self.forget_device(device_id);
        true
    }

    fn receive_pair_message(self: &Arc<Self>, device_id: &str, message: &PairMessage) {
        let outcome = {
            let mut devices = self.lock_devices();
            let Some(entry) = devices.get_mut(device_id) else {
                return;
            };
            let (next, outcome) = apply_pair_message(entry.pair_state, message, now_seconds());
            entry.pair_state = next;
            outcome
        };
        match outcome {
            PairOutcome::Nothing => {}
            PairOutcome::IncomingRequest => self.announce_pair_request(device_id),
            PairOutcome::UnpairedAndRequested => {
                self.trust.remove_device(device_id);
                self.announce_pair_request(device_id);
            }
            PairOutcome::Paired => self.complete_pairing(device_id),
            PairOutcome::Rejected => self.emit(DaemonEvent::DevicesChanged),
            PairOutcome::Unpaired => self.forget_device(device_id),
            PairOutcome::ClockSkew => tracing::warn!("pedido de pareamento de {device_id} com relógio fora de hora"),
        }
    }

    fn announce_pair_request(self: &Arc<Self>, device_id: &str) {
        let (name, code, timestamp) = {
            let devices = self.lock_devices();
            let Some(entry) = devices.get(device_id) else {
                return;
            };
            (entry.identity.device_name.clone(), self.find_verification_code(entry), entry.pair_state.pending_timestamp())
        };
        let code = code.unwrap_or_default();
        self.emit(DaemonEvent::PairRequested { device_id: device_id.to_owned(), name: name.clone(), code: code.clone() });
        self.emit(DaemonEvent::DevicesChanged);
        crate::desktop::show_pair_request(self.clone(), device_id.to_owned(), name, code);
        if let Some(timestamp) = timestamp {
            self.expire_pairing(device_id, timestamp);
        }
    }

    fn complete_pairing(self: &Arc<Self>, device_id: &str) {
        let trusted = {
            let devices = self.lock_devices();
            devices.get(device_id).and_then(|entry| {
                let certificate = entry.certificate.as_ref()?;
                Some(TrustedDevice {
                    name: entry.identity.device_name.clone(),
                    device_type: entry.identity.device_type.as_str().to_owned(),
                    certificate: hex::encode(certificate),
                })
            })
        };
        let Some(trusted) = trusted else {
            return;
        };
        tracing::info!("pareado com {device_id}");
        self.trust.save_device(device_id, trusted);
        self.plugins.notify_connected(&DeviceHandle::new(self.clone(), device_id));
        self.emit(DaemonEvent::DevicesChanged);
    }

    fn forget_device(self: &Arc<Self>, device_id: &str) {
        tracing::info!("pareamento desfeito com {device_id}");
        self.trust.remove_device(device_id);
        let is_offline = self.lock_devices().get(device_id).is_some_and(|entry| entry.outbox.is_none());
        if is_offline {
            self.lock_devices().remove(device_id);
        }
        self.plugins.notify_disconnected(&DeviceHandle::new(self.clone(), device_id));
        self.emit(DaemonEvent::DevicesChanged);
    }

    /// Pareamento pendente expira em 30 s se ninguém responder.
    fn expire_pairing(self: &Arc<Self>, device_id: &str, timestamp: i64) {
        let daemon = self.clone();
        let device_id = device_id.to_owned();
        tokio::spawn(async move {
            tokio::time::sleep(PAIR_TIMEOUT).await;
            let expired = daemon.update_pair_state(&device_id, |state| {
                (state.pending_timestamp() == Some(timestamp)).then_some(PairState::NotPaired)
            });
            if expired {
                daemon.emit(DaemonEvent::DevicesChanged);
            }
        });
    }

    fn update_pair_state(&self, device_id: &str, transition: impl FnOnce(PairState) -> Option<PairState>) -> bool {
        let mut devices = self.lock_devices();
        let Some(entry) = devices.get_mut(device_id) else {
            return false;
        };
        let Some(next) = transition(entry.pair_state) else {
            return false;
        };
        entry.pair_state = next;
        true
    }

    // --------------------------------------------------------------- estado

    pub(crate) fn with_entry<T>(&self, device_id: &str, read: impl FnOnce(&DeviceEntry) -> T) -> Option<T> {
        self.lock_devices().get(device_id).map(read)
    }

    pub(crate) fn set_status(&self, device_id: &str, key: &str, value: Value) {
        let changed = {
            let mut devices = self.lock_devices();
            let Some(entry) = devices.get_mut(device_id) else {
                return;
            };
            entry.status.insert(key.to_owned(), value.clone()) != Some(value)
        };
        if changed {
            self.emit(DaemonEvent::DeviceChanged { device_id: device_id.to_owned() });
        }
    }

    fn lock_devices(&self) -> MutexGuard<'_, HashMap<String, DeviceEntry>> {
        self.devices.lock().unwrap_or_else(PoisonError::into_inner)
    }
}

/// Corpo do pacote para o log, cortado para não inundar.
fn truncate_body(packet: &Packet) -> String {
    let body = Value::Object(packet.body.clone()).to_string();
    body.chars().take(300).collect()
}

fn build_entry(identity: Identity) -> DeviceEntry {
    DeviceEntry {
        identity,
        address: None,
        certificate: None,
        outbox: None,
        pair_state: PairState::NotPaired,
        status: Map::new(),
        generation: 0,
    }
}

fn build_offline_entry(device_id: &str, trusted: &TrustedDevice) -> DeviceEntry {
    let identity = Identity {
        device_id: device_id.to_owned(),
        device_name: trusted.name.clone(),
        device_type: DeviceType::parse(&trusted.device_type),
        protocol_version: elo_protocol::PROTOCOL_VERSION,
        incoming_capabilities: Vec::new(),
        outgoing_capabilities: Vec::new(),
    };
    let mut entry = build_entry(identity);
    entry.pair_state = PairState::Paired;
    entry.certificate = hex::decode(&trusted.certificate).ok().map(CertificateDer::from);
    entry
}

fn describe_pair_state(state: PairState) -> &'static str {
    match state {
        PairState::NotPaired => "notPaired",
        PairState::Requested { .. } => "requested",
        PairState::RequestedByPeer { .. } => "requestedByPeer",
        PairState::Paired => "paired",
    }
}

pub fn now_seconds() -> i64 {
    let elapsed = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).unwrap_or_default();
    i64::try_from(elapsed.as_secs()).unwrap_or(i64::MAX)
}

pub fn now_millis() -> i64 {
    now_seconds() * 1000
}
