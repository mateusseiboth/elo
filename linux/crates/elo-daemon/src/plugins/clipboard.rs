use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, OnceLock};

use elo_protocol::{Packet, types};
use serde_json::{Value, json};

use super::{ActionResult, Plugin};
use crate::config::cache_dir;
use crate::daemon::{Daemon, now_millis};
use crate::desktop::{ClipboardAccess, ClipboardEvent, DesktopNotification};
use crate::device::DeviceHandle;

/// Acima disso, o certo é o compartilhamento normal (com progresso).
const MAX_FILE_BYTES: u64 = 50 * 1024 * 1024;
const IMAGE_MIMES: [(&str, &str); 4] =
    [("image/png", "png"), ("image/jpeg", "jpg"), ("image/webp", "webp"), ("image/gif", "gif")];
const FILE_LIST_MIMES: [&str; 2] = ["x-special/gnome-copied-files", "text/uri-list"];
const NAUTILUS_FILES: &str = "x-special/gnome-copied-files";

/// Área de transferência universal: texto, imagem e arquivos copiados.
#[derive(Default)]
pub struct Clipboard {
    access: OnceLock<ClipboardAccess>,
    /// Último conteúdo conhecido (texto ou marca do arquivo) e quando mudou (ms), contra eco.
    last: Mutex<(String, i64)>,
}

/// O que sai da área de transferência deste computador.
enum Outgoing {
    Text(String),
    Image { mime: &'static str, extension: &'static str, data: Vec<u8> },
    File(PathBuf),
}

impl Outgoing {
    fn mark(&self) -> String {
        match self {
            Outgoing::Text(text) => text.clone(),
            Outgoing::Image { data, .. } => format!("elo-image:{}", hex::encode(<md5::Md5 as md5::Digest>::digest(data))),
            Outgoing::File(path) => format!("elo-file:{}", path.display()),
        }
    }
}

/// `copy\nfile:///a/b%20c.png` (Nautilus) ou uma URI por linha (`text/uri-list`): o primeiro arquivo.
fn parse_first_file(listing: &[u8]) -> Option<PathBuf> {
    let text = String::from_utf8_lossy(listing);
    let uri = text.lines().map(str::trim).find(|line| line.starts_with("file://"))?;
    Some(PathBuf::from(decode_percent(uri.trim_start_matches("file://"))))
}

fn decode_percent(text: &str) -> String {
    let bytes = text.as_bytes();
    let mut decoded = Vec::with_capacity(bytes.len());
    let mut index = 0;
    while index < bytes.len() {
        let escaped = (bytes[index] == b'%').then(|| text.get(index + 1..index + 3)).flatten();
        match escaped.and_then(|hex| u8::from_str_radix(hex, 16).ok()) {
            Some(byte) => {
                decoded.push(byte);
                index += 3;
            }
            None => {
                decoded.push(bytes[index]);
                index += 1;
            }
        }
    }
    String::from_utf8_lossy(&decoded).into_owned()
}

fn encode_path_uri(path: &Path) -> String {
    let encoded: String = path
        .to_string_lossy()
        .bytes()
        .map(|byte| match byte.is_ascii_alphanumeric() || b"/-_.~".contains(&byte) {
            true => char::from(byte).to_string(),
            false => format!("%{byte:02X}"),
        })
        .collect();
    format!("file://{encoded}")
}

/// Imagem antes de arquivo; arquivo só se couber no limite.
async fn read_outgoing(access: &ClipboardAccess, mimes: &[String]) -> Option<Outgoing> {
    let image = IMAGE_MIMES.iter().find(|(mime, _)| mimes.iter().any(|available| available == mime));
    if let Some((mime, extension)) = image {
        let data = access.read_content(mime).await?;
        let fits = u64::try_from(data.len()).is_ok_and(|size| size <= MAX_FILE_BYTES);
        return fits.then_some(Outgoing::Image { mime, extension, data });
    }
    let listing_mime = FILE_LIST_MIMES.iter().find(|mime| mimes.iter().any(|available| available == *mime))?;
    let path = parse_first_file(&access.read_content(listing_mime).await?)?;
    let fits = std::fs::metadata(&path).is_ok_and(|metadata| metadata.is_file() && metadata.len() <= MAX_FILE_BYTES);
    fits.then_some(Outgoing::File(path))
}

fn guess_mime(path: &Path) -> &'static str {
    let extension = path.extension().map_or_default(|extension| extension.to_string_lossy().to_lowercase());
    IMAGE_MIMES.iter().find(|(_, known)| *known == extension).map_or("application/octet-stream", |(mime, _)| mime)
}

impl Clipboard {
    /// Registra o conteúdo; falso se já era o atual.
    fn remember(&self, mark: &str, timestamp: i64) -> bool {
        let Ok(mut last) = self.last.lock() else {
            return false;
        };
        if last.0 == mark {
            return false;
        }
        *last = (mark.to_owned(), timestamp);
        true
    }

    fn apply_remote_text(&self, text: String) {
        if !self.remember(&text, now_millis()) {
            return;
        }
        let Some(access) = self.access.get().cloned() else {
            return;
        };
        tokio::spawn(async move { access.write(text).await });
    }

    async fn read_event(access: &ClipboardAccess, event: ClipboardEvent) -> Option<Outgoing> {
        match event {
            ClipboardEvent::Text(text) => {
                Some(Outgoing::Text(text)).filter(|outgoing| !matches!(outgoing, Outgoing::Text(text) if text.is_empty()))
            }
            ClipboardEvent::Content(mimes) => read_outgoing(access, &mimes).await,
        }
    }

    fn send_outgoing(device: &DeviceHandle, outgoing: &Outgoing) {
        let device = device.clone();
        let (packet, source) = match outgoing {
            Outgoing::Text(text) => {
                device.send(Packet::new(types::CLIPBOARD, json!({ "content": text })));
                return;
            }
            Outgoing::Image { mime, extension, data } => {
                let filename = format!("imagem-{}.{extension}", now_millis());
                (Packet::new(types::ELO_CLIPBOARD_FILE, json!({ "filename": filename, "mime": mime })), Ok(data.clone()))
            }
            Outgoing::File(path) => {
                let filename = path.file_name().map_or_default(|name| name.to_string_lossy().into_owned());
                let packet = Packet::new(types::ELO_CLIPBOARD_FILE, json!({ "filename": filename, "mime": guess_mime(path) }));
                (packet, Err(path.clone()))
            }
        };
        if !device.can_receive(types::ELO_CLIPBOARD_FILE) {
            return;
        }
        tokio::spawn(async move {
            let sent = match source {
                Ok(bytes) => device.send_bytes(packet, bytes).await,
                Err(path) => device.send_file(packet, &path).await,
            };
            if let Err(error) = sent {
                tracing::debug!("arquivo da área de transferência não foi: {error}");
            }
        });
    }

    async fn receive_file(self: Arc<Self>, device: DeviceHandle, packet: Packet) {
        let Some(access) = self.access.get().cloned() else {
            return;
        };
        let name = packet.body_str("filename").unwrap_or("arquivo").rsplit('/').next().unwrap_or("arquivo").to_owned();
        let mime = packet.body_str("mime").unwrap_or("application/octet-stream").to_owned();
        let dir = cache_dir("clipboard");
        if let Ok(entries) = std::fs::read_dir(&dir) {
            entries.flatten().for_each(|entry| {
                let _ = std::fs::remove_file(entry.path());
            });
        }
        let path = match device.download_to(&packet, &dir.join(&name)).await {
            Ok(path) => path,
            Err(error) => {
                tracing::warn!("arquivo da área de transferência não chegou: {error}");
                return;
            }
        };
        let is_image = mime.starts_with("image/");
        let (target_mime, content, mark) = match is_image {
            true => {
                let data = std::fs::read(&path).unwrap_or_default();
                let mark = Outgoing::Image { mime: "", extension: "", data: data.clone() }.mark();
                (mime, data, mark)
            }
            false => (
                NAUTILUS_FILES.to_owned(),
                format!("copy\n{}", encode_path_uri(&path)).into_bytes(),
                format!("elo-file:{}", path.display()),
            ),
        };
        self.remember(&mark, now_millis());
        access.write_content(&target_mime, content).await;
        let notification = DesktopNotification {
            summary: format!("Copiado do {}", device.name()),
            body: format!("{name} está na área de transferência."),
            icon: "edit-paste".into(),
            transient: true,
            ..DesktopNotification::default()
        };
        let _ = device.daemon.notifier.show_simple(notification).await;
    }
}

impl Plugin for Clipboard {
    fn key(&self) -> &'static str {
        "clipboard"
    }

    fn incoming(&self) -> &'static [&'static str] {
        &[types::CLIPBOARD, types::CLIPBOARD_CONNECT, types::ELO_CLIPBOARD_FILE]
    }

    fn outgoing(&self) -> &'static [&'static str] {
        &[types::CLIPBOARD, types::CLIPBOARD_CONNECT, types::ELO_CLIPBOARD_FILE]
    }

    fn actions(&self) -> &'static [&'static str] {
        &["send"]
    }

    fn start(self: Arc<Self>, daemon: Arc<Daemon>) {
        tokio::spawn(async move {
            let access = ClipboardAccess::detect(&daemon.bus).await;
            let mut changes = access.watch();
            let _ = self.access.set(access.clone());
            while let Some(event) = changes.recv().await {
                let Some(outgoing) = Self::read_event(&access, event).await else {
                    continue;
                };
                if !self.remember(&outgoing.mark(), now_millis()) {
                    continue;
                }
                daemon.reachable_devices().iter().for_each(|device| Self::send_outgoing(device, &outgoing));
            }
        });
    }

    fn on_connected(self: Arc<Self>, device: &DeviceHandle) {
        let Ok((content, timestamp)) = self.last.lock().map(|last| last.clone()) else {
            return;
        };
        if content.is_empty() || content.starts_with("elo-") {
            return;
        }
        device.send(Packet::new(types::CLIPBOARD_CONNECT, json!({ "content": content, "timestamp": timestamp })));
    }

    fn on_packet(self: Arc<Self>, device: &DeviceHandle, packet: Packet) {
        if packet.is(types::ELO_CLIPBOARD_FILE) {
            tokio::spawn(self.receive_file(device.clone(), packet));
            return;
        }
        let Some(content) = packet.body_str("content").map(str::to_owned) else {
            return;
        };
        let local_timestamp = self.last.lock().map_or(0, |last| last.1);
        let is_stale = packet.is(types::CLIPBOARD_CONNECT)
            && packet.body_i64("timestamp").is_none_or(|timestamp| timestamp == 0 || timestamp < local_timestamp);
        if is_stale {
            return;
        }
        self.apply_remote_text(content);
    }

    /// Manda o conteúdo atual na hora (imagem, arquivo ou texto).
    fn invoke(self: Arc<Self>, device: DeviceHandle, _action: &str, _args: Value) -> ActionResult {
        Box::pin(async move {
            let access = self.access.get().cloned().ok_or_else(|| anyhow::anyhow!("área de transferência indisponível"))?;
            let mimes = access.read_mime_types().await;
            let content = read_outgoing(&access, &mimes).await;
            let outgoing = match content {
                Some(outgoing) => outgoing,
                None => Outgoing::Text(access.read().await.unwrap_or_default()),
            };
            self.remember(&outgoing.mark(), now_millis());
            Self::send_outgoing(&device, &outgoing);
            Ok(json!({ "sent": true }))
        })
    }
}

/// Grava texto na área de transferência da sessão (usado pelo compartilhamento de texto).
pub async fn write_session_clipboard(bus: &zbus::Connection, text: String) {
    ClipboardAccess::detect(bus).await.write(text).await;
}
