//! Chamadas do celular no computador: aviso com atender, recusar e silenciar, e a música do
//! computador pausa enquanto a ligação durar.

use std::collections::HashMap;
use std::sync::{Arc, Mutex};

use elo_protocol::{Packet, types};
use serde_json::{Value, json};
use tokio::sync::Mutex as AsyncMutex;

use super::mpris_control::{pause_playing, resume_players};
use super::{ActionResult, Plugin};
use crate::desktop::{DesktopNotification, Urgency};
use crate::device::DeviceHandle;

#[derive(Default)]
pub struct Telephony {
    /// aparelho → notificação de chamada aberta.
    ringing: Arc<Mutex<HashMap<String, u32>>>,
    /// Players pausados pela chamada, para retomar quando ela acabar.
    paused: Arc<AsyncMutex<Option<Vec<String>>>>,
}

type EventStrategy = fn(&Telephony, &DeviceHandle, &Packet);

const EVENT_STRATEGIES: [(&str, EventStrategy); 3] =
    [("ringing", Telephony::on_ringing), ("talking", Telephony::on_talking), ("missedCall", Telephony::on_missed_call)];

fn describe_caller(packet: &Packet) -> String {
    let number = packet.body_str("phoneNumber").unwrap_or_default();
    packet.body_str("contactName").filter(|name| !name.is_empty()).unwrap_or(number).to_owned()
}

impl Telephony {
    fn on_ringing(&self, device: &DeviceHandle, packet: &Packet) {
        if packet.body_bool("isCancel").unwrap_or(false) {
            self.close_ringing(device);
            self.resume_media(device);
            return;
        }
        self.pause_media(device);
        let caller = describe_caller(packet);
        let mut actions = vec![("mute".to_owned(), "Silenciar".to_owned())];
        if device.can_receive(types::ELO_TELEPHONY_ACTION) {
            actions.insert(0, ("answer".into(), "Atender".into()));
            actions.push(("reject".into(), "Recusar".into()));
        }
        let notification = DesktopNotification {
            summary: format!("{caller} está ligando"),
            body: format!("No {}", device.name()),
            icon: "call-start".into(),
            urgency: Urgency::Critical,
            actions,
            ..DesktopNotification::default()
        };
        let ringing = self.ringing.clone();
        let device = device.clone();
        tokio::spawn(async move {
            let action_device = device.clone();
            let shown = device.daemon.notifier.show(notification, move |action| send_call_action(&action_device, action)).await;
            if let (Ok(id), Ok(mut ringing)) = (shown, ringing.lock()) {
                ringing.insert(device.id.clone(), id);
            }
        });
    }

    fn on_talking(&self, device: &DeviceHandle, packet: &Packet) {
        self.close_ringing(device);
        match packet.body_bool("isCancel").unwrap_or(false) {
            true => self.resume_media(device),
            false => self.pause_media(device),
        }
    }

    fn on_missed_call(&self, device: &DeviceHandle, packet: &Packet) {
        self.close_ringing(device);
        self.resume_media(device);
        if packet.body_bool("isCancel").unwrap_or(false) {
            return;
        }
        let notification = DesktopNotification {
            summary: format!("Chamada perdida de {}", describe_caller(packet)),
            body: format!("No {}", device.name()),
            icon: "call-missed".into(),
            ..DesktopNotification::default()
        };
        let notifier = device.daemon.notifier.clone();
        tokio::spawn(async move { notifier.show_simple(notification).await });
    }

    fn close_ringing(&self, device: &DeviceHandle) {
        let id = self.ringing.lock().ok().and_then(|mut ringing| ringing.remove(&device.id));
        let Some(id) = id else {
            return;
        };
        let notifier = device.daemon.notifier.clone();
        tokio::spawn(async move { notifier.close(id).await });
    }

    fn pause_media(&self, device: &DeviceHandle) {
        let paused = self.paused.clone();
        let bus = device.daemon.bus.clone();
        tokio::spawn(async move {
            let mut paused = paused.lock().await;
            if paused.is_none() {
                *paused = Some(pause_playing(&bus).await);
            }
        });
    }

    fn resume_media(&self, device: &DeviceHandle) {
        let paused = self.paused.clone();
        let bus = device.daemon.bus.clone();
        tokio::spawn(async move {
            let names = paused.lock().await.take();
            if let Some(names) = names {
                resume_players(&bus, names).await;
            }
        });
    }
}

fn send_call_action(device: &DeviceHandle, action: &str) {
    let packet = match action {
        "mute" => Packet::new(types::TELEPHONY_REQUEST_MUTE, json!({})),
        "answer" | "reject" | "hangup" => Packet::new(types::ELO_TELEPHONY_ACTION, json!({ "action": action })),
        _ => return,
    };
    device.send(packet);
}

impl Plugin for Telephony {
    fn key(&self) -> &'static str {
        "telephony"
    }

    fn incoming(&self) -> &'static [&'static str] {
        &[types::TELEPHONY]
    }

    fn outgoing(&self) -> &'static [&'static str] {
        &[types::TELEPHONY_REQUEST_MUTE, types::ELO_TELEPHONY_ACTION]
    }

    fn actions(&self) -> &'static [&'static str] {
        &["mute", "answer", "reject", "hangup", "call"]
    }

    fn on_packet(self: Arc<Self>, device: &DeviceHandle, packet: Packet) {
        let event = packet.body_str("event").unwrap_or_default();
        let cancelled = packet.body_bool("isCancel").unwrap_or(false);
        let call = match cancelled {
            true => Value::Null,
            false => json!({ "event": event, "caller": describe_caller(&packet), "phoneNumber": packet.body_str("phoneNumber") }),
        };
        device.set_status("call", call);
        let strategy = EVENT_STRATEGIES.iter().find(|(name, _)| *name == event);
        if let Some((_, handle)) = strategy {
            handle(&self, device, &packet);
        }
    }

    fn invoke(self: Arc<Self>, device: DeviceHandle, action: &str, args: Value) -> ActionResult {
        let action = action.to_owned();
        Box::pin(async move {
            if action == "call" {
                let number = super::require_str(&args, "number")?;
                let packet = Packet::new(types::ELO_TELEPHONY_ACTION, json!({ "action": "call", "number": number }));
                return Ok(json!({ "sent": device.send(packet) }));
            }
            send_call_action(&device, &action);
            Ok(json!({ "sent": true }))
        })
    }
}
