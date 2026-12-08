//! Players do celular no computador: cada um vira um player MPRIS no barramento de sessão, então
//! aparece no controle de mídia do GNOME, nas teclas de mídia e em qualquer cliente MPRIS.

use std::collections::{HashMap, HashSet};
use std::sync::{Arc, Mutex};

use elo_protocol::{Packet, types};
use serde_json::{Map, Value as Json, json};
use tokio::sync::Mutex as AsyncMutex;
use zbus::interface;
use zbus::object_server::SignalEmitter;
use zbus::{ObjectPath, Variant};

use super::{ActionResult, Plugin, require_str};
use crate::config::cache_dir;
use crate::daemon::now_millis;
use crate::device::DeviceHandle;

const MPRIS_PATH: &str = "/org/mpris/MediaPlayer2";

type SharedState = Arc<Mutex<Map<String, Json>>>;

struct RootInterface {
    identity: String,
}

#[allow(clippy::unused_self, reason = "a especificação MPRIS fixa estes métodos e propriedades")]
#[interface(name = "org.mpris.MediaPlayer2")]
impl RootInterface {
    fn raise(&self) {}

    fn quit(&self) {}

    #[zbus(property)]
    fn can_quit(&self) -> bool {
        false
    }

    #[zbus(property)]
    fn can_raise(&self) -> bool {
        false
    }

    #[zbus(property)]
    fn has_track_list(&self) -> bool {
        false
    }

    #[zbus(property)]
    fn identity(&self) -> String {
        self.identity.clone()
    }

    #[zbus(property)]
    fn desktop_entry(&self) -> String {
        "br.com.capivapp.connect".into()
    }

    #[zbus(property)]
    fn supported_uri_schemes(&self) -> Vec<String> {
        Vec::new()
    }

    #[zbus(property)]
    fn supported_mime_types(&self) -> Vec<String> {
        Vec::new()
    }
}

struct PlayerInterface {
    device: DeviceHandle,
    player: String,
    state: SharedState,
}

impl PlayerInterface {
    fn read<T>(&self, read: impl FnOnce(&Map<String, Json>) -> T) -> T {
        let state = self.state.lock().unwrap_or_else(std::sync::PoisonError::into_inner);
        read(&state)
    }

    fn flag(&self, key: &str) -> bool {
        self.read(|state| state.get(key).and_then(Json::as_bool).unwrap_or(false))
    }

    fn number(&self, key: &str) -> i64 {
        self.read(|state| state.get(key).and_then(Json::as_i64).unwrap_or(0))
    }

    fn text(&self, key: &str) -> String {
        self.read(|state| state.get(key).and_then(Json::as_str).unwrap_or_default().to_owned())
    }

    fn request(&self, body: Json) {
        let Json::Object(mut body) = body else {
            return;
        };
        body.insert("player".into(), Json::from(self.player.clone()));
        self.device.send(Packet::new(types::MPRIS_REQUEST, Json::Object(body)));
    }
}

#[allow(clippy::unused_self, clippy::used_underscore_binding, reason = "a especificação MPRIS fixa estes métodos e propriedades")]
#[interface(name = "org.mpris.MediaPlayer2.Player")]
impl PlayerInterface {
    fn next(&self) {
        self.request(json!({ "action": "Next" }));
    }

    fn previous(&self) {
        self.request(json!({ "action": "Previous" }));
    }

    fn pause(&self) {
        self.request(json!({ "action": "Pause" }));
    }

    fn play_pause(&self) {
        self.request(json!({ "action": "PlayPause" }));
    }

    fn stop(&self) {
        self.request(json!({ "action": "Stop" }));
    }

    fn play(&self) {
        self.request(json!({ "action": "Play" }));
    }

    /// `offset` em µs.
    fn seek(&self, offset: i64) {
        self.request(json!({ "Seek": offset }));
    }

    /// `position` em µs; o protocolo usa ms.
    fn set_position(&self, _track_id: ObjectPath<'_>, position: i64) {
        self.request(json!({ "SetPosition": position / 1000 }));
    }

    fn open_uri(&self, _uri: &str) {}

    #[zbus(property)]
    fn playback_status(&self) -> String {
        match self.flag("isPlaying") {
            true => "Playing".into(),
            false => "Paused".into(),
        }
    }

    #[zbus(property)]
    fn rate(&self) -> f64 {
        1.0
    }

    #[zbus(property)]
    fn minimum_rate(&self) -> f64 {
        1.0
    }

    #[zbus(property)]
    fn maximum_rate(&self) -> f64 {
        1.0
    }

    #[zbus(property)]
    fn metadata(&self) -> HashMap<String, Variant<'static>> {
        let mut metadata: HashMap<String, Variant<'static>> = HashMap::new();
        let track = ObjectPath::try_from(format!("/br/com/capivapp/connect/track/{}", sanitize_identifier(&self.text("title"))))
            .unwrap_or_else(|_| ObjectPath::from_static_str_unchecked("/br/com/capivapp/connect/track"));
        metadata.insert("mpris:trackid".into(), Variant::from(track));
        metadata.insert("mpris:length".into(), Variant::I64(self.number("length") * 1000));
        metadata.insert("xesam:title".into(), Variant::from(self.text("title")));
        metadata.insert("xesam:album".into(), Variant::from(self.text("album")));
        metadata.insert("xesam:artist".into(), Variant::from(vec![self.text("artist")]));
        let art = self.text("eloArtUrl");
        if !art.is_empty() {
            metadata.insert("mpris:artUrl".into(), Variant::from(art));
        }
        metadata
    }

    #[zbus(property)]
    fn volume(&self) -> f64 {
        #[expect(clippy::cast_precision_loss, reason = "volume entre 0 e 100")]
        let volume = self.number("volume") as f64 / 100.0;
        volume
    }

    #[zbus(property)]
    fn set_volume(&mut self, volume: f64) {
        #[expect(clippy::cast_possible_truncation, reason = "volume entre 0 e 100")]
        let percent = (volume.clamp(0.0, 1.0) * 100.0).round() as i64;
        self.request(json!({ "setVolume": percent }));
    }

    /// Posição atual em µs: a última informada mais o tempo tocando desde então.
    #[zbus(property(emits_changed_signal = "false"))]
    fn position(&self) -> i64 {
        let elapsed = match self.flag("isPlaying") {
            true => now_millis() - self.number("eloPositionAt"),
            false => 0,
        };
        (self.number("pos") + elapsed) * 1000
    }

    #[zbus(property)]
    fn can_go_next(&self) -> bool {
        self.flag("canGoNext")
    }

    #[zbus(property)]
    fn can_go_previous(&self) -> bool {
        self.flag("canGoPrevious")
    }

    #[zbus(property)]
    fn can_play(&self) -> bool {
        self.flag("canPlay")
    }

    #[zbus(property)]
    fn can_pause(&self) -> bool {
        self.flag("canPause")
    }

    #[zbus(property)]
    fn can_seek(&self) -> bool {
        self.flag("canSeek")
    }

    #[zbus(property)]
    fn can_control(&self) -> bool {
        true
    }
}

/// Player do celular publicado no barramento, com conexão própria (um nome MPRIS por conexão).
struct ExportedPlayer {
    connection: zbus::Connection,
    state: SharedState,
}

#[derive(Default)]
pub struct MprisRemote {
    /// aparelho → player → publicação.
    exported: AsyncMutex<HashMap<String, HashMap<String, ExportedPlayer>>>,
}

fn sanitize_identifier(text: &str) -> String {
    let cleaned: String = text.chars().filter(char::is_ascii_alphanumeric).take(40).collect();
    match cleaned.is_empty() {
        true => "x".into(),
        false => cleaned,
    }
}

fn build_bus_name(device_id: &str, player: &str) -> String {
    let short_id: String = device_id.chars().filter(char::is_ascii_alphanumeric).take(8).collect();
    format!("org.mpris.MediaPlayer2.elo.d{short_id}.p{}", sanitize_identifier(player))
}

async fn export_player(device: &DeviceHandle, player: &str) -> zbus::Result<ExportedPlayer> {
    let state: SharedState = Arc::default();
    let identity = format!("{} ({})", player, device.name());
    let connection = zbus::connection::Builder::session()
        .name(build_bus_name(&device.id, player))
        .serve_at(MPRIS_PATH, RootInterface { identity })
        .serve_at(MPRIS_PATH, PlayerInterface { device: device.clone(), player: player.to_owned(), state: state.clone() })
        .build()
        .await?;
    Ok(ExportedPlayer { connection, state })
}

async fn emit_player_changes(connection: &zbus::Connection) -> zbus::Result<()> {
    let iface = connection.object_server().interface::<_, PlayerInterface>(MPRIS_PATH).await?;
    let emitter: &SignalEmitter<'_> = iface.signal_emitter();
    let player = iface.get().await;
    player.metadata_changed(emitter).await?;
    player.playback_status_changed(emitter).await?;
    player.volume_changed(emitter).await?;
    player.can_go_next_changed(emitter).await?;
    player.can_go_previous_changed(emitter).await?;
    player.can_play_changed(emitter).await?;
    player.can_pause_changed(emitter).await?;
    player.can_seek_changed(emitter).await
}

impl MprisRemote {
    async fn receive(self: Arc<Self>, device: DeviceHandle, packet: Packet) {
        if packet.body.contains_key("playerList") {
            self.sync_player_list(&device, packet.body_strings("playerList")).await;
            return;
        }
        let Some(player) = packet.body_str("player").map(str::to_owned) else {
            return;
        };
        self.update_player(&device, &player, &packet).await;
    }

    async fn sync_player_list(&self, device: &DeviceHandle, players: Vec<String>) {
        let wanted: HashSet<String> = players.into_iter().collect();
        let mut exported = self.exported.lock().await;
        let current = exported.entry(device.id.clone()).or_default();
        current.retain(|player, _| wanted.contains(player));
        for player in wanted {
            if !current.contains_key(&player) {
                match export_player(device, &player).await {
                    Ok(published) => {
                        current.insert(player.clone(), published);
                    }
                    Err(error) => tracing::warn!("player {player} não publicado: {error}"),
                }
            }
            device.send(Packet::new(
                types::MPRIS_REQUEST,
                json!({ "player": player, "requestNowPlaying": true, "requestVolume": true }),
            ));
        }
        drop(exported);
        self.publish_status(device).await;
    }

    async fn update_player(&self, device: &DeviceHandle, player: &str, packet: &Packet) {
        let art_request = self.merge_state(device, player, packet).await;
        if packet.body_bool("transferringAlbumArt") == Some(true) {
            self.receive_album_art(device, player, packet).await;
        }
        if let Some(url) = art_request {
            device.send(Packet::new(types::MPRIS_REQUEST, json!({ "player": player, "albumArtUrl": url })));
        }
        self.publish_status(device).await;
    }

    /// Junta o pacote (que pode ser parcial) ao estado. Devolve a capa a pedir, se mudou.
    async fn merge_state(&self, device: &DeviceHandle, player: &str, packet: &Packet) -> Option<String> {
        let exported = self.exported.lock().await;
        let published = exported.get(&device.id)?.get(player)?;
        let art_request = {
            let mut state = published.state.lock().ok()?;
            let previous_art = state.get("albumArtUrl").cloned();
            state.extend(packet.body.clone());
            if packet.body.contains_key("pos") {
                state.insert("eloPositionAt".into(), Json::from(now_millis()));
            }
            let art = state.get("albumArtUrl").and_then(Json::as_str).unwrap_or_default().to_owned();
            let is_remote_url = art.starts_with("http://") || art.starts_with("https://");
            if is_remote_url {
                state.insert("eloArtUrl".into(), Json::from(art.clone()));
            }
            let is_new_art = !art.is_empty() && previous_art.as_ref().and_then(Json::as_str) != Some(art.as_str());
            (is_new_art && !is_remote_url && packet.body_bool("transferringAlbumArt") != Some(true)).then_some(art)
        };
        let _ = emit_player_changes(&published.connection).await;
        art_request
    }

    async fn receive_album_art(&self, device: &DeviceHandle, player: &str, packet: &Packet) {
        let url = packet.body_str("albumArtUrl").unwrap_or_default();
        let name = format!("{}.jpg", hex::encode(<md5::Md5 as md5::Digest>::digest(url.as_bytes())));
        let path = cache_dir("art").join(name);
        let downloaded = match path.exists() {
            true => Ok(path.clone()),
            false => device.download_to(packet, &path).await,
        };
        let Ok(path) = downloaded else {
            return;
        };
        let exported = self.exported.lock().await;
        let Some(published) = exported.get(&device.id).and_then(|players| players.get(player)) else {
            return;
        };
        if let Ok(mut state) = published.state.lock() {
            state.insert("eloArtUrl".into(), Json::from(format!("file://{}", path.display())));
        }
        let _ = emit_player_changes(&published.connection).await;
    }

    /// Resumo para o app GTK.
    async fn publish_status(&self, device: &DeviceHandle) {
        let exported = self.exported.lock().await;
        let players: Vec<Json> = exported.get(&device.id).map_or_default(|players| {
            players
                .iter()
                .map(|(name, published)| {
                    let mut state = published.state.lock().map_or_default(|state| state.clone());
                    state.insert("player".into(), Json::from(name.clone()));
                    Json::Object(state)
                })
                .collect()
        });
        device.set_status("media", Json::Array(players));
    }
}

impl Plugin for MprisRemote {
    fn key(&self) -> &'static str {
        "mprisremote"
    }

    fn incoming(&self) -> &'static [&'static str] {
        &[types::MPRIS]
    }

    fn outgoing(&self) -> &'static [&'static str] {
        &[types::MPRIS_REQUEST]
    }

    fn actions(&self) -> &'static [&'static str] {
        &["control", "volume", "seek", "refresh"]
    }

    fn on_connected(self: Arc<Self>, device: &DeviceHandle) {
        device.send(Packet::new(types::MPRIS_REQUEST, json!({ "requestPlayerList": true })));
    }

    fn on_disconnected(self: Arc<Self>, device: &DeviceHandle) {
        let device = device.clone();
        tokio::spawn(async move {
            self.exported.lock().await.remove(&device.id);
            device.set_status("media", json!([]));
        });
    }

    fn on_packet(self: Arc<Self>, device: &DeviceHandle, packet: Packet) {
        tokio::spawn(self.receive(device.clone(), packet));
    }

    fn invoke(self: Arc<Self>, device: DeviceHandle, action: &str, args: Json) -> ActionResult {
        let action = action.to_owned();
        Box::pin(async move {
            let body = match action.as_str() {
                "control" => json!({ "player": require_str(&args, "player")?, "action": require_str(&args, "action")? }),
                "volume" => {
                    json!({ "player": require_str(&args, "player")?, "setVolume": args["volume"].as_i64().unwrap_or(50) })
                }
                "seek" => {
                    json!({ "player": require_str(&args, "player")?, "SetPosition": args["position"].as_i64().unwrap_or(0) })
                }
                _ => json!({ "requestPlayerList": true }),
            };
            Ok(json!({ "sent": device.send(Packet::new(types::MPRIS_REQUEST, body)) }))
        })
    }
}
