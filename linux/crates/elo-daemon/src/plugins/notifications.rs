//! Notificações do celular no computador, com ações, resposta e dispensa sincronizada.

use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::{Arc, Mutex};

use elo_protocol::{Packet, types};
use serde_json::{Value, json};

use super::{ActionResult, Plugin, require_str};
use crate::config::cache_dir;
use crate::desktop::{CLOSED_BY_USER, DesktopNotification};
use crate::device::DeviceHandle;

const MAX_LISTED: usize = 50;

#[derive(Default)]
pub struct Notifications {
    /// (aparelho, id remoto) → id da notificação no desktop.
    shown: Arc<Mutex<HashMap<(String, String), u32>>>,
}

impl Notifications {
    fn receive(&self, device: &DeviceHandle, packet: &Packet) {
        let Some(id) = packet.body_str("id").map(str::to_owned) else {
            return;
        };
        if packet.body_bool("isCancel").unwrap_or(false) {
            self.remove(device, &id);
            return;
        }
        let summary = describe_notification(packet);
        update_list(device, |list| {
            list.retain(|item| item["id"] != id.as_str());
            list.insert(0, summary.clone());
            list.truncate(MAX_LISTED);
        });
        if packet.body_bool("silent").unwrap_or(false) {
            return;
        }
        let shown = self.shown.clone();
        let device = device.clone();
        let packet = packet.clone();
        tokio::spawn(async move {
            let icon = find_icon(&device, &packet).await;
            post_desktop_notification(&device, &packet, &id, icon, &shown).await;
        });
    }

    fn remove(&self, device: &DeviceHandle, id: &str) {
        update_list(device, |list| list.retain(|item| item["id"] != id));
        let desktop_id = self.shown.lock().ok().and_then(|mut shown| shown.remove(&(device.id.clone(), id.to_owned())));
        let Some(desktop_id) = desktop_id else {
            return;
        };
        let notifier = device.daemon.notifier.clone();
        tokio::spawn(async move { notifier.close(desktop_id).await });
    }
}

fn describe_notification(packet: &Packet) -> Value {
    json!({
        "id": packet.body_str("id"),
        "appName": packet.body_str("appName"),
        "title": packet.body_str("title"),
        "text": packet.body_str("text"),
        "time": packet.body_str("time"),
        "isClearable": packet.body_bool("isClearable").unwrap_or(false),
        "actions": packet.body_strings("actions"),
        "replyId": packet.body_str("requestReplyId"),
    })
}

fn update_list(device: &DeviceHandle, change: impl FnOnce(&mut Vec<Value>)) {
    let mut list = device.status("notifications").and_then(|value| value.as_array().cloned()).unwrap_or_default();
    change(&mut list);
    device.set_status("notifications", Value::Array(list));
}

/// Ícone do app, guardado pelo hash para não baixar de novo.
async fn find_icon(device: &DeviceHandle, packet: &Packet) -> String {
    let fallback = "phone".to_owned();
    let (Some(hash), Some(_)) = (packet.body_str("payloadHash"), packet.payload_port()) else {
        return fallback;
    };
    let path: PathBuf = cache_dir("icons").join(format!("{}.png", hash.replace(['/', '.'], "")));
    if path.exists() {
        return path.display().to_string();
    }
    match device.download_to(packet, &path).await {
        Ok(path) => path.display().to_string(),
        Err(_) => fallback,
    }
}

async fn post_desktop_notification(
    device: &DeviceHandle,
    packet: &Packet,
    id: &str,
    icon: String,
    shown: &Arc<Mutex<HashMap<(String, String), u32>>>,
) {
    let reply_id = packet.body_str("requestReplyId").map(str::to_owned);
    let remote_actions = packet.body_strings("actions");
    let mut actions: Vec<(String, String)> =
        remote_actions.iter().map(|action| (format!("action:{action}"), action.clone())).collect();
    if reply_id.is_some() {
        actions.insert(0, ("reply".into(), "Responder".into()));
    }
    let title = packet.body_str("title").unwrap_or_default().to_owned();
    let notification = DesktopNotification {
        app_name: packet.body_str("appName").unwrap_or("CapivaConnect").to_owned(),
        summary: title.clone(),
        body: packet.body_str("text").unwrap_or_default().to_owned(),
        icon,
        actions,
        ..DesktopNotification::default()
    };
    let replaces = shown.lock().ok().and_then(|shown| shown.get(&(device.id.clone(), id.to_owned())).copied());
    let notification = DesktopNotification { replaces_id: replaces.unwrap_or(0), ..notification };

    let action_device = device.clone();
    let action_id = id.to_owned();
    let result = device
        .daemon
        .notifier
        .show(notification, move |action| {
            let reply = reply_id.clone().map(|reply_id| (reply_id, title.clone()));
            run_desktop_action(&action_device, &action_id, action, reply);
        })
        .await;
    let Ok(desktop_id) = result else {
        return;
    };
    if let Ok(mut shown) = shown.lock() {
        shown.insert((device.id.clone(), id.to_owned()), desktop_id);
    }
    if packet.body_bool("isClearable").unwrap_or(false) {
        let dismiss_device = device.clone();
        let dismiss_id = id.to_owned();
        device.daemon.notifier.on_closed(desktop_id, move |reason| {
            if reason == CLOSED_BY_USER {
                dismiss_device.send(Packet::new(types::NOTIFICATION_REQUEST, json!({ "cancel": dismiss_id })));
            }
        });
    }
}

fn run_desktop_action(device: &DeviceHandle, id: &str, action: &str, reply: Option<(String, String)>) {
    if let Some(name) = action.strip_prefix("action:") {
        device.send(Packet::new(types::NOTIFICATION_ACTION, json!({ "key": id, "action": name })));
        return;
    }
    let Some((reply_id, title)) = reply.filter(|_| action == "reply") else {
        return;
    };
    open_reply_window(&device.id, &reply_id, &title);
}

/// A resposta é digitada numa janela do app GTK (o GNOME não tem resposta embutida).
fn open_reply_window(device_id: &str, reply_id: &str, title: &str) {
    let spawned =
        std::process::Command::new(crate::desktop::find_gtk_app()).args(["--reply", device_id, reply_id, title]).spawn();
    if let Err(error) = spawned {
        tracing::warn!("não abriu a janela de resposta: {error}");
    }
}

impl Plugin for Notifications {
    fn key(&self) -> &'static str {
        "notifications"
    }

    fn incoming(&self) -> &'static [&'static str] {
        &[types::NOTIFICATION]
    }

    fn outgoing(&self) -> &'static [&'static str] {
        &[types::NOTIFICATION_REQUEST, types::NOTIFICATION_ACTION, types::NOTIFICATION_REPLY]
    }

    fn actions(&self) -> &'static [&'static str] {
        &["reply", "action", "dismiss"]
    }

    fn on_connected(self: Arc<Self>, device: &DeviceHandle) {
        device.send(Packet::new(types::NOTIFICATION_REQUEST, json!({ "request": true })));
    }

    fn on_disconnected(self: Arc<Self>, device: &DeviceHandle) {
        device.set_status("notifications", json!([]));
    }

    fn on_packet(self: Arc<Self>, device: &DeviceHandle, packet: Packet) {
        self.receive(device, &packet);
    }

    fn invoke(self: Arc<Self>, device: DeviceHandle, action: &str, args: Value) -> ActionResult {
        let action = action.to_owned();
        Box::pin(async move {
            let packet = match action.as_str() {
                "reply" => Packet::new(
                    types::NOTIFICATION_REPLY,
                    json!({ "requestReplyId": require_str(&args, "replyId")?, "message": require_str(&args, "message")? }),
                ),
                "action" => Packet::new(
                    types::NOTIFICATION_ACTION,
                    json!({ "key": require_str(&args, "id")?, "action": require_str(&args, "action")? }),
                ),
                _ => {
                    let id = require_str(&args, "id")?;
                    self.remove(&device, id);
                    Packet::new(types::NOTIFICATION_REQUEST, json!({ "cancel": id }))
                }
            };
            Ok(json!({ "sent": device.send(packet) }))
        })
    }
}
