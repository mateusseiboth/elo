//! Galeria (extensão `kdeconnect.elo.gallery.*`), nos dois sentidos:
//!
//! - **Servir**: o celular navega em `~/Imagens` (e `~/Vídeos`) deste computador.
//! - **Navegar**: este computador navega na galeria do celular, com miniaturas, e é avisado de
//!   foto nova para abrir na hora.

use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::time::Duration;

use anyhow::anyhow;
use elo_protocol::{Packet, types};
use serde_json::{Value, json};

use super::{ActionResult, Plugin, open_with_default_app, require_str};
use crate::config::{cache_dir, downloads_dir, pictures_dir};
use crate::desktop::DesktopNotification;
use crate::device::DeviceHandle;

const DEFAULT_LIMIT: usize = 60;
const DEFAULT_THUMBNAIL: u32 = 256;
const MAX_DEPTH: usize = 4;
const REPLY_TIMEOUT: Duration = Duration::from_secs(20);
const MEDIA_EXTENSIONS: [(&str, &str); 10] = [
    ("jpg", "image/jpeg"),
    ("jpeg", "image/jpeg"),
    ("png", "image/png"),
    ("webp", "image/webp"),
    ("gif", "image/gif"),
    ("heic", "image/heic"),
    ("mp4", "video/mp4"),
    ("mkv", "video/x-matroska"),
    ("webm", "video/webm"),
    ("mov", "video/quicktime"),
];

pub struct Gallery;

// ------------------------------------------------------------------ servir

struct LocalItem {
    id: String,
    path: PathBuf,
    album: String,
    mime: &'static str,
    taken_at: i64,
    size: u64,
}

fn find_mime(path: &Path) -> Option<&'static str> {
    let extension = path.extension()?.to_string_lossy().to_lowercase();
    MEDIA_EXTENSIONS.iter().find(|(known, _)| *known == extension).map(|(_, mime)| *mime)
}

fn media_roots() -> Vec<PathBuf> {
    let videos = dirs::video_dir();
    std::iter::once(pictures_dir()).chain(videos).filter(|dir| dir.is_dir()).collect()
}

/// Varre as pastas de mídia. O id é o caminho relativo à raiz, prefixado pelo índice da raiz.
fn scan_local_items() -> Vec<LocalItem> {
    let mut items = Vec::new();
    for (index, root) in media_roots().iter().enumerate() {
        scan_dir(root, root, index, 0, &mut items);
    }
    items.sort_by_key(|item| std::cmp::Reverse(item.taken_at));
    items
}

fn scan_dir(root: &Path, dir: &Path, root_index: usize, depth: usize, items: &mut Vec<LocalItem>) {
    let Ok(entries) = std::fs::read_dir(dir) else {
        return;
    };
    for entry in entries.flatten() {
        let path = entry.path();
        let hidden = entry.file_name().to_string_lossy().starts_with('.');
        let Ok(metadata) = entry.metadata() else {
            continue;
        };
        if hidden {
            continue;
        }
        if metadata.is_dir() && depth < MAX_DEPTH {
            scan_dir(root, &path, root_index, depth + 1, items);
            continue;
        }
        let Some(mime) = find_mime(&path) else {
            continue;
        };
        let relative = path.strip_prefix(root).unwrap_or(&path).to_string_lossy().into_owned();
        let album =
            path.parent().and_then(|parent| parent.file_name()).map_or_default(|name| name.to_string_lossy().into_owned());
        let taken_at = metadata
            .modified()
            .ok()
            .and_then(|time| time.duration_since(std::time::UNIX_EPOCH).ok())
            .and_then(|elapsed| i64::try_from(elapsed.as_millis()).ok())
            .unwrap_or(0);
        items.push(LocalItem { id: format!("{root_index}:{relative}"), path, album, mime, taken_at, size: metadata.len() });
    }
}

/// Resolve um id recebido sem deixar sair das pastas de mídia.
fn resolve_local_item(id: &str) -> Option<PathBuf> {
    let (index, relative) = id.split_once(':')?;
    let root = media_roots().into_iter().nth(index.parse().ok()?)?.canonicalize().ok()?;
    let path = root.join(relative).canonicalize().ok()?;
    path.starts_with(&root).then_some(path)
}

fn describe_local_item(item: &LocalItem) -> Value {
    let (width, height) = image::image_dimensions(&item.path).unwrap_or((0, 0));
    json!({
        "id": item.id,
        "filename": item.path.file_name().map(|name| name.to_string_lossy().into_owned()),
        "mime": item.mime,
        "takenAt": item.taken_at,
        "size": item.size,
        "width": width,
        "height": height,
    })
}

fn build_albums_packet() -> Packet {
    let items = scan_local_items();
    let mut albums: Vec<(String, usize, String)> = Vec::new();
    for item in &items {
        match albums.iter_mut().find(|(name, _, _)| *name == item.album) {
            Some(album) => album.1 += 1,
            None => albums.push((item.album.clone(), 1, item.id.clone())),
        }
    }
    let albums: Vec<Value> = albums
        .into_iter()
        .map(|(name, count, cover)| json!({ "id": name, "name": name, "count": count, "coverItemId": cover }))
        .collect();
    Packet::new(types::ELO_GALLERY_ALBUMS, json!({ "albums": albums }))
}

fn build_items_packet(request: &Packet) -> Packet {
    let album = request.body_str("album").map(str::to_owned);
    let before = request.body_i64("before").unwrap_or(i64::MAX);
    let limit = request.body_i64("limit").and_then(|limit| usize::try_from(limit).ok()).unwrap_or(DEFAULT_LIMIT);
    let matching: Vec<LocalItem> = scan_local_items()
        .into_iter()
        .filter(|item| album.as_ref().is_none_or(|album| *album == item.album))
        .filter(|item| item.taken_at < before)
        .take(limit + 1)
        .collect();
    let has_more = matching.len() > limit;
    let items: Vec<Value> = matching.iter().take(limit).map(describe_local_item).collect();
    Packet::new(types::ELO_GALLERY_ITEMS, json!({ "album": album, "items": items, "hasMore": has_more }))
}

/// Miniatura em JPEG, guardada em cache pelo id e tamanho.
fn build_thumbnail(path: &Path, size: u32) -> Option<Vec<u8>> {
    let image = image::open(path).ok()?.thumbnail(size, size);
    let mut bytes = Vec::new();
    image.to_rgb8().write_to(&mut std::io::Cursor::new(&mut bytes), image::ImageFormat::Jpeg).ok()?;
    Some(bytes)
}

type ServeStrategy = fn(DeviceHandle, Packet);

/// O campo presente no pedido escolhe a resposta.
const SERVE_STRATEGIES: [(&str, ServeStrategy); 4] = [
    ("requestAlbums", |device, _| spawn_blocking_reply(device, build_albums_packet)),
    ("requestItems", |device, packet| spawn_blocking_reply(device, move || build_items_packet(&packet))),
    ("requestThumbnail", serve_thumbnail),
    ("requestFile", serve_file),
];

fn spawn_blocking_reply(device: DeviceHandle, build: impl FnOnce() -> Packet + Send + 'static) {
    tokio::spawn(async move {
        if let Ok(packet) = tokio::task::spawn_blocking(build).await {
            device.send(packet);
        }
    });
}

fn serve_thumbnail(device: DeviceHandle, packet: Packet) {
    let item_id = packet.body_str("requestThumbnail").unwrap_or_default().to_owned();
    let size = packet.body_i64("size").and_then(|size| u32::try_from(size).ok()).unwrap_or(DEFAULT_THUMBNAIL).clamp(32, 1024);
    tokio::spawn(async move {
        let reply = Packet::new(types::ELO_GALLERY_THUMBNAIL, json!({ "itemId": item_id, "size": size }));
        let path = resolve_local_item(&item_id);
        let bytes = tokio::task::spawn_blocking(move || path.and_then(|path| build_thumbnail(&path, size))).await.ok().flatten();
        let Some(bytes) = bytes else {
            let mut missing = reply;
            missing.body.insert("missing".into(), Value::Bool(true));
            device.send(missing);
            return;
        };
        if let Err(error) = device.send_bytes(reply, bytes).await {
            tracing::debug!("miniatura não enviada: {error}");
        }
    });
}

fn serve_file(device: DeviceHandle, packet: Packet) {
    let item_id = packet.body_str("requestFile").unwrap_or_default().to_owned();
    tokio::spawn(async move {
        let Some(path) = resolve_local_item(&item_id) else {
            return;
        };
        let filename = path.file_name().map_or_default(|name| name.to_string_lossy().into_owned());
        let reply =
            Packet::new(types::ELO_GALLERY_FILE, json!({ "itemId": item_id, "filename": filename, "mime": find_mime(&path) }));
        if let Err(error) = device.send_file(reply, &path).await {
            tracing::debug!("arquivo da galeria não enviado: {error}");
        }
    });
}

// ----------------------------------------------------------------- navegar

fn thumbnail_key(item_id: &str) -> String {
    format!("gallery.thumbnail:{item_id}")
}

fn file_key(item_id: &str) -> String {
    format!("gallery.file:{item_id}")
}

fn cache_name(item_id: &str) -> String {
    item_id.chars().map(|char| if char.is_ascii_alphanumeric() { char } else { '_' }).collect()
}

async fn fetch_thumbnail(device: &DeviceHandle, args: &Value) -> anyhow::Result<Value> {
    let item_id = require_str(args, "itemId")?;
    let size = args["size"].as_i64().unwrap_or(i64::from(DEFAULT_THUMBNAIL));
    let path = cache_dir("thumbnails").join(&device.id).join(format!("{}-{size}.jpg", cache_name(item_id)));
    if path.exists() {
        return Ok(json!({ "path": path }));
    }
    let request = Packet::new(types::ELO_GALLERY_REQUEST, json!({ "requestThumbnail": item_id, "size": size }));
    let reply = device.request(request, &thumbnail_key(item_id), REPLY_TIMEOUT).await?;
    if reply.payload_port().is_none() {
        return Err(anyhow!("sem miniatura"));
    }
    std::fs::create_dir_all(path.parent().unwrap_or(Path::new(".")))?;
    Ok(json!({ "path": device.download_to(&reply, &path).await? }))
}

async fn download_item(device: &DeviceHandle, item_id: &str) -> anyhow::Result<PathBuf> {
    let request = Packet::new(types::ELO_GALLERY_REQUEST, json!({ "requestFile": item_id }));
    let reply = device.request(request, &file_key(item_id), Duration::from_secs(60)).await?;
    let filename = reply.body_str("filename").unwrap_or("foto").replace(['/', '\\'], "_");
    let dir = downloads_dir();
    let path = (0..).map(|index| match index {
        0 => dir.join(&filename),
        _ => dir.join(format!("{index}-{filename}")),
    });
    let target = path.into_iter().find(|candidate| !candidate.exists()).unwrap_or_else(|| dir.join(&filename));
    device.download_to(&reply, &target).await
}

async fn request_listing(device: &DeviceHandle, body: Value, key: &str) -> anyhow::Result<Value> {
    let reply = device.request(Packet::new(types::ELO_GALLERY_REQUEST, body), key, REPLY_TIMEOUT).await?;
    Ok(Value::Object(reply.body))
}

/// Foto nova no celular: aviso com "Abrir", que baixa e abre aqui (estilo Continuity).
fn announce_new_items(device: &DeviceHandle, packet: &Packet) {
    let item_ids = packet.body_strings("itemIds");
    device.notice("gallery.changed", json!({ "itemIds": item_ids }));
    let Some(first) = item_ids.first().cloned() else {
        return;
    };
    let notification = DesktopNotification {
        summary: format!("Foto nova no {}", device.name()),
        body: "Toque para abrir neste computador.".into(),
        icon: "camera-photo".into(),
        actions: vec![("default".into(), "Abrir".into()), ("open".into(), "Abrir".into())],
        transient: true,
        ..DesktopNotification::default()
    };
    let device = device.clone();
    tokio::spawn(async move {
        let notifier = device.daemon.notifier.clone();
        let _ = notifier
            .show(notification, move |_| {
                let device = device.clone();
                let first = first.clone();
                tokio::spawn(async move {
                    match download_item(&device, &first).await {
                        Ok(path) => open_with_default_app(&format!("file://{}", path.display())),
                        Err(error) => tracing::warn!("foto nova não baixou: {error}"),
                    }
                });
            })
            .await;
    });
}

type ReplyKey = fn(&Packet) -> String;

/// Respostas que chegam: a chave casa com o pedido pendente.
const REPLY_KEYS: [(&str, ReplyKey); 4] = [
    (types::ELO_GALLERY_ALBUMS, |_| "gallery.albums".into()),
    (types::ELO_GALLERY_ITEMS, |_| "gallery.items".into()),
    (types::ELO_GALLERY_THUMBNAIL, |packet| thumbnail_key(packet.body_str("itemId").unwrap_or_default())),
    (types::ELO_GALLERY_FILE, |packet| file_key(packet.body_str("itemId").unwrap_or_default())),
];

impl Plugin for Gallery {
    fn key(&self) -> &'static str {
        "gallery"
    }

    fn incoming(&self) -> &'static [&'static str] {
        &[
            types::ELO_GALLERY_REQUEST,
            types::ELO_GALLERY_ALBUMS,
            types::ELO_GALLERY_ITEMS,
            types::ELO_GALLERY_THUMBNAIL,
            types::ELO_GALLERY_FILE,
            types::ELO_GALLERY_CHANGED,
        ]
    }

    fn outgoing(&self) -> &'static [&'static str] {
        self.incoming()
    }

    fn actions(&self) -> &'static [&'static str] {
        &["albums", "items", "thumbnail", "download"]
    }

    fn on_packet(self: Arc<Self>, device: &DeviceHandle, packet: Packet) {
        if packet.is(types::ELO_GALLERY_REQUEST) {
            let strategy = SERVE_STRATEGIES.iter().find(|(field, _)| packet.body.contains_key(*field));
            if let Some((_, serve)) = strategy {
                serve(device.clone(), packet);
            }
            return;
        }
        if packet.is(types::ELO_GALLERY_CHANGED) {
            announce_new_items(device, &packet);
            return;
        }
        let key = REPLY_KEYS.iter().find(|(kind, _)| packet.is(kind)).map(|(_, build_key)| build_key(&packet));
        if let Some(key) = key {
            device.resolve(&key, packet);
        }
    }

    fn invoke(self: Arc<Self>, device: DeviceHandle, action: &str, args: Value) -> ActionResult {
        let action = action.to_owned();
        Box::pin(async move {
            match action.as_str() {
                "albums" => request_listing(&device, json!({ "requestAlbums": true }), "gallery.albums").await,
                "items" => {
                    let mut body = json!({ "requestItems": true, "limit": args["limit"].as_i64().unwrap_or(60) });
                    if let Some(album) = args["album"].as_str() {
                        body["album"] = json!(album);
                    }
                    if let Some(before) = args["before"].as_i64() {
                        body["before"] = json!(before);
                    }
                    request_listing(&device, body, "gallery.items").await
                }
                "thumbnail" => fetch_thumbnail(&device, &args).await,
                _ => {
                    let path = download_item(&device, require_str(&args, "itemId")?).await?;
                    if args["open"].as_bool().unwrap_or(false) {
                        open_with_default_app(&format!("file://{}", path.display()));
                    }
                    Ok(json!({ "path": path }))
                }
            }
        })
    }
}
