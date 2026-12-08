use serde_json::{Value, json};

use crate::{Packet, ProtocolError, types};

pub const PROTOCOL_VERSION: u32 = 8;

const MAX_DEVICE_NAME: usize = 32;
const FORBIDDEN_NAME_CHARS: &str = "\"',;:.!?()[]<>";
const DEFAULT_DEVICE_NAME: &str = "Dispositivo";

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub enum DeviceType {
    #[default]
    Desktop,
    Laptop,
    Phone,
    Tablet,
    Tv,
}

impl DeviceType {
    pub fn as_str(self) -> &'static str {
        match self {
            DeviceType::Desktop => "desktop",
            DeviceType::Laptop => "laptop",
            DeviceType::Phone => "phone",
            DeviceType::Tablet => "tablet",
            DeviceType::Tv => "tv",
        }
    }

    /// Tipo desconhecido vira `Desktop`: o tipo só escolhe o ícone.
    pub fn parse(text: &str) -> DeviceType {
        match text {
            "laptop" => DeviceType::Laptop,
            "phone" => DeviceType::Phone,
            "tablet" => DeviceType::Tablet,
            "tv" => DeviceType::Tv,
            _ => DeviceType::Desktop,
        }
    }
}

/// Identidade completa, trocada depois do TLS.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Identity {
    pub device_id: String,
    pub device_name: String,
    pub device_type: DeviceType,
    pub protocol_version: u32,
    pub incoming_capabilities: Vec<String>,
    pub outgoing_capabilities: Vec<String>,
}

impl Identity {
    pub fn from_packet(packet: &Packet) -> Result<Identity, ProtocolError> {
        let announcement = Announcement::from_packet(packet)?;
        Ok(Identity {
            device_id: announcement.device_id,
            device_name: announcement.device_name,
            device_type: DeviceType::parse(packet.body_str("deviceType").unwrap_or_default()),
            protocol_version: announcement.protocol_version,
            incoming_capabilities: packet.body_strings("incomingCapabilities"),
            outgoing_capabilities: packet.body_strings("outgoingCapabilities"),
        })
    }

    pub fn to_packet(&self) -> Packet {
        Packet::new(
            types::IDENTITY,
            json!({
                "deviceId": self.device_id,
                "deviceName": self.device_name,
                "deviceType": self.device_type.as_str(),
                "protocolVersion": self.protocol_version,
                "incomingCapabilities": self.incoming_capabilities,
                "outgoingCapabilities": self.outgoing_capabilities,
            }),
        )
    }

    /// Pacote do broadcast UDP.
    pub fn to_discovery_packet(&self, tcp_port: u16) -> Packet {
        let mut packet = self.to_short_packet();
        packet.body.insert("tcpPort".into(), Value::from(tcp_port));
        packet
    }

    /// Pacote em texto puro que quem abre o TCP manda antes do TLS.
    pub fn to_connection_packet(&self, target_device_id: &str, target_protocol_version: u32) -> Packet {
        let mut packet = self.to_short_packet();
        packet.body.insert("targetDeviceId".into(), Value::from(target_device_id));
        packet.body.insert("targetProtocolVersion".into(), Value::from(target_protocol_version));
        packet
    }

    pub fn can_receive(&self, kind: &str) -> bool {
        self.incoming_capabilities.iter().any(|capability| capability == kind)
    }

    fn to_short_packet(&self) -> Packet {
        Packet::new(
            types::IDENTITY,
            json!({
                "deviceId": self.device_id,
                "deviceName": self.device_name,
                "protocolVersion": self.protocol_version,
            }),
        )
    }
}

/// O que se sabe de um aparelho antes do TLS (broadcast UDP ou identidade em texto puro).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Announcement {
    pub device_id: String,
    pub device_name: String,
    pub protocol_version: u32,
    pub tcp_port: Option<u16>,
    pub target_device_id: Option<String>,
    pub target_protocol_version: Option<u32>,
}

impl Announcement {
    pub fn from_packet(packet: &Packet) -> Result<Announcement, ProtocolError> {
        if !packet.is(types::IDENTITY) {
            return Err(ProtocolError::InvalidIdentity(format!("tipo {}", packet.kind)));
        }
        let device_id = packet.body_str("deviceId").unwrap_or_default();
        if !is_valid_device_id(device_id) {
            return Err(ProtocolError::InvalidIdentity(format!("deviceId {device_id:?}")));
        }
        let protocol_version =
            read_u32(packet, "protocolVersion").ok_or_else(|| ProtocolError::InvalidIdentity("sem protocolVersion".into()))?;
        Ok(Announcement {
            device_id: device_id.to_owned(),
            device_name: sanitize_device_name(packet.body_str("deviceName").unwrap_or_default()),
            protocol_version,
            tcp_port: read_u32(packet, "tcpPort").and_then(|port| u16::try_from(port).ok()),
            target_device_id: packet.body_str("targetDeviceId").map(str::to_owned),
            target_protocol_version: read_u32(packet, "targetProtocolVersion"),
        })
    }
}

fn read_u32(packet: &Packet, key: &str) -> Option<u32> {
    packet.body_i64(key).and_then(|value| u32::try_from(value).ok())
}

/// 32 a 38 caracteres `[a-zA-Z0-9_-]`.
pub fn is_valid_device_id(device_id: &str) -> bool {
    (32..=38).contains(&device_id.len())
        && device_id.bytes().all(|byte| byte.is_ascii_alphanumeric() || byte == b'_' || byte == b'-')
}

/// `UUIDv4` sem hífens, como manda a especificação.
pub fn generate_device_id() -> String {
    uuid::Uuid::new_v4().simple().to_string()
}

pub fn sanitize_device_name(name: &str) -> String {
    let cleaned: String = name.chars().filter(|char| !FORBIDDEN_NAME_CHARS.contains(*char)).collect();
    let trimmed: String = cleaned.split_whitespace().collect::<Vec<_>>().join(" ").chars().take(MAX_DEVICE_NAME).collect();
    let trimmed = trimmed.trim_end().to_owned();
    match trimmed.is_empty() {
        true => DEFAULT_DEVICE_NAME.to_owned(),
        false => trimmed,
    }
}
