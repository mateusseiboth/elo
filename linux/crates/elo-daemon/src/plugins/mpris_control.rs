//! Players deste computador controlados pelo celular (MPRIS → `kdeconnect.mpris`).

use std::collections::BTreeMap;
use std::collections::HashMap;
use std::sync::{Arc, Mutex, OnceLock};

use elo_protocol::{Packet, types};
use futures_util::StreamExt;
use serde_json::{Map, Value as Json, json};
use zbus::{ObjectPath, OwnedVariant, Variant};

use super::Plugin;
use crate::daemon::Daemon;
use crate::device::DeviceHandle;

const MPRIS_PREFIX: &str = "org.mpris.MediaPlayer2.";
/// Players que o próprio Elo publica (os do celular): não voltam para o celular.
const OWN_PREFIX: &str = "org.mpris.MediaPlayer2.elo.";
const MPRIS_PATH: &str = "/org/mpris/MediaPlayer2";
const PLAYER_INTERFACE: &str = "org.mpris.MediaPlayer2.Player";

#[derive(Default)]
pub struct MprisControl {
    bus: OnceLock<zbus::Connection>,
    /// Nome exibido → (nome no barramento, dono único).
    players: Mutex<BTreeMap<String, (String, String)>>,
}

pub(crate) async fn build_player_proxy(
    bus: &zbus::Connection,
    name: &str,
    interface: &str,
) -> zbus::Result<zbus::Proxy<'static>> {
    zbus::proxy::Builder::new(bus)
        .destination(name.to_owned())
        .path(MPRIS_PATH)
        .interface(interface.to_owned())
        .cache_properties(zbus::proxy::CacheProperties::No)
        .build()
        .await
}

pub(crate) fn read_string(value: &Variant<'_>) -> Option<String> {
    match value {
        Variant::Str(text) => Some(text.to_string()),
        Variant::ObjectPath(path) => Some(path.to_string()),
        Variant::Variant(inner) => read_string(inner),
        _ => None,
    }
}

fn read_strings(value: &Variant<'_>) -> Vec<String> {
    match value {
        Variant::Array(items) => items.iter().filter_map(read_string).collect(),
        Variant::Variant(inner) => read_strings(inner),
        other => read_string(other).into_iter().collect(),
    }
}

#[expect(clippy::cast_possible_truncation, reason = "durações e posições cabem em i64")]
pub(crate) fn read_i64(value: &Variant<'_>) -> Option<i64> {
    match value {
        Variant::I64(number) => Some(*number),
        Variant::U64(number) => i64::try_from(*number).ok(),
        Variant::I32(number) => Some(i64::from(*number)),
        Variant::U32(number) => Some(i64::from(*number)),
        Variant::F64(number) => Some(*number as i64),
        Variant::Variant(inner) => read_i64(inner),
        _ => None,
    }
}

async fn read_bool(proxy: &zbus::Proxy<'_>, name: &str) -> bool {
    proxy.get_property::<bool>(name).await.unwrap_or(false)
}

/// Estado completo de um player no formato do `kdeconnect.mpris`.
async fn read_player_state(proxy: &zbus::Proxy<'_>) -> Map<String, Json> {
    let metadata: HashMap<String, OwnedVariant> = proxy.get_property("Metadata").await.unwrap_or_default();
    let text = |key: &str| metadata.get(key).and_then(|value| read_string(value)).unwrap_or_default();
    let artist = metadata.get("xesam:artist").map_or_default(|value| read_strings(value).join(", "));
    let title = text("xesam:title");
    let length_ms = metadata.get("mpris:length").and_then(|value| read_i64(value)).unwrap_or(0) / 1000;
    let position_ms = proxy.get_property::<i64>("Position").await.unwrap_or(0) / 1000;
    let volume = proxy.get_property::<f64>("Volume").await.unwrap_or(1.0);
    let status: String = proxy.get_property("PlaybackStatus").await.unwrap_or_default();
    #[expect(clippy::cast_possible_truncation, reason = "volume entre 0 e 100")]
    let volume_percent = (volume.clamp(0.0, 1.0) * 100.0).round() as i64;
    let state = json!({
        "title": title,
        "artist": artist,
        "album": text("xesam:album"),
        "albumArtUrl": text("mpris:artUrl"),
        "nowPlaying": format!("{artist} - {title}"),
        "length": length_ms,
        "pos": position_ms,
        "isPlaying": status == "Playing",
        "volume": volume_percent,
        "canPause": read_bool(proxy, "CanPause").await,
        "canPlay": read_bool(proxy, "CanPlay").await,
        "canGoNext": read_bool(proxy, "CanGoNext").await,
        "canGoPrevious": read_bool(proxy, "CanGoPrevious").await,
        "canSeek": read_bool(proxy, "CanSeek").await,
        "loopStatus": proxy.get_property::<String>("LoopStatus").await.unwrap_or_else(|_| "None".into()),
        "shuffle": read_bool(proxy, "Shuffle").await,
    });
    match state {
        Json::Object(map) => map,
        _ => Map::new(),
    }
}

/// Pausa tudo o que está tocando e devolve quem foi pausado (chamadas telefônicas).
pub(crate) async fn pause_playing(bus: &zbus::Connection) -> Vec<String> {
    let mut paused = Vec::new();
    for name in list_player_names(bus).await {
        let Ok(proxy) = build_player_proxy(bus, &name, PLAYER_INTERFACE).await else {
            continue;
        };
        let is_playing = proxy.get_property::<String>("PlaybackStatus").await.is_ok_and(|status| status == "Playing");
        if is_playing && proxy.call_method("Pause", &()).await.is_ok() {
            paused.push(name);
        }
    }
    paused
}

pub(crate) async fn resume_players(bus: &zbus::Connection, names: Vec<String>) {
    for name in names {
        if let Ok(proxy) = build_player_proxy(bus, &name, PLAYER_INTERFACE).await {
            let _ = proxy.call_method("Play", &()).await;
        }
    }
}

async fn list_player_names(bus: &zbus::Connection) -> Vec<String> {
    let Ok(dbus) = zbus::fdo::DBusProxy::new(bus).await else {
        return Vec::new();
    };
    let names = dbus.list_names().await.unwrap_or_default();
    names
        .into_iter()
        .map(|name| name.to_string())
        .filter(|name| name.starts_with(MPRIS_PREFIX) && !name.starts_with(OWN_PREFIX))
        .collect()
}

type RequestStrategy = fn(&zbus::Proxy<'static>, &Packet) -> Option<(&'static str, Option<Variant<'static>>)>;

impl MprisControl {
    fn bus(&self) -> Option<zbus::Connection> {
        self.bus.get().cloned()
    }

    fn find_bus_name(&self, player: &str) -> Option<String> {
        self.players.lock().ok()?.get(player).map(|(name, _)| name.clone())
    }

    fn find_player_by_owner(&self, owner: &str) -> Option<String> {
        let players = self.players.lock().ok()?;
        players.iter().find(|(_, (_, unique))| unique == owner).map(|(display, _)| display.clone())
    }

    fn build_player_list(&self) -> Packet {
        let names: Vec<String> = self.players.lock().map_or_default(|players| players.keys().cloned().collect());
        Packet::new(types::MPRIS, json!({ "playerList": names, "supportAlbumArtPayload": true }))
    }

    async fn refresh_players(&self, bus: &zbus::Connection) {
        let dbus = zbus::fdo::DBusProxy::new(bus).await.ok();
        let mut found = BTreeMap::new();
        for name in list_player_names(bus).await {
            let identity = match build_player_proxy(bus, &name, "org.mpris.MediaPlayer2").await {
                Ok(root) => root.get_property::<String>("Identity").await.ok(),
                Err(_) => None,
            };
            let display = identity.unwrap_or_else(|| name.trim_start_matches(MPRIS_PREFIX).to_owned());
            let owner = match &dbus {
                Some(dbus) => match zbus::names::BusName::try_from(name.as_str()) {
                    Ok(bus_name) => dbus.get_name_owner(bus_name).await.map_or_default(|owner| owner.to_string()),
                    Err(_) => String::new(),
                },
                None => String::new(),
            };
            let unique_display = (1..).map(|index| match index {
                1 => display.clone(),
                _ => format!("{display} ({index})"),
            });
            let key = unique_display.into_iter().find(|candidate| !found.contains_key(candidate)).unwrap_or(display);
            found.insert(key, (name, owner));
        }
        if let Ok(mut players) = self.players.lock() {
            *players = found;
        }
    }

    fn broadcast(daemon: &Arc<Daemon>, packet: &Packet) {
        daemon.reachable_devices().iter().filter(|device| device.can_receive(types::MPRIS)).for_each(|device| {
            device.send(packet.clone());
        });
    }

    async fn send_state(&self, device: &DeviceHandle, player: &str) {
        let (Some(bus), Some(name)) = (self.bus(), self.find_bus_name(player)) else {
            return;
        };
        let Ok(proxy) = build_player_proxy(&bus, &name, PLAYER_INTERFACE).await else {
            return;
        };
        let mut body = read_player_state(&proxy).await;
        body.insert("player".into(), Json::from(player));
        device.send(Packet::new(types::MPRIS, Json::Object(body)));
    }

    async fn send_album_art(&self, device: &DeviceHandle, player: &str, url: &str) {
        let Some(path) = url.strip_prefix("file://") else {
            return;
        };
        let packet = Packet::new(types::MPRIS, json!({ "player": player, "albumArtUrl": url, "transferringAlbumArt": true }));
        if let Err(error) = device.send_file(packet, std::path::Path::new(path)).await {
            tracing::debug!("capa não enviada: {error}");
        }
    }

    async fn handle_request(self: Arc<Self>, device: DeviceHandle, packet: Packet) {
        if packet.body_bool("requestPlayerList") == Some(true) {
            device.send(self.build_player_list());
        }
        let Some(player) = packet.body_str("player").map(str::to_owned) else {
            return;
        };
        let (Some(bus), Some(name)) = (self.bus(), self.find_bus_name(&player)) else {
            return;
        };
        let Ok(proxy) = build_player_proxy(&bus, &name, PLAYER_INTERFACE).await else {
            return;
        };
        apply_commands(&proxy, &packet).await;
        if let Some(url) = packet.body_str("albumArtUrl") {
            self.send_album_art(&device, &player, url).await;
            return;
        }
        self.send_state(&device, &player).await;
    }
}

/// Cada campo do pedido vira um comando MPRIS (Strategy por campo).
const COMMAND_STRATEGIES: [RequestStrategy; 5] = [
    |_, packet| {
        let action = packet.body_str("action")?;
        let method = ["Pause", "Play", "PlayPause", "Stop", "Next", "Previous"].into_iter().find(|method| *method == action)?;
        Some((method, None))
    },
    |_, packet| packet.body_i64("Seek").map(|offset| ("Seek", Some(Variant::I64(offset)))),
    |_, packet| {
        packet
            .body_i64("setVolume")
            .map(|volume| ("=Volume", Some(Variant::F64(f64::from(i32::try_from(volume).unwrap_or(100)) / 100.0))))
    },
    |_, packet| packet.body_bool("setShuffle").map(|shuffle| ("=Shuffle", Some(Variant::Bool(shuffle)))),
    |_, packet| packet.body_str("setLoopStatus").map(|status| ("=LoopStatus", Some(Variant::from(status.to_owned())))),
];

async fn apply_commands(proxy: &zbus::Proxy<'static>, packet: &Packet) {
    for strategy in COMMAND_STRATEGIES {
        let Some((command, argument)) = strategy(proxy, packet) else {
            continue;
        };
        let result = match (command.strip_prefix('='), argument) {
            (Some(property), Some(value)) => proxy.set_property(property, value).await.map_err(zbus::Error::from),
            (None, Some(value)) => proxy.call_method(command, &(value,)).await.map(|_| ()),
            (_, None) => proxy.call_method(command, &()).await.map(|_| ()),
        };
        if let Err(error) = result {
            tracing::debug!("comando MPRIS {command} falhou: {error}");
        }
    }
    if let Some(position_ms) = packet.body_i64("SetPosition") {
        set_position(proxy, position_ms).await;
    }
}

async fn set_position(proxy: &zbus::Proxy<'static>, position_ms: i64) {
    let metadata: HashMap<String, OwnedVariant> = proxy.get_property("Metadata").await.unwrap_or_default();
    let track = metadata.get("mpris:trackid").and_then(|value| read_string(value)).unwrap_or_else(|| "/".into());
    let Ok(track) = ObjectPath::try_from(track) else {
        return;
    };
    let _ = proxy.call_method("SetPosition", &(track, position_ms * 1000)).await;
}

impl Plugin for MprisControl {
    fn key(&self) -> &'static str {
        "mpriscontrol"
    }

    fn incoming(&self) -> &'static [&'static str] {
        &[types::MPRIS_REQUEST]
    }

    fn outgoing(&self) -> &'static [&'static str] {
        &[types::MPRIS]
    }

    fn start(self: Arc<Self>, daemon: Arc<Daemon>) {
        let bus = daemon.bus.clone();
        let _ = self.bus.set(bus.clone());
        let names_plugin = self.clone();
        let names_daemon = daemon.clone();
        let names_bus = bus.clone();
        tokio::spawn(async move {
            names_plugin.refresh_players(&names_bus).await;
            let Ok(dbus) = zbus::fdo::DBusProxy::new(&names_bus).await else {
                return;
            };
            let Ok(mut changes) = dbus.receive_name_owner_changed().await else {
                return;
            };
            while let Some(signal) = changes.next().await {
                let is_player =
                    signal.args().is_ok_and(|args| args.name.starts_with(MPRIS_PREFIX) && !args.name.starts_with(OWN_PREFIX));
                if is_player {
                    names_plugin.refresh_players(&names_bus).await;
                    Self::broadcast(&names_daemon, &names_plugin.build_player_list());
                }
            }
        });
        tokio::spawn(async move {
            let Ok(rule) = zbus::MatchRule::builder()
                .msg_type(zbus::message::Type::Signal)
                .interface("org.freedesktop.DBus.Properties")
                .member("PropertiesChanged")
                .path(MPRIS_PATH)
                .build()
            else {
                return;
            };
            let Ok(mut stream) = zbus::MessageStream::for_match_rule(rule, &bus, None).await else {
                return;
            };
            while let Some(Ok(message)) = stream.next().await {
                let owner = message.header().sender().map_or_default(ToString::to_string);
                let Some(player) = self.find_player_by_owner(&owner) else {
                    continue;
                };
                for device in daemon.reachable_devices().iter().filter(|device| device.can_receive(types::MPRIS)) {
                    self.send_state(device, &player).await;
                }
            }
        });
    }

    fn on_connected(self: Arc<Self>, device: &DeviceHandle) {
        device.send(self.build_player_list());
    }

    fn on_packet(self: Arc<Self>, device: &DeviceHandle, packet: Packet) {
        tokio::spawn(self.handle_request(device.clone(), packet));
    }
}
