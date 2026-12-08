//! Encontrar: faz o celular tocar, e o celular pode fazer este computador tocar.

use std::collections::HashMap;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use elo_protocol::{Packet, types};
use serde_json::{Value, json};

use super::{ActionResult, Plugin};
use crate::desktop::{DesktopNotification, Urgency};
use crate::device::DeviceHandle;

const RING_SOUND: &str = "/usr/share/sounds/freedesktop/stereo/phone-incoming-call.oga";
const RING_LIMIT: Duration = Duration::from_secs(60);

#[derive(Default)]
pub struct FindMyPhone {
    /// aparelho → tarefa que está tocando aqui.
    ringing: Arc<Mutex<HashMap<String, tokio::task::AbortHandle>>>,
}

impl FindMyPhone {
    fn stop(ringing: &Mutex<HashMap<String, tokio::task::AbortHandle>>, device_id: &str) -> bool {
        let handle = ringing.lock().ok().and_then(|mut ringing| ringing.remove(device_id));
        handle.map(|handle| handle.abort()).is_some()
    }

    fn ring_here(&self, device: &DeviceHandle) {
        if Self::stop(&self.ringing, &device.id) {
            return;
        }
        let task = tokio::spawn(async move {
            let _ = tokio::time::timeout(RING_LIMIT, async {
                loop {
                    let played = tokio::process::Command::new("pw-play").arg(RING_SOUND).kill_on_drop(true).status().await;
                    if played.is_err() {
                        tokio::time::sleep(Duration::from_secs(1)).await;
                    }
                }
            })
            .await;
        });
        if let Ok(mut ringing) = self.ringing.lock() {
            ringing.insert(device.id.clone(), task.abort_handle());
        }
        let notification = DesktopNotification {
            summary: "Procurando este computador".into(),
            body: format!("Pedido do {}", device.name()),
            icon: "find-location".into(),
            urgency: Urgency::Critical,
            actions: vec![("default".into(), "Parar".into()), ("stop".into(), "Parar".into())],
            ..DesktopNotification::default()
        };
        let ringing = self.ringing.clone();
        let device_id = device.id.clone();
        let notifier = device.daemon.notifier.clone();
        tokio::spawn(async move {
            let shown = notifier.show(notification, {
                let ringing = ringing.clone();
                let device_id = device_id.clone();
                move |_| {
                    Self::stop(&ringing, &device_id);
                }
            });
            if let Ok(id) = shown.await {
                notifier.on_closed(id, move |_| {
                    Self::stop(&ringing, &device_id);
                });
            }
        });
    }
}

impl Plugin for FindMyPhone {
    fn key(&self) -> &'static str {
        "findmyphone"
    }

    fn incoming(&self) -> &'static [&'static str] {
        &[types::FIND_MY_PHONE]
    }

    fn outgoing(&self) -> &'static [&'static str] {
        &[types::FIND_MY_PHONE]
    }

    fn actions(&self) -> &'static [&'static str] {
        &["ring"]
    }

    fn on_packet(self: Arc<Self>, device: &DeviceHandle, _packet: Packet) {
        self.ring_here(device);
    }

    fn invoke(self: Arc<Self>, device: DeviceHandle, _action: &str, _args: Value) -> ActionResult {
        Box::pin(async move { Ok(json!({ "sent": device.send(Packet::new(types::FIND_MY_PHONE, json!({}))) })) })
    }
}
