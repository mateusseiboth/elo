//! Compartilhar arquivos, links e texto, no estilo `AirDrop`.

use std::path::{Path, PathBuf};
use std::sync::Arc;

use anyhow::anyhow;
use elo_protocol::{Packet, types};
use serde_json::{Value, json};

use super::{ActionResult, Plugin, open_with_default_app, require_str};
use crate::config::downloads_dir;
use crate::daemon::now_millis;
use crate::desktop::DesktopNotification;
use crate::device::DeviceHandle;

#[derive(Default)]
pub struct Share;

type ShareStrategy = fn(&DeviceHandle, &Packet);

/// O primeiro campo presente no corpo decide o que fazer com o pacote.
const RECEIVE_STRATEGIES: [(&str, ShareStrategy); 3] = [("filename", receive_file), ("url", receive_url), ("text", receive_text)];

fn receive_url(device: &DeviceHandle, packet: &Packet) {
    let Some(url) = packet.body_str("url") else {
        return;
    };
    open_with_default_app(url);
    device.notice("share.url", json!({ "url": url }));
}

fn receive_text(device: &DeviceHandle, packet: &Packet) {
    let Some(text) = packet.body_str("text").map(str::to_owned) else {
        return;
    };
    let daemon = device.daemon.clone();
    let name = device.name();
    tokio::spawn(async move {
        super::clipboard::write_session_clipboard(&daemon.bus, text).await;
        let notification = DesktopNotification {
            summary: format!("Texto recebido de {name}"),
            body: "Já está na área de transferência.".into(),
            transient: true,
            ..DesktopNotification::default()
        };
        let _ = daemon.notifier.show_simple(notification).await;
    });
}

fn receive_file(device: &DeviceHandle, packet: &Packet) {
    let filename = sanitize_filename(packet.body_str("filename").unwrap_or("arquivo"));
    let should_open = packet.body_bool("open").unwrap_or(false);
    let device = device.clone();
    let packet = packet.clone();
    tokio::spawn(async move {
        let target = find_free_path(&downloads_dir(), &filename);
        match device.download_to(&packet, &target).await {
            Ok(path) => announce_received_file(&device, &path, should_open).await,
            Err(error) => {
                tracing::warn!("recebimento de {filename} falhou: {error}");
                let notification = DesktopNotification {
                    summary: format!("{filename} não chegou"),
                    body: format!("A conexão com {} caiu. Tente enviar de novo.", device.name()),
                    ..DesktopNotification::default()
                };
                let _ = device.daemon.notifier.show_simple(notification).await;
            }
        }
    });
}

async fn announce_received_file(device: &DeviceHandle, path: &Path, should_open: bool) {
    let uri = format!("file://{}", path.display());
    device.notice("share.received", json!({ "path": path }));
    if should_open {
        open_with_default_app(&uri);
        return;
    }
    let folder = path.parent().map_or_default(|parent| format!("file://{}", parent.display()));
    let notification = DesktopNotification {
        summary: format!("Arquivo recebido de {}", device.name()),
        body: path.file_name().map_or_default(|name| name.to_string_lossy().into_owned()),
        icon: "document-save".into(),
        actions: vec![
            ("default".into(), "Abrir".into()),
            ("open".into(), "Abrir".into()),
            ("folder".into(), "Mostrar na pasta".into()),
        ],
        ..DesktopNotification::default()
    };
    let _ = device
        .daemon
        .notifier
        .show(notification, move |action| {
            let target = match action {
                "folder" => folder.clone(),
                _ => uri.clone(),
            };
            open_with_default_app(&target);
        })
        .await;
}

/// Tira separadores de caminho: o nome vem do outro aparelho.
fn sanitize_filename(name: &str) -> String {
    let base = name.rsplit(['/', '\\']).next().unwrap_or_default().trim_start_matches('.');
    match base.is_empty() {
        true => "arquivo".into(),
        false => base.to_owned(),
    }
}

/// `foto.jpg`, `foto (1).jpg`, `foto (2).jpg`...
fn find_free_path(dir: &Path, filename: &str) -> PathBuf {
    let _ = std::fs::create_dir_all(dir);
    let candidate = dir.join(filename);
    if !candidate.exists() {
        return candidate;
    }
    let path = Path::new(filename);
    let stem = path.file_stem().map_or_default(|stem| stem.to_string_lossy().into_owned());
    let extension = path.extension().map_or_default(|extension| format!(".{}", extension.to_string_lossy()));
    #[expect(clippy::maybe_infinite_iter, reason = "sempre acha um nome livre antes de acabar os números")]
    (1..)
        .map(|index| dir.join(format!("{stem} ({index}){extension}")))
        .find(|candidate| !candidate.exists())
        .expect("sempre há um nome livre")
}

fn read_modified_millis(path: &Path) -> i64 {
    std::fs::metadata(path)
        .and_then(|metadata| metadata.modified())
        .ok()
        .and_then(|time| time.duration_since(std::time::UNIX_EPOCH).ok())
        .and_then(|elapsed| i64::try_from(elapsed.as_millis()).ok())
        .unwrap_or_else(now_millis)
}

async fn send_files(device: DeviceHandle, args: Value) -> anyhow::Result<Value> {
    let paths: Vec<PathBuf> = args
        .get("paths")
        .and_then(Value::as_array)
        .ok_or_else(|| anyhow!("falta o argumento paths"))?
        .iter()
        .filter_map(Value::as_str)
        .map(PathBuf::from)
        .filter(|path| path.is_file())
        .collect();
    if paths.is_empty() {
        return Err(anyhow!("nenhum arquivo para enviar"));
    }
    let total: u64 = paths.iter().filter_map(|path| std::fs::metadata(path).ok()).map(|metadata| metadata.len()).sum();
    let count = paths.len();
    device.send(Packet::new(types::SHARE_REQUEST_UPDATE, json!({ "numberOfFiles": count, "totalPayloadSize": total })));
    let should_open = args.get("open").and_then(Value::as_bool).unwrap_or(false);
    for path in &paths {
        let body = json!({
            "filename": path.file_name().map_or_default(|name| name.to_string_lossy().into_owned()),
            "lastModified": read_modified_millis(path),
            "numberOfFiles": count,
            "totalPayloadSize": total,
            "open": should_open,
        });
        device.send_file(Packet::new(types::SHARE_REQUEST, body), path).await?;
    }
    Ok(json!({ "sent": count, "bytes": total }))
}

impl Plugin for Share {
    fn key(&self) -> &'static str {
        "share"
    }

    fn incoming(&self) -> &'static [&'static str] {
        &[types::SHARE_REQUEST, types::SHARE_REQUEST_UPDATE]
    }

    fn outgoing(&self) -> &'static [&'static str] {
        &[types::SHARE_REQUEST, types::SHARE_REQUEST_UPDATE]
    }

    fn actions(&self) -> &'static [&'static str] {
        &["files", "url", "text"]
    }

    fn on_packet(self: Arc<Self>, device: &DeviceHandle, packet: Packet) {
        if packet.is(types::SHARE_REQUEST_UPDATE) {
            return;
        }
        let strategy = RECEIVE_STRATEGIES.iter().find(|(field, _)| packet.body.contains_key(*field));
        if let Some((_, receive)) = strategy {
            receive(device, &packet);
        }
    }

    fn invoke(self: Arc<Self>, device: DeviceHandle, action: &str, args: Value) -> ActionResult {
        let action = action.to_owned();
        Box::pin(async move {
            match action.as_str() {
                "files" => send_files(device, args).await,
                "url" => Ok(
                    json!({ "sent": device.send(Packet::new(types::SHARE_REQUEST, json!({ "url": require_str(&args, "url")? }))) }),
                ),
                _ => Ok(
                    json!({ "sent": device.send(Packet::new(types::SHARE_REQUEST, json!({ "text": require_str(&args, "text")? }))) }),
                ),
            }
        })
    }
}
