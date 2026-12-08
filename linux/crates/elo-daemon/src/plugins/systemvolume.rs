//! Volume e saída de áudio deste computador controlados pelo celular (`PipeWire` via `pactl`).

use std::sync::Arc;

use elo_protocol::{Packet, types};
use serde_json::{Value, json};

use super::{Plugin, run_program};
use crate::device::DeviceHandle;

const MAX_VOLUME: i64 = 65536;

pub struct SystemVolume;

/// Nome legível da saída. Alguns drivers informam o texto "(null)" como descrição: aí vale o
/// apelido do nó ou o nome do aparelho.
fn describe_sink(sink: &Value) -> String {
    let properties = &sink["properties"];
    let candidates = [&sink["description"], &properties["node.nick"], &properties["device.description"], &sink["name"]];
    candidates
        .iter()
        .filter_map(|value| value.as_str())
        .find(|text| !text.is_empty() && *text != "(null)")
        .unwrap_or("Saída de áudio")
        .to_owned()
}

async fn read_sinks() -> Vec<Value> {
    let default_sink = run_program("pactl", &["get-default-sink"]).await.unwrap_or_default().trim().to_owned();
    let listed = run_program("pactl", &["-f", "json", "list", "sinks"]).await.unwrap_or_default();
    let sinks: Vec<Value> = serde_json::from_str(&listed).unwrap_or_default();
    sinks
        .iter()
        .map(|sink| {
            let name = sink["name"].as_str().unwrap_or_default();
            let volume = sink["volume"]
                .as_object()
                .and_then(|channels| channels.values().filter_map(|channel| channel["value"].as_i64()).max())
                .unwrap_or(0);
            json!({
                "name": name,
                "description": describe_sink(sink),
                "muted": sink["mute"].as_bool().unwrap_or(false),
                "volume": volume,
                "maxVolume": MAX_VOLUME,
                "enabled": name == default_sink,
            })
        })
        .collect()
}

async fn apply_request(packet: &Packet) {
    let Some(name) = packet.body_str("name") else {
        return;
    };
    if let Some(volume) = packet.body_i64("volume") {
        let _ = run_program("pactl", &["set-sink-volume", name, &volume.clamp(0, MAX_VOLUME).to_string()]).await;
    }
    if let Some(muted) = packet.body_bool("muted") {
        let _ = run_program("pactl", &["set-sink-mute", name, if muted { "1" } else { "0" }]).await;
    }
    if packet.body_bool("enabled") == Some(true) {
        let _ = run_program("pactl", &["set-default-sink", name]).await;
    }
}

impl Plugin for SystemVolume {
    fn key(&self) -> &'static str {
        "systemvolume"
    }

    fn incoming(&self) -> &'static [&'static str] {
        &[types::SYSTEM_VOLUME_REQUEST]
    }

    fn outgoing(&self) -> &'static [&'static str] {
        &[types::SYSTEM_VOLUME]
    }

    fn on_packet(self: Arc<Self>, device: &DeviceHandle, packet: Packet) {
        let device = device.clone();
        tokio::spawn(async move {
            apply_request(&packet).await;
            device.send(Packet::new(types::SYSTEM_VOLUME, json!({ "sinkList": read_sinks().await })));
        });
    }
}
