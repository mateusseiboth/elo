//! Integração com a sessão gráfica: notificações e o diálogo de pareamento.

mod clipboard;
mod notifier;

use std::sync::Arc;

pub use clipboard::{ClipboardAccess, ClipboardEvent};
pub use notifier::{CLOSED_BY_USER, DesktopNotification, Notifier, Urgency};

use crate::daemon::Daemon;

/// Notificação com o código de verificação e os botões Aceitar e Recusar.
pub fn show_pair_request(daemon: Arc<Daemon>, device_id: String, name: String, code: String) {
    tokio::spawn(async move {
        let notification = DesktopNotification {
            summary: format!("\"{name}\" quer parear"),
            body: format!("Confira se o código no outro aparelho é {code}."),
            icon: "phone".into(),
            urgency: Urgency::Critical,
            actions: vec![("accept".into(), "Aceitar".into()), ("reject".into(), "Recusar".into())],
            ..DesktopNotification::default()
        };
        let callback_daemon = daemon.clone();
        let result = daemon
            .notifier
            .show(notification, move |action| {
                let accepted = action == "accept";
                match accepted {
                    true => callback_daemon.accept_pairing(&device_id),
                    false => callback_daemon.reject_pairing(&device_id),
                };
            })
            .await;
        if let Err(error) = result {
            tracing::warn!("notificação de pareamento falhou: {error}");
        }
    });
}

/// Caminho do app GTK: ao lado do `elod` (build local) ou no PATH.
pub fn find_gtk_app() -> std::path::PathBuf {
    let sibling = std::env::current_exe().ok().and_then(|exe| exe.parent().map(|dir| dir.join("elo-gtk")));
    sibling.filter(|path| path.exists()).unwrap_or_else(|| "elo-gtk".into())
}
