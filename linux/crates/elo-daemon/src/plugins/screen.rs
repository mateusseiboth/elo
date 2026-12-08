//! Espelhamento e controle da tela do celular (extensão `kdeconnect.elo.screen`).
//!
//! O fluxo H.264 vai pela entrada padrão do visualizador do app GTK, que manda toques e teclas de
//! volta pela ação `screen.input`. Sem o app GTK, abre só para assistir, pelo `GStreamer`.

use std::collections::HashMap;
use std::process::Stdio;
use std::sync::{Arc, Mutex};

use elo_protocol::{Packet, types};
use serde_json::{Value, json};

use super::{ActionResult, Plugin};
use crate::desktop::find_gtk_app;
use crate::device::DeviceHandle;

#[derive(Default)]
pub struct Screen {
    sessions: Arc<Mutex<HashMap<String, tokio::task::AbortHandle>>>,
}

fn spawn_viewer(device: &DeviceHandle, packet: &Packet) -> std::io::Result<tokio::process::Child> {
    let width = packet.body_i64("width").unwrap_or(0).to_string();
    let height = packet.body_i64("height").unwrap_or(0).to_string();
    let gtk = tokio::process::Command::new(find_gtk_app())
        .args(["--mirror", &device.id, &device.name(), &width, &height])
        .stdin(Stdio::piped())
        .kill_on_drop(true)
        .spawn();
    gtk.or_else(|_| {
        tokio::process::Command::new("gst-launch-1.0")
            .args([
                "-q",
                "fdsrc",
                "fd=0",
                "!",
                "h264parse",
                "!",
                "avdec_h264",
                "!",
                "videoconvert",
                "!",
                "autovideosink",
                "sync=false",
            ])
            .stdin(Stdio::piped())
            .kill_on_drop(true)
            .spawn()
    })
}

async fn pipe_to_viewer(device: &DeviceHandle, packet: &Packet) -> anyhow::Result<()> {
    let mut stream = device.open_payload(packet).await?;
    let mut viewer = spawn_viewer(device, packet)?;
    let mut stdin = viewer.stdin.take().ok_or_else(|| anyhow::anyhow!("visualizador sem entrada"))?;
    tokio::select! {
        copied = tokio::io::copy(&mut stream, &mut stdin) => { copied?; }
        _ = viewer.wait() => {}
    }
    Ok(())
}

impl Screen {
    fn stop(&self, device: &DeviceHandle) {
        let handle = self.sessions.lock().ok().and_then(|mut sessions| sessions.remove(&device.id));
        if let Some(handle) = handle {
            handle.abort();
        }
        device.set_status("screen", json!({ "active": false }));
    }

    fn start_viewer(&self, device: &DeviceHandle, packet: Packet) {
        self.stop(device);
        let viewer_device = device.clone();
        let sessions = self.sessions.clone();
        let task = tokio::spawn(async move {
            if let Err(error) = pipe_to_viewer(&viewer_device, &packet).await {
                tracing::warn!("espelhamento parou: {error}");
            }
            sessions.lock().ok().map(|mut sessions| sessions.remove(&viewer_device.id));
            viewer_device.send(Packet::new(types::ELO_SCREEN_REQUEST, json!({ "stop": true })));
            viewer_device.set_status("screen", json!({ "active": false }));
        });
        if let Ok(mut sessions) = self.sessions.lock() {
            sessions.insert(device.id.clone(), task.abort_handle());
        }
        device.set_status("screen", json!({ "active": true }));
    }
}

impl Plugin for Screen {
    fn key(&self) -> &'static str {
        "screen"
    }

    fn incoming(&self) -> &'static [&'static str] {
        &[types::ELO_SCREEN]
    }

    fn outgoing(&self) -> &'static [&'static str] {
        &[types::ELO_SCREEN_REQUEST, types::ELO_SCREEN_INPUT]
    }

    fn actions(&self) -> &'static [&'static str] {
        &["start", "stop", "input"]
    }

    fn on_disconnected(self: Arc<Self>, device: &DeviceHandle) {
        self.stop(device);
    }

    fn on_packet(self: Arc<Self>, device: &DeviceHandle, packet: Packet) {
        let is_streaming = packet.body_bool("streaming") == Some(true) && packet.payload_port().is_some();
        match is_streaming {
            true => self.start_viewer(device, packet),
            false => self.stop(device),
        }
    }

    fn invoke(self: Arc<Self>, device: DeviceHandle, action: &str, args: Value) -> ActionResult {
        let action = action.to_owned();
        Box::pin(async move {
            let packet = match action.as_str() {
                "start" => Packet::new(
                    types::ELO_SCREEN_REQUEST,
                    json!({ "start": true, "maxSize": args["maxSize"].as_i64().unwrap_or(1600), "bitrate": args["bitrate"].as_i64().unwrap_or(8_000_000) }),
                ),
                "input" => Packet::new(types::ELO_SCREEN_INPUT, args),
                _ => {
                    self.stop(&device);
                    Packet::new(types::ELO_SCREEN_REQUEST, json!({ "stop": true }))
                }
            };
            Ok(json!({ "sent": device.send(packet) }))
        })
    }
}
