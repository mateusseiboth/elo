//! Handoff (extensão `kdeconnect.elo.handoff`): "continuar no outro aparelho". O pacote só
//! sugere; nada abre sem o usuário tocar.

use std::collections::HashMap;
use std::sync::{Arc, Mutex};

use elo_protocol::{Packet, types};
use serde_json::{Value, json};

use super::{ActionResult, Plugin, open_with_default_app};
use crate::desktop::DesktopNotification;
use crate::device::DeviceHandle;

#[derive(Default)]
pub struct Handoff {
    shown: Arc<Mutex<HashMap<String, u32>>>,
}

impl Handoff {
    fn clear(&self, device: &DeviceHandle) {
        device.set_status("handoff", Value::Null);
        let id = self.shown.lock().ok().and_then(|mut shown| shown.remove(&device.id));
        let Some(id) = id else {
            return;
        };
        let notifier = device.daemon.notifier.clone();
        tokio::spawn(async move { notifier.close(id).await });
    }

    fn suggest(&self, device: &DeviceHandle, packet: &Packet) {
        let url = packet.body_str("url").map(str::to_owned);
        let text = packet.body_str("text").map(str::to_owned);
        let title = packet.body_str("title").or(url.as_deref()).unwrap_or("Atividade").to_owned();
        device.set_status("handoff", json!({ "title": title, "url": url, "text": text, "app": packet.body_str("app") }));
        let notification = DesktopNotification {
            summary: format!("Continuar do {}", device.name()),
            body: title,
            icon: "view-paged".into(),
            actions: vec![("default".into(), "Abrir".into()), ("open".into(), "Abrir".into())],
            ..DesktopNotification::default()
        };
        let shown = self.shown.clone();
        let device = device.clone();
        tokio::spawn(async move {
            let bus = device.daemon.bus.clone();
            let result = device
                .daemon
                .notifier
                .show(notification, move |_| {
                    if let Some(url) = &url {
                        open_with_default_app(url);
                        return;
                    }
                    let (Some(text), bus) = (text.clone(), bus.clone()) else {
                        return;
                    };
                    tokio::spawn(async move { super::clipboard::write_session_clipboard(&bus, text).await });
                })
                .await;
            if let (Ok(id), Ok(mut shown)) = (result, shown.lock()) {
                shown.insert(device.id.clone(), id);
            }
        });
    }
}

impl Plugin for Handoff {
    fn key(&self) -> &'static str {
        "handoff"
    }

    fn incoming(&self) -> &'static [&'static str] {
        &[types::ELO_HANDOFF]
    }

    fn outgoing(&self) -> &'static [&'static str] {
        &[types::ELO_HANDOFF]
    }

    fn actions(&self) -> &'static [&'static str] {
        &["send", "clear"]
    }

    fn on_packet(self: Arc<Self>, device: &DeviceHandle, packet: Packet) {
        match packet.body_bool("clear").unwrap_or(false) {
            true => self.clear(device),
            false => self.suggest(device, &packet),
        }
    }

    fn invoke(self: Arc<Self>, device: DeviceHandle, action: &str, args: Value) -> ActionResult {
        let action = action.to_owned();
        Box::pin(async move {
            let body = match action.as_str() {
                "send" => {
                    let kind = match args.get("url").is_some() {
                        true => "url",
                        false => "text",
                    };
                    json!({ "kind": kind, "url": args["url"], "text": args["text"], "title": args["title"], "app": "CapivaConnect" })
                }
                _ => json!({ "clear": true }),
            };
            Ok(json!({ "sent": device.send(Packet::new(types::ELO_HANDOFF, body)) }))
        })
    }
}
