//! Comandos deste computador que o celular pode disparar (`~/.config/elo/commands.json`).

use std::sync::Arc;

use elo_protocol::{Packet, types};
use serde_json::{Map, Value, json};

use super::{ActionResult, Plugin};
use crate::config::config_dir;
use crate::device::DeviceHandle;

pub struct RunCommand;

fn read_commands() -> Map<String, Value> {
    std::fs::read_to_string(config_dir().join("commands.json"))
        .ok()
        .and_then(|text| serde_json::from_str(&text).ok())
        .unwrap_or_default()
}

fn build_command_list() -> Packet {
    Packet::new(types::RUN_COMMAND, json!({ "commandList": Value::Object(read_commands()).to_string(), "canAddCommand": false }))
}

impl Plugin for RunCommand {
    fn key(&self) -> &'static str {
        "runcommand"
    }

    fn incoming(&self) -> &'static [&'static str] {
        &[types::RUN_COMMAND_REQUEST]
    }

    fn outgoing(&self) -> &'static [&'static str] {
        &[types::RUN_COMMAND]
    }

    fn actions(&self) -> &'static [&'static str] {
        &["list", "save"]
    }

    fn on_connected(self: Arc<Self>, device: &DeviceHandle) {
        device.send(build_command_list());
    }

    fn on_packet(self: Arc<Self>, device: &DeviceHandle, packet: Packet) {
        let Some(key) = packet.body_str("key") else {
            device.send(build_command_list());
            return;
        };
        let commands = read_commands();
        let Some(command) = commands.get(key).and_then(|entry| entry["command"].as_str()).map(str::to_owned) else {
            return;
        };
        tokio::spawn(async move {
            match tokio::process::Command::new("sh").arg("-c").arg(&command).status().await {
                Ok(status) => tracing::info!("comando remoto terminou: {status}"),
                Err(error) => tracing::warn!("comando remoto falhou: {error}"),
            }
        });
    }

    /// `save` grava `{commands: {id: {name, command}}}` e reenvia a lista a todos.
    fn invoke(self: Arc<Self>, device: DeviceHandle, action: &str, args: Value) -> ActionResult {
        let action = action.to_owned();
        Box::pin(async move {
            if action == "save" {
                let commands = args.get("commands").cloned().unwrap_or_else(|| json!({}));
                std::fs::write(config_dir().join("commands.json"), serde_json::to_vec_pretty(&commands)?)?;
                device.daemon.reachable_devices().iter().for_each(|device| {
                    device.send(build_command_list());
                });
            }
            Ok(Value::Object(read_commands()))
        })
    }
}
