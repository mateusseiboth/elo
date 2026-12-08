//! Plugins: cada um declara os tipos de pacote que consome e produz e as ações que a interface
//! pode chamar. O registro é um mapa tipo → plugin e ação → plugin (Strategy); nenhum `if` por tipo.

use std::collections::{BTreeSet, HashMap};
use std::future::Future;
use std::pin::Pin;
use std::sync::Arc;

use anyhow::anyhow;
use elo_protocol::Packet;
use serde_json::Value;

use crate::config::Config;
use crate::daemon::Daemon;
use crate::device::DeviceHandle;

mod battery;
mod camera;
mod clipboard;
mod connectivity;
mod contacts;
mod findmyphone;
mod gallery;
mod handoff;
mod lock;
mod mousepad;
mod mpris_control;
mod mpris_remote;
mod notifications;
mod ping;
mod runcommand;
mod screen;
mod send_notifications;
mod share;
mod sms;
mod systemvolume;
mod telephony;

pub type BoxFuture<T> = Pin<Box<dyn Future<Output = T> + Send>>;
pub type ActionResult = BoxFuture<anyhow::Result<Value>>;

pub trait Plugin: Send + Sync + 'static {
    /// Nome estável, usado na configuração (`disabledPlugins`) e nas ações (`<key>.<ação>`).
    fn key(&self) -> &'static str;

    fn incoming(&self) -> &'static [&'static str] {
        &[]
    }

    fn outgoing(&self) -> &'static [&'static str] {
        &[]
    }

    /// Ações expostas pelo D-Bus, sem o prefixo do plugin.
    fn actions(&self) -> &'static [&'static str] {
        &[]
    }

    /// Tarefas globais do plugin (observar players, área de transferência...).
    fn start(self: Arc<Self>, _daemon: Arc<Daemon>) {}

    fn on_connected(self: Arc<Self>, _device: &DeviceHandle) {}

    fn on_disconnected(self: Arc<Self>, _device: &DeviceHandle) {}

    fn on_packet(self: Arc<Self>, _device: &DeviceHandle, _packet: Packet) {}

    fn invoke(self: Arc<Self>, _device: DeviceHandle, action: &str, _args: Value) -> ActionResult {
        let action = action.to_owned();
        Box::pin(async move { Err(anyhow!("ação desconhecida: {action}")) })
    }
}

pub struct PluginRegistry {
    plugins: Vec<Arc<dyn Plugin>>,
    by_packet: HashMap<&'static str, Arc<dyn Plugin>>,
    by_action: HashMap<String, (Arc<dyn Plugin>, &'static str)>,
}

impl PluginRegistry {
    /// Factory: todos os plugins conhecidos, menos os desligados na configuração.
    pub fn build(config: &Config) -> PluginRegistry {
        let all: Vec<Arc<dyn Plugin>> = vec![
            Arc::new(ping::Ping),
            Arc::new(battery::Battery::default()),
            Arc::new(clipboard::Clipboard::default()),
            Arc::new(share::Share),
            Arc::new(notifications::Notifications::default()),
            Arc::new(send_notifications::SendNotifications::default()),
            Arc::new(mpris_control::MprisControl::default()),
            Arc::new(mpris_remote::MprisRemote::default()),
            Arc::new(telephony::Telephony::default()),
            Arc::new(sms::Sms::default()),
            Arc::new(contacts::Contacts),
            Arc::new(findmyphone::FindMyPhone::default()),
            Arc::new(connectivity::Connectivity),
            Arc::new(lock::Lock),
            Arc::new(runcommand::RunCommand),
            Arc::new(systemvolume::SystemVolume),
            Arc::new(gallery::Gallery),
            Arc::new(handoff::Handoff::default()),
            Arc::new(mousepad::Mousepad::default()),
            Arc::new(camera::Camera::default()),
            Arc::new(screen::Screen::default()),
        ];
        let plugins: Vec<Arc<dyn Plugin>> = all.into_iter().filter(|plugin| config.is_plugin_enabled(plugin.key())).collect();
        let by_packet =
            plugins.iter().flat_map(|plugin| plugin.incoming().iter().map(move |kind| (*kind, plugin.clone()))).collect();
        let by_action = plugins
            .iter()
            .flat_map(|plugin| {
                plugin.actions().iter().map(move |action| (format!("{}.{action}", plugin.key()), (plugin.clone(), *action)))
            })
            .collect();
        PluginRegistry { plugins, by_packet, by_action }
    }

    pub fn start(&self, daemon: &Arc<Daemon>) {
        self.plugins.iter().for_each(|plugin| plugin.clone().start(daemon.clone()));
    }

    pub fn incoming_capabilities(&self) -> Vec<String> {
        collect_capabilities(self.plugins.iter().flat_map(|plugin| plugin.incoming()))
    }

    pub fn outgoing_capabilities(&self) -> Vec<String> {
        collect_capabilities(self.plugins.iter().flat_map(|plugin| plugin.outgoing()))
    }

    pub fn dispatch(&self, device: &DeviceHandle, packet: Packet) {
        let Some(plugin) = self.by_packet.get(packet.kind.as_str()) else {
            tracing::debug!("sem plugin para {}", packet.kind);
            return;
        };
        plugin.clone().on_packet(device, packet);
    }

    pub fn notify_connected(&self, device: &DeviceHandle) {
        self.plugins.iter().for_each(|plugin| plugin.clone().on_connected(device));
    }

    pub fn notify_disconnected(&self, device: &DeviceHandle) {
        self.plugins.iter().for_each(|plugin| plugin.clone().on_disconnected(device));
    }

    pub async fn invoke(&self, device: DeviceHandle, action: &str, args: Value) -> anyhow::Result<Value> {
        let (plugin, local_action) = self.by_action.get(action).ok_or_else(|| anyhow!("ação desconhecida: {action}"))?;
        plugin.clone().invoke(device, local_action, args).await
    }

    pub fn action_names(&self) -> Vec<String> {
        let mut names: Vec<String> = self.by_action.keys().cloned().collect();
        names.sort();
        names
    }
}

fn collect_capabilities<'a>(kinds: impl Iterator<Item = &'a &'static str>) -> Vec<String> {
    kinds.map(|kind| (*kind).to_owned()).collect::<BTreeSet<_>>().into_iter().collect()
}

/// Lê um argumento de texto obrigatório de uma ação.
pub(crate) fn require_str<'a>(args: &'a Value, key: &str) -> anyhow::Result<&'a str> {
    args.get(key).and_then(Value::as_str).ok_or_else(|| anyhow!("falta o argumento {key}"))
}

/// Roda um programa e devolve a saída padrão, ou erro com a saída de erro.
pub(crate) async fn run_program(program: &str, args: &[&str]) -> anyhow::Result<String> {
    let output = tokio::process::Command::new(program).args(args).output().await?;
    if !output.status.success() {
        return Err(anyhow!("{program}: {}", String::from_utf8_lossy(&output.stderr).trim()));
    }
    Ok(String::from_utf8_lossy(&output.stdout).into_owned())
}

/// Abre um arquivo ou endereço com o aplicativo padrão.
pub(crate) fn open_with_default_app(target: &str) {
    let target = target.to_owned();
    tokio::spawn(async move {
        if let Err(error) = run_program("gio", &["open", &target]).await {
            tracing::warn!("não abriu {target}: {error}");
        }
    });
}
