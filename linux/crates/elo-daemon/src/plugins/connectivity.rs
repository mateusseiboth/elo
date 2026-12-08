use std::sync::Arc;

use elo_protocol::{Packet, types};
use serde_json::Value;

use super::Plugin;
use crate::device::DeviceHandle;

/// Sinal da operadora do celular.
pub struct Connectivity;

impl Plugin for Connectivity {
    fn key(&self) -> &'static str {
        "connectivity"
    }

    fn incoming(&self) -> &'static [&'static str] {
        &[types::CONNECTIVITY_REPORT]
    }

    fn on_packet(self: Arc<Self>, device: &DeviceHandle, packet: Packet) {
        let signal = packet.body.get("signalStrengths").cloned().unwrap_or(Value::Null);
        device.set_status("signal", signal);
    }
}
