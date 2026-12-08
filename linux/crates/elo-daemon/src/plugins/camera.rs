//! Câmera do celular como webcam deste computador (extensão `kdeconnect.elo.camera`).
//!
//! O H.264 do celular é decodificado pelo `GStreamer` e publicado como câmera do `PipeWire`, que
//! navegadores e apps de videochamada enxergam sem módulo de kernel.

use std::collections::HashMap;
use std::process::Stdio;
use std::sync::{Arc, Mutex};

use elo_protocol::{Packet, types};
use serde_json::{Value, json};

use super::{ActionResult, Plugin};
use crate::device::DeviceHandle;

#[derive(Default)]
pub struct Camera {
    sessions: Arc<Mutex<HashMap<String, tokio::task::AbortHandle>>>,
}

fn build_pipeline(device_name: &str) -> Vec<String> {
    let label: String = device_name
        .chars()
        .map(|char| match char.is_alphanumeric() {
            true => char,
            false => '-',
        })
        .collect();
    [
        "-q", "fdsrc", "fd=0", "!", "h264parse", "!", "avdec_h264", "!", "videoconvert", "!", "pipewiresink", "mode=provide",
    ]
    .iter()
    .map(|part| (*part).to_owned())
    .chain(std::iter::once(format!(
        "stream-properties=props,media.class=Video/Source,media.role=Camera,node.name=elo-camera,node.description=Camera-{label}"
    )))
    .collect()
}

impl Camera {
    fn stop(&self, device: &DeviceHandle) {
        let handle = self.sessions.lock().ok().and_then(|mut sessions| sessions.remove(&device.id));
        if let Some(handle) = handle {
            handle.abort();
        }
        device.set_status("camera", json!({ "active": false }));
    }

    fn start_stream(&self, device: &DeviceHandle, packet: Packet) {
        self.stop(device);
        let stream_device = device.clone();
        let sessions = self.sessions.clone();
        let task = tokio::spawn(async move {
            let result = pipe_to_gstreamer(&stream_device, &packet).await;
            if let Err(error) = result {
                tracing::warn!("webcam parou: {error}");
            }
            sessions.lock().ok().map(|mut sessions| sessions.remove(&stream_device.id));
            stream_device.set_status("camera", json!({ "active": false }));
        });
        if let Ok(mut sessions) = self.sessions.lock() {
            sessions.insert(device.id.clone(), task.abort_handle());
        }
        device.set_status("camera", json!({ "active": true }));
    }
}

async fn pipe_to_gstreamer(device: &DeviceHandle, packet: &Packet) -> anyhow::Result<()> {
    let mut stream = device.open_payload(packet).await?;
    let mut child = tokio::process::Command::new("gst-launch-1.0")
        .args(build_pipeline(&device.name()))
        .stdin(Stdio::piped())
        .kill_on_drop(true)
        .spawn()?;
    let mut stdin = child.stdin.take().ok_or_else(|| anyhow::anyhow!("sem entrada do GStreamer"))?;
    tokio::io::copy(&mut stream, &mut stdin).await?;
    Ok(())
}

impl Plugin for Camera {
    fn key(&self) -> &'static str {
        "camera"
    }

    fn incoming(&self) -> &'static [&'static str] {
        &[types::ELO_CAMERA]
    }

    fn outgoing(&self) -> &'static [&'static str] {
        &[types::ELO_CAMERA_REQUEST]
    }

    fn actions(&self) -> &'static [&'static str] {
        &["start", "stop"]
    }

    fn on_disconnected(self: Arc<Self>, device: &DeviceHandle) {
        self.stop(device);
    }

    fn on_packet(self: Arc<Self>, device: &DeviceHandle, packet: Packet) {
        let is_streaming = packet.body_bool("streaming") == Some(true) && packet.payload_port().is_some();
        match is_streaming {
            true => self.start_stream(device, packet),
            false => self.stop(device),
        }
    }

    fn invoke(self: Arc<Self>, device: DeviceHandle, action: &str, args: Value) -> ActionResult {
        let action = action.to_owned();
        Box::pin(async move {
            let body = if action.as_str() == "start" {
                json!({
                    "start": true,
                    "facing": args["facing"].as_str().unwrap_or("back"),
                    "width": args["width"].as_i64().unwrap_or(1280),
                    "height": args["height"].as_i64().unwrap_or(720),
                    "fps": args["fps"].as_i64().unwrap_or(30),
                })
            } else {
                self.stop(&device);
                json!({ "stop": true })
            };
            Ok(json!({ "sent": device.send(Packet::new(types::ELO_CAMERA_REQUEST, body)) }))
        })
    }
}
