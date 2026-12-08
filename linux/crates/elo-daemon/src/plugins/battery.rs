use std::sync::{Arc, Mutex};
use std::time::Duration;

use elo_protocol::{Packet, types};
use serde_json::json;
use zbus::proxy;

use super::Plugin;
use crate::daemon::Daemon;
use crate::desktop::DesktopNotification;
use crate::device::DeviceHandle;

#[proxy(
    interface = "org.freedesktop.UPower.Device",
    default_service = "org.freedesktop.UPower",
    default_path = "/org/freedesktop/UPower/devices/DisplayDevice"
)]
trait UPowerDevice {
    #[zbus(property)]
    fn percentage(&self) -> zbus::Result<f64>;
    #[zbus(property)]
    fn state(&self) -> zbus::Result<u32>;
    #[zbus(property)]
    fn is_present(&self) -> zbus::Result<bool>;
}

/// Estados do `UPower` que contam como "na tomada": carregando (1) e carga completa (4).
const CHARGING_STATES: [u32; 2] = [1, 4];
const LOW_THRESHOLD: i64 = 15;

#[derive(Default)]
pub struct Battery {
    local: Mutex<Option<(i64, bool)>>,
}

impl Battery {
    fn build_packet(&self) -> Option<Packet> {
        let (charge, charging) = (*self.local.lock().ok()?)?;
        let threshold = i64::from(charge <= LOW_THRESHOLD && !charging);
        Some(Packet::new(types::BATTERY, json!({ "currentCharge": charge, "isCharging": charging, "thresholdEvent": threshold })))
    }
}

async fn read_local_battery(proxy: &UPowerDeviceProxy<'_>) -> Option<(i64, bool)> {
    if !proxy.is_present().await.ok()? {
        return None;
    }
    #[expect(clippy::cast_possible_truncation, reason = "porcentagem entre 0 e 100")]
    let charge = proxy.percentage().await.ok()?.round() as i64;
    let charging = CHARGING_STATES.contains(&proxy.state().await.ok()?);
    Some((charge, charging))
}

impl Plugin for Battery {
    fn key(&self) -> &'static str {
        "battery"
    }

    fn incoming(&self) -> &'static [&'static str] {
        &[types::BATTERY, types::BATTERY_REQUEST]
    }

    fn outgoing(&self) -> &'static [&'static str] {
        &[types::BATTERY]
    }

    /// Lê a bateria deste computador a cada minuto e avisa os aparelhos quando muda.
    fn start(self: Arc<Self>, daemon: Arc<Daemon>) {
        tokio::spawn(async move {
            let Ok(system) = zbus::Connection::system().await else {
                return;
            };
            let Ok(proxy) = UPowerDeviceProxy::new(&system).await else {
                return;
            };
            loop {
                let current = read_local_battery(&proxy).await;
                let changed = self.local.lock().is_ok_and(|mut local| std::mem::replace(&mut *local, current) != current);
                if let (true, Some(packet)) = (changed, self.build_packet()) {
                    daemon.reachable_devices().iter().for_each(|device| {
                        device.send(packet.clone());
                    });
                }
                tokio::time::sleep(Duration::from_secs(60)).await;
            }
        });
    }

    fn on_connected(self: Arc<Self>, device: &DeviceHandle) {
        if let Some(packet) = self.build_packet() {
            device.send(packet);
        }
    }

    fn on_packet(self: Arc<Self>, device: &DeviceHandle, packet: Packet) {
        if packet.is(types::BATTERY_REQUEST) {
            self.on_connected(device);
            return;
        }
        let charge = packet.body_i64("currentCharge").unwrap_or(-1);
        let charging = packet.body_bool("isCharging").unwrap_or(false);
        device.set_status("battery", json!({ "charge": charge, "isCharging": charging }));
        if packet.body_i64("thresholdEvent") != Some(1) || charging {
            return;
        }
        let notification = DesktopNotification {
            summary: format!("Bateria fraca no {}", device.name()),
            body: format!("{charge}% restantes. Conecte o carregador."),
            icon: "battery-caution".into(),
            ..DesktopNotification::default()
        };
        let notifier = device.daemon.notifier.clone();
        tokio::spawn(async move { notifier.show_simple(notification).await });
    }
}
