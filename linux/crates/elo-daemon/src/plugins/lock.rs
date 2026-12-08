//! Bloquear este computador pelo celular.

use std::sync::Arc;

use elo_protocol::{Packet, types};
use serde_json::json;
use zbus::proxy;

use super::{Plugin, run_program};
use crate::device::DeviceHandle;

#[proxy(interface = "org.gnome.ScreenSaver", default_service = "org.gnome.ScreenSaver", default_path = "/org/gnome/ScreenSaver")]
trait ScreenSaver {
    fn get_active(&self) -> zbus::Result<bool>;
}

pub struct Lock;

async fn is_locked(bus: &zbus::Connection) -> bool {
    match ScreenSaverProxy::new(bus).await {
        Ok(proxy) => proxy.get_active().await.unwrap_or(false),
        Err(_) => false,
    }
}

impl Plugin for Lock {
    fn key(&self) -> &'static str {
        "lock"
    }

    fn incoming(&self) -> &'static [&'static str] {
        &[types::LOCK_REQUEST]
    }

    fn outgoing(&self) -> &'static [&'static str] {
        &[types::LOCK]
    }

    fn on_packet(self: Arc<Self>, device: &DeviceHandle, packet: Packet) {
        let device = device.clone();
        tokio::spawn(async move {
            if packet.body_bool("setLocked") == Some(true) {
                let _ = run_program("loginctl", &["lock-session"]).await;
                tokio::time::sleep(std::time::Duration::from_millis(500)).await;
            }
            let locked = is_locked(&device.daemon.bus).await;
            device.send(Packet::new(types::LOCK, json!({ "isLocked": locked })));
        });
    }
}
