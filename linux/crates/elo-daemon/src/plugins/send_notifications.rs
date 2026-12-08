//! Notificações do computador no celular. Desligado por padrão (`disabledPlugins`).
//!
//! Observa as chamadas `Notify` no barramento de sessão com uma conexão de monitor.

use std::collections::HashMap;
use std::sync::Arc;
use std::sync::atomic::{AtomicU64, Ordering};

use elo_protocol::{Packet, types};
use futures_util::StreamExt;
use serde_json::json;
use zbus::OwnedVariant;

use super::Plugin;
use crate::daemon::{Daemon, now_millis};

/// Apps cujas notificações não fazem sentido no celular.
const IGNORED_APPS: [&str; 2] = ["CapivaConnect", "KDE Connect"];

type NotifyArgs = (String, u32, String, String, String, Vec<String>, HashMap<String, OwnedVariant>, i32);

#[derive(Default)]
pub struct SendNotifications {
    counter: AtomicU64,
}

impl SendNotifications {
    async fn watch(self: Arc<Self>, daemon: Arc<Daemon>) -> anyhow::Result<()> {
        let monitor = zbus::connection::Builder::session().build().await?;
        let rule = zbus::MatchRule::builder()
            .msg_type(zbus::message::Type::MethodCall)
            .interface("org.freedesktop.Notifications")
            .member("Notify")
            .build()?;
        zbus::fdo::MonitoringProxy::new(&monitor).await?.become_monitor(&[rule], 0).await?;
        let mut messages = zbus::MessageStream::from(&monitor);
        while let Some(Ok(message)) = messages.next().await {
            let Ok((app_name, _, _, summary, body, _, _, _)) = message.body().deserialize::<NotifyArgs>() else {
                continue;
            };
            if IGNORED_APPS.contains(&app_name.as_str()) {
                continue;
            }
            let id = self.counter.fetch_add(1, Ordering::Relaxed);
            let packet = Packet::new(
                types::NOTIFICATION,
                json!({
                    "id": format!("elo-{id}"),
                    "appName": app_name,
                    "title": summary,
                    "text": body,
                    "ticker": format!("{summary}: {body}"),
                    "isClearable": true,
                    "time": now_millis().to_string(),
                    "silent": false,
                }),
            );
            daemon.reachable_devices().iter().filter(|device| device.can_receive(types::NOTIFICATION)).for_each(|device| {
                device.send(packet.clone());
            });
        }
        Ok(())
    }
}

impl Plugin for SendNotifications {
    fn key(&self) -> &'static str {
        "sendnotifications"
    }

    fn outgoing(&self) -> &'static [&'static str] {
        &[types::NOTIFICATION]
    }

    fn start(self: Arc<Self>, daemon: Arc<Daemon>) {
        tokio::spawn(async move {
            if let Err(error) = self.watch(daemon).await {
                tracing::warn!("não deu para observar as notificações deste computador: {error}");
            }
        });
    }
}
