use std::sync::Arc;

use elo_protocol::{Packet, types};
use serde_json::{Value, json};

use super::{ActionResult, Plugin};
use crate::desktop::DesktopNotification;
use crate::device::DeviceHandle;

pub struct Ping;

impl Plugin for Ping {
    fn key(&self) -> &'static str {
        "ping"
    }

    fn incoming(&self) -> &'static [&'static str] {
        &[types::PING]
    }

    fn outgoing(&self) -> &'static [&'static str] {
        &[types::PING]
    }

    fn actions(&self) -> &'static [&'static str] {
        &["send"]
    }

    fn on_packet(self: Arc<Self>, device: &DeviceHandle, packet: Packet) {
        let notification = DesktopNotification {
            summary: device.name(),
            body: packet.body_str("message").unwrap_or("Ping!").to_owned(),
            ..DesktopNotification::default()
        };
        let notifier = device.daemon.notifier.clone();
        tokio::spawn(async move { notifier.show_simple(notification).await });
    }

    fn invoke(self: Arc<Self>, device: DeviceHandle, _action: &str, args: Value) -> ActionResult {
        Box::pin(async move {
            let body = args.get("message").map_or_else(|| json!({}), |message| json!({ "message": message }));
            Ok(json!({ "sent": device.send(Packet::new(types::PING, body)) }))
        })
    }
}
