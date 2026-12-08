//! `elod`: daemon do Elo no Linux.

mod config;
mod daemon;
mod dbus;
mod desktop;
mod device;
mod events;
mod network;
mod pending;
mod plugins;
mod trust;

use std::sync::Arc;

use elo_link::{Credentials, LocalDevice};
use elo_protocol::{DeviceType, Identity, PROTOCOL_VERSION};

use crate::config::{Config, config_dir};
use crate::daemon::Daemon;
use crate::dbus::{BUS_NAME, DaemonInterface, OBJECT_PATH};
use crate::desktop::Notifier;
use crate::network::Network;
use crate::plugins::PluginRegistry;
use crate::trust::TrustedDevices;

#[tokio::main]
async fn main() -> anyhow::Result<()> {
    tracing_subscriber::fmt()
        .with_env_filter(tracing_subscriber::EnvFilter::try_from_env("ELO_LOG").unwrap_or_else(|_| "info".into()))
        .init();

    let config = Config::load_or_create()?;
    let credentials = Credentials::load_or_create(&config_dir(), &config.device_id)?;
    let plugins = PluginRegistry::build(&config);
    let local = LocalDevice {
        identity: Identity {
            device_id: config.device_id.clone(),
            device_name: config.device_name.clone(),
            device_type: config.device_type.as_deref().map_or_else(detect_device_type, DeviceType::parse),
            protocol_version: PROTOCOL_VERSION,
            incoming_capabilities: plugins.incoming_capabilities(),
            outgoing_capabilities: plugins.outgoing_capabilities(),
        },
        credentials,
    };
    tracing::info!("{} ({})", local.identity.device_name, local.identity.device_id);

    let bus = zbus::Connection::session().await?;
    let notifier = Notifier::connect(&bus).await?;
    let daemon = Daemon::new(local, config, Arc::new(TrustedDevices::load()), plugins, notifier, bus.clone());
    let network = Network::start(daemon.clone()).await?;

    bus.object_server().at(OBJECT_PATH, DaemonInterface { daemon: daemon.clone(), network }).await?;
    bus.request_name(BUS_NAME).await?;
    tokio::spawn(dbus::forward_events(daemon.clone()));
    daemon.plugins.start(&daemon);

    tokio::signal::ctrl_c().await?;
    Ok(())
}

/// Notebook se tiver bateria, desktop se não tiver.
fn detect_device_type() -> DeviceType {
    let has_battery = std::fs::read_dir("/sys/class/power_supply")
        .is_ok_and(|entries| entries.flatten().any(|entry| entry.file_name().to_string_lossy().starts_with("BAT")));
    match has_battery {
        true => DeviceType::Laptop,
        false => DeviceType::Desktop,
    }
}
