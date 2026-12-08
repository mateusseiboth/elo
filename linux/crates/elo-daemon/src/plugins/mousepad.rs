//! Celular como touchpad e teclado deste computador (`kdeconnect.mousepad.request`).
//!
//! No Wayland a entrada sintética passa pelo portal `org.freedesktop.portal.RemoteDesktop`: o
//! GNOME pergunta uma vez e o token de restauração (`~/.config/elo/remote-desktop.token`)
//! dispensa a pergunta nas próximas sessões.

use std::collections::HashMap;
use std::sync::Arc;
use std::sync::atomic::{AtomicU32, Ordering};

use anyhow::anyhow;
use elo_protocol::{Packet, types};
use futures_util::StreamExt;
use serde_json::{Value as Json, json};
use tokio::sync::Mutex as AsyncMutex;
use zbus::{ObjectPath, OwnedObjectPath, OwnedVariant, Variant};

use super::Plugin;
use crate::config::config_dir;
use crate::device::DeviceHandle;

const PORTAL_SERVICE: &str = "org.freedesktop.portal.Desktop";
const PORTAL_PATH: &str = "/org/freedesktop/portal/desktop";
const REMOTE_DESKTOP: &str = "org.freedesktop.portal.RemoteDesktop";
const KEYBOARD_AND_POINTER: u32 = 3;
const PERSIST_UNTIL_REVOKED: u32 = 2;

const BUTTON_LEFT: i32 = 0x110;
const BUTTON_RIGHT: i32 = 0x111;
const BUTTON_MIDDLE: i32 = 0x112;
const PRESSED: u32 = 1;
const RELEASED: u32 = 0;

/// `specialKey` 1 a 32 → keysym do X (`BackSpace` ... `F12`).
const SPECIAL_KEYSYMS: [i32; 32] = [
    0xff08, 0xff09, 0xff0a, 0xff51, 0xff52, 0xff53, 0xff54, 0xff55, 0xff56, 0xff50, 0xff57, 0xff0d, 0xffff, 0xff1b, 0xff15,
    0xff14, 0xffe3, 0xffe9, 0xffe1, 0xffeb, 0xffbe, 0xffbf, 0xffc0, 0xffc1, 0xffc2, 0xffc3, 0xffc4, 0xffc5, 0xffc6, 0xffc7,
    0xffc8, 0xffc9,
];
const MODIFIERS: [(&str, i32); 4] = [("ctrl", 0xffe3), ("alt", 0xffe9), ("shift", 0xffe1), ("super", 0xffeb)];

type Options = HashMap<&'static str, Variant<'static>>;

struct PortalSession {
    proxy: zbus::Proxy<'static>,
    handle: OwnedObjectPath,
}

#[derive(Default)]
pub struct Mousepad {
    session: AsyncMutex<Option<Arc<PortalSession>>>,
    token_counter: AtomicU32,
}

impl Mousepad {
    fn next_token(&self) -> String {
        format!("elo{}", self.token_counter.fetch_add(1, Ordering::Relaxed))
    }

    async fn find_session(&self, bus: &zbus::Connection) -> anyhow::Result<Arc<PortalSession>> {
        let mut session = self.session.lock().await;
        if let Some(existing) = session.as_ref() {
            return Ok(existing.clone());
        }
        let created = Arc::new(self.create_session(bus).await?);
        *session = Some(created.clone());
        Ok(created)
    }

    async fn create_session(&self, bus: &zbus::Connection) -> anyhow::Result<PortalSession> {
        let proxy = zbus::proxy::Builder::new(bus)
            .destination(PORTAL_SERVICE)
            .path(PORTAL_PATH)
            .interface(REMOTE_DESKTOP)
            .cache_properties(zbus::proxy::CacheProperties::No)
            .build()
            .await?;

        let token = self.next_token();
        let options: Options = HashMap::from([
            ("handle_token", Variant::from(token.clone())),
            ("session_handle_token", Variant::from(self.next_token())),
        ]);
        let created = call_portal(bus, &proxy, "CreateSession", &token, &(options,)).await?;
        let handle_text = created
            .get("session_handle")
            .and_then(|value| super::mpris_control::read_string(value))
            .ok_or_else(|| anyhow!("portal sem sessão"))?;
        let handle = OwnedObjectPath::try_from(handle_text)?;

        let token = self.next_token();
        let mut options: Options = HashMap::from([
            ("handle_token", Variant::from(token.clone())),
            ("types", Variant::U32(KEYBOARD_AND_POINTER)),
            ("persist_mode", Variant::U32(PERSIST_UNTIL_REVOKED)),
        ]);
        if let Some(restore) = read_restore_token() {
            options.insert("restore_token", Variant::from(restore));
        }
        call_portal(bus, &proxy, "SelectDevices", &token, &(ObjectPath::from(&handle), options)).await?;

        let token = self.next_token();
        let options: Options = HashMap::from([("handle_token", Variant::from(token.clone()))]);
        let started = call_portal(bus, &proxy, "Start", &token, &(ObjectPath::from(&handle), "", options)).await?;
        if let Some(restore) = started.get("restore_token").and_then(|value| super::mpris_control::read_string(value)) {
            let _ = std::fs::write(config_dir().join("remote-desktop.token"), restore);
        }
        Ok(PortalSession { proxy, handle })
    }

    async fn apply(&self, device: &DeviceHandle, packet: &Packet) {
        let session = match self.find_session(&device.daemon.bus).await {
            Ok(session) => session,
            Err(error) => {
                tracing::warn!("controle remoto indisponível: {error}");
                return;
            }
        };
        if let Err(error) = inject(&session, packet).await {
            tracing::debug!("entrada remota falhou: {error}");
            *self.session.lock().await = None;
        }
        if packet.body_bool("sendAck") == Some(true) {
            let mut body = packet.body.clone();
            body.remove("sendAck");
            body.insert("isAck".into(), Json::Bool(true));
            device.send(Packet::new(types::MOUSEPAD_ECHO, Json::Object(body)));
        }
    }
}

fn read_restore_token() -> Option<String> {
    std::fs::read_to_string(config_dir().join("remote-desktop.token"))
        .ok()
        .map(|token| token.trim().to_owned())
        .filter(|token| !token.is_empty())
}

/// Chama um método do portal e espera o `Response` do objeto `Request` correspondente.
async fn call_portal<B>(
    bus: &zbus::Connection,
    proxy: &zbus::Proxy<'static>,
    method: &str,
    token: &str,
    body: &B,
) -> anyhow::Result<HashMap<String, OwnedVariant>>
where
    B: serde::Serialize + zbus::zvariant::DynamicType,
{
    let sender = bus.unique_name().map_or_default(|name| name.trim_start_matches(':').replace('.', "_"));
    let request_path = format!("{PORTAL_PATH}/request/{sender}/{token}");
    let rule = zbus::MatchRule::builder()
        .msg_type(zbus::message::Type::Signal)
        .interface("org.freedesktop.portal.Request")
        .member("Response")
        .path(request_path)
        .build()?;
    let mut responses = zbus::MessageStream::for_match_rule(rule, bus, None).await?;
    proxy.call_method(method, body).await?;
    let message = responses.next().await.ok_or_else(|| anyhow!("portal não respondeu"))??;
    let (code, results): (u32, HashMap<String, OwnedVariant>) = message.body().deserialize()?;
    match code {
        0 => Ok(results),
        _ => Err(anyhow!("permissão de controle remoto negada")),
    }
}

async fn press(session: &PortalSession, button: i32, times: usize) -> zbus::Result<()> {
    for _ in 0..times {
        notify_button(session, button, PRESSED).await?;
        notify_button(session, button, RELEASED).await?;
    }
    Ok(())
}

async fn notify_button(session: &PortalSession, button: i32, state: u32) -> zbus::Result<()> {
    session
        .proxy
        .call_method("NotifyPointerButton", &(ObjectPath::from(&session.handle), Options::new(), button, state))
        .await
        .map(|_| ())
}

async fn notify_keysym(session: &PortalSession, keysym: i32, state: u32) -> zbus::Result<()> {
    session
        .proxy
        .call_method("NotifyKeyboardKeysym", &(ObjectPath::from(&session.handle), Options::new(), keysym, state))
        .await
        .map(|_| ())
}

/// Unicode vira keysym direto (`0x01000000 + código`); ASCII imprimível é o próprio código.
fn find_keysym(packet: &Packet) -> Option<i32> {
    if let Some(special) = packet.body_i64("specialKey").filter(|special| *special > 0) {
        return usize::try_from(special - 1).ok().and_then(|index| SPECIAL_KEYSYMS.get(index).copied());
    }
    let char = packet.body_str("key")?.chars().next()?;
    let code = i32::try_from(u32::from(char)).ok()?;
    match char.is_ascii() && !char.is_ascii_control() {
        true => Some(code),
        false => Some(0x0100_0000 + code),
    }
}

async fn type_key(session: &PortalSession, packet: &Packet, keysym: i32) -> zbus::Result<()> {
    let modifiers: Vec<i32> =
        MODIFIERS.iter().filter(|(name, _)| packet.body_bool(name) == Some(true)).map(|(_, keysym)| *keysym).collect();
    for modifier in &modifiers {
        notify_keysym(session, *modifier, PRESSED).await?;
    }
    notify_keysym(session, keysym, PRESSED).await?;
    notify_keysym(session, keysym, RELEASED).await?;
    for modifier in modifiers.iter().rev() {
        notify_keysym(session, *modifier, RELEASED).await?;
    }
    Ok(())
}

type ClickStrategy = (&'static str, i32, usize);

const CLICKS: [ClickStrategy; 4] = [
    ("singleclick", BUTTON_LEFT, 1),
    ("doubleclick", BUTTON_LEFT, 2),
    ("middleclick", BUTTON_MIDDLE, 1),
    ("rightclick", BUTTON_RIGHT, 1),
];

async fn inject(session: &PortalSession, packet: &Packet) -> zbus::Result<()> {
    for (field, button, times) in CLICKS {
        if packet.body_bool(field) == Some(true) {
            press(session, button, times).await?;
        }
    }
    if packet.body_bool("singlehold") == Some(true) {
        notify_button(session, BUTTON_LEFT, PRESSED).await?;
    }
    if packet.body_bool("singlerelease") == Some(true) {
        notify_button(session, BUTTON_LEFT, RELEASED).await?;
    }
    if let Some(keysym) = find_keysym(packet) {
        type_key(session, packet, keysym).await?;
    }
    let (dx, dy) = (packet.body_f64("dx").unwrap_or(0.0), packet.body_f64("dy").unwrap_or(0.0));
    if dx == 0.0 && dy == 0.0 {
        return Ok(());
    }
    let handle = ObjectPath::from(&session.handle);
    match packet.body_bool("scroll").unwrap_or(false) {
        true => {
            let options: Options = HashMap::from([("finish", Variant::Bool(true))]);
            session.proxy.call_method("NotifyPointerAxis", &(handle, options, -dx, -dy)).await.map(|_| ())
        }
        false => session.proxy.call_method("NotifyPointerMotion", &(handle, Options::new(), dx, dy)).await.map(|_| ()),
    }
}

impl Plugin for Mousepad {
    fn key(&self) -> &'static str {
        "mousepad"
    }

    fn incoming(&self) -> &'static [&'static str] {
        &[types::MOUSEPAD_REQUEST]
    }

    fn outgoing(&self) -> &'static [&'static str] {
        &[types::MOUSEPAD_ECHO, types::MOUSEPAD_KEYBOARD_STATE]
    }

    fn on_connected(self: Arc<Self>, device: &DeviceHandle) {
        device.send(Packet::new(types::MOUSEPAD_KEYBOARD_STATE, json!({ "state": true })));
    }

    fn on_packet(self: Arc<Self>, device: &DeviceHandle, packet: Packet) {
        let device = device.clone();
        tokio::spawn(async move { self.apply(&device, &packet).await });
    }
}
