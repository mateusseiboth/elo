//! Cliente de `org.freedesktop.Notifications` com ações.

use std::collections::HashMap;
use std::sync::{Arc, Mutex};

use futures_util::StreamExt;
use zbus::Variant;
use zbus::proxy;

#[proxy(
    interface = "org.freedesktop.Notifications",
    default_service = "org.freedesktop.Notifications",
    default_path = "/org/freedesktop/Notifications"
)]
trait Notifications {
    #[allow(clippy::too_many_arguments)]
    fn notify(
        &self,
        app_name: &str,
        replaces_id: u32,
        app_icon: &str,
        summary: &str,
        body: &str,
        actions: &[&str],
        hints: HashMap<&str, Variant<'_>>,
        expire_timeout: i32,
    ) -> zbus::Result<u32>;

    fn close_notification(&self, id: u32) -> zbus::Result<()>;

    #[zbus(signal)]
    fn action_invoked(&self, id: u32, action_key: String) -> zbus::Result<()>;

    #[zbus(signal)]
    fn notification_closed(&self, id: u32, reason: u32) -> zbus::Result<()>;
}

#[derive(Debug, Clone, Copy, Default)]
pub enum Urgency {
    #[default]
    Normal,
    Critical,
}

#[derive(Debug, Clone)]
pub struct DesktopNotification {
    pub app_name: String,
    pub summary: String,
    pub body: String,
    /// Nome de ícone do tema ou caminho de arquivo.
    pub icon: String,
    pub urgency: Urgency,
    /// `(chave, rótulo)`. A chave `default` é o clique na própria notificação.
    pub actions: Vec<(String, String)>,
    pub replaces_id: u32,
    pub transient: bool,
}

impl Default for DesktopNotification {
    fn default() -> DesktopNotification {
        DesktopNotification {
            app_name: "CapivaConnect".into(),
            summary: String::new(),
            body: String::new(),
            icon: "phone".into(),
            urgency: Urgency::Normal,
            actions: Vec::new(),
            replaces_id: 0,
            transient: false,
        }
    }
}

type ActionCallback = Box<dyn Fn(&str) + Send + Sync>;
type ClosedCallback = Box<dyn Fn(u32) + Send + Sync>;

/// Motivo 2 do `NotificationClosed`: o usuário dispensou.
pub const CLOSED_BY_USER: u32 = 2;

pub struct Notifier {
    proxy: NotificationsProxy<'static>,
    on_action: Mutex<HashMap<u32, ActionCallback>>,
    on_closed: Mutex<HashMap<u32, ClosedCallback>>,
}

impl Notifier {
    pub async fn connect(bus: &zbus::Connection) -> zbus::Result<Arc<Notifier>> {
        let proxy = NotificationsProxy::new(bus).await?;
        let notifier = Arc::new(Notifier { proxy, on_action: Mutex::default(), on_closed: Mutex::default() });
        tokio::spawn(notifier.clone().listen_actions());
        tokio::spawn(notifier.clone().listen_closed());
        Ok(notifier)
    }

    pub async fn show(
        &self,
        notification: DesktopNotification,
        on_action: impl Fn(&str) + Send + Sync + 'static,
    ) -> zbus::Result<u32> {
        let id = self.post(&notification).await?;
        lock(&self.on_action).insert(id, Box::new(on_action));
        Ok(id)
    }

    pub async fn show_simple(&self, notification: DesktopNotification) -> zbus::Result<u32> {
        self.post(&notification).await
    }

    /// Avisa quando a notificação some (`reason` = `CLOSED_BY_USER` se o usuário dispensou).
    pub fn on_closed(&self, id: u32, callback: impl Fn(u32) + Send + Sync + 'static) {
        lock(&self.on_closed).insert(id, Box::new(callback));
    }

    pub async fn close(&self, id: u32) {
        let _ = self.proxy.close_notification(id).await;
    }

    async fn post(&self, notification: &DesktopNotification) -> zbus::Result<u32> {
        let actions: Vec<&str> = notification.actions.iter().flat_map(|(key, label)| [key.as_str(), label.as_str()]).collect();
        let urgency: u8 = match notification.urgency {
            Urgency::Normal => 1,
            Urgency::Critical => 2,
        };
        let mut hints: HashMap<&str, Variant<'_>> = HashMap::new();
        hints.insert("urgency", Variant::U8(urgency));
        hints.insert("desktop-entry", Variant::from("br.com.capivapp.connect"));
        if notification.transient {
            hints.insert("transient", Variant::Bool(true));
        }
        if notification.icon.starts_with('/') {
            hints.insert("image-path", Variant::from(notification.icon.as_str()));
        }
        self.proxy
            .notify(
                &notification.app_name,
                notification.replaces_id,
                &notification.icon,
                &notification.summary,
                &notification.body,
                &actions,
                hints,
                -1,
            )
            .await
    }

    async fn listen_actions(self: Arc<Self>) {
        let Ok(mut stream) = self.proxy.receive_action_invoked().await else {
            return;
        };
        while let Some(signal) = stream.next().await {
            let Ok(args) = signal.args() else {
                continue;
            };
            let callback = lock(&self.on_action).remove(&args.id);
            if let Some(callback) = callback {
                callback(&args.action_key);
            }
        }
    }

    async fn listen_closed(self: Arc<Self>) {
        let Ok(mut stream) = self.proxy.receive_notification_closed().await else {
            return;
        };
        while let Some(signal) = stream.next().await {
            let Ok(args) = signal.args() else {
                continue;
            };
            lock(&self.on_action).remove(&args.id);
            let callback = lock(&self.on_closed).remove(&args.id);
            if let Some(callback) = callback {
                callback(args.reason);
            }
        }
    }
}

fn lock<T>(mutex: &Mutex<T>) -> std::sync::MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(std::sync::PoisonError::into_inner)
}
