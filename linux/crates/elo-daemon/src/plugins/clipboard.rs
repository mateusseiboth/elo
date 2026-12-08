use std::sync::{Arc, Mutex, OnceLock};

use elo_protocol::{Packet, types};
use serde_json::{Value, json};

use super::{ActionResult, Plugin};
use crate::daemon::{Daemon, now_millis};
use crate::desktop::ClipboardAccess;
use crate::device::DeviceHandle;

/// Área de transferência universal: o que se copia num aparelho aparece no outro.
#[derive(Default)]
pub struct Clipboard {
    access: OnceLock<ClipboardAccess>,
    /// Último conteúdo conhecido e quando mudou (ms), para não devolver o eco.
    last: Mutex<(String, i64)>,
}

impl Clipboard {
    /// Registra o texto; falso se já era o conteúdo atual.
    fn remember(&self, text: &str, timestamp: i64) -> bool {
        let Ok(mut last) = self.last.lock() else {
            return false;
        };
        if last.0 == text {
            return false;
        }
        *last = (text.to_owned(), timestamp);
        true
    }

    fn apply_remote(&self, text: String) {
        if !self.remember(&text, now_millis()) {
            return;
        }
        let Some(access) = self.access.get().cloned() else {
            return;
        };
        tokio::spawn(async move { access.write(text).await });
    }
}

impl Plugin for Clipboard {
    fn key(&self) -> &'static str {
        "clipboard"
    }

    fn incoming(&self) -> &'static [&'static str] {
        &[types::CLIPBOARD, types::CLIPBOARD_CONNECT]
    }

    fn outgoing(&self) -> &'static [&'static str] {
        &[types::CLIPBOARD, types::CLIPBOARD_CONNECT]
    }

    fn actions(&self) -> &'static [&'static str] {
        &["send"]
    }

    fn start(self: Arc<Self>, daemon: Arc<Daemon>) {
        tokio::spawn(async move {
            let access = ClipboardAccess::detect(&daemon.bus).await;
            let mut changes = access.watch();
            let _ = self.access.set(access);
            while let Some(text) = changes.recv().await {
                if text.is_empty() || !self.remember(&text, now_millis()) {
                    continue;
                }
                let packet = Packet::new(types::CLIPBOARD, json!({ "content": text }));
                daemon.reachable_devices().iter().for_each(|device| {
                    device.send(packet.clone());
                });
            }
        });
    }

    fn on_connected(self: Arc<Self>, device: &DeviceHandle) {
        let Ok((content, timestamp)) = self.last.lock().map(|last| last.clone()) else {
            return;
        };
        if content.is_empty() {
            return;
        }
        device.send(Packet::new(types::CLIPBOARD_CONNECT, json!({ "content": content, "timestamp": timestamp })));
    }

    fn on_packet(self: Arc<Self>, _device: &DeviceHandle, packet: Packet) {
        let Some(content) = packet.body_str("content").map(str::to_owned) else {
            return;
        };
        let local_timestamp = self.last.lock().map_or(0, |last| last.1);
        let is_stale = packet.is(types::CLIPBOARD_CONNECT)
            && packet.body_i64("timestamp").is_none_or(|timestamp| timestamp == 0 || timestamp < local_timestamp);
        if is_stale {
            return;
        }
        self.apply_remote(content);
    }

    /// Manda o conteúdo atual na hora (para quando não há como observar mudanças).
    fn invoke(self: Arc<Self>, device: DeviceHandle, _action: &str, _args: Value) -> ActionResult {
        Box::pin(async move {
            let access = self.access.get().cloned().ok_or_else(|| anyhow::anyhow!("área de transferência indisponível"))?;
            let text = access.read().await.unwrap_or_default();
            self.remember(&text, now_millis());
            Ok(json!({ "sent": device.send(Packet::new(types::CLIPBOARD, json!({ "content": text }))) }))
        })
    }
}

/// Grava texto na área de transferência da sessão (usado pelo compartilhamento de texto).
pub async fn write_session_clipboard(bus: &zbus::Connection, text: String) {
    ClipboardAccess::detect(bus).await.write(text).await;
}
