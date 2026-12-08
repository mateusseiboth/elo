use serde::{Deserialize, Serialize};
use serde_json::{Map, Value, json};

use crate::ProtocolError;

/// Um pacote do protocolo: uma linha de JSON compacto terminada em `\n`.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Packet {
    #[serde(default)]
    pub id: i64,
    #[serde(rename = "type")]
    pub kind: String,
    pub body: Map<String, Value>,
    #[serde(rename = "payloadSize", default, skip_serializing_if = "Option::is_none")]
    pub payload_size: Option<i64>,
    #[serde(rename = "payloadTransferInfo", default, skip_serializing_if = "Option::is_none")]
    pub payload_transfer_info: Option<Map<String, Value>>,
}

impl Packet {
    /// `body` que não for objeto vira um corpo vazio.
    pub fn new(kind: impl Into<String>, body: Value) -> Packet {
        let Value::Object(body) = body else {
            return Packet::new(kind, json!({}));
        };
        Packet { id: now_millis(), kind: kind.into(), body, payload_size: None, payload_transfer_info: None }
    }

    pub fn parse(line: &[u8]) -> Result<Packet, ProtocolError> {
        let packet: Packet =
            serde_json::from_slice(line.trim_ascii_end()).map_err(|error| ProtocolError::InvalidPacket(error.to_string()))?;
        if !is_valid_kind(&packet.kind) {
            return Err(ProtocolError::InvalidPacket(format!("tipo fora do padrão: {}", packet.kind)));
        }
        Ok(packet)
    }

    /// # Panics
    /// Nunca: o pacote só tem tipos que o `serde_json` sempre serializa.
    pub fn to_line(&self) -> Vec<u8> {
        let mut line = serde_json::to_vec(self).expect("pacote sempre serializa");
        line.push(b'\n');
        line
    }

    #[must_use]
    pub fn with_payload(mut self, size: i64, port: u16) -> Packet {
        self.payload_size = Some(size);
        self.payload_transfer_info = Some(Map::from_iter([("port".to_owned(), Value::from(port))]));
        self
    }

    pub fn payload_port(&self) -> Option<u16> {
        let port = self.payload_transfer_info.as_ref()?.get("port")?.as_u64()?;
        u16::try_from(port).ok()
    }

    pub fn is(&self, kind: &str) -> bool {
        self.kind == kind
    }

    pub fn body_str(&self, key: &str) -> Option<&str> {
        self.body.get(key)?.as_str()
    }

    pub fn body_bool(&self, key: &str) -> Option<bool> {
        self.body.get(key)?.as_bool()
    }

    /// Aceita inteiro ou número com ponto (o protocolo só tem `Number`).
    pub fn body_i64(&self, key: &str) -> Option<i64> {
        let value = self.body.get(key)?;
        #[expect(clippy::cast_possible_truncation, reason = "Number do protocolo é double; inteiros grandes chegam como i64")]
        value.as_i64().or_else(|| value.as_f64().map(|number| number as i64))
    }

    pub fn body_f64(&self, key: &str) -> Option<f64> {
        self.body.get(key)?.as_f64()
    }

    pub fn body_strings(&self, key: &str) -> Vec<String> {
        let Some(Value::Array(items)) = self.body.get(key) else {
            return Vec::new();
        };
        items.iter().filter_map(|item| item.as_str().map(str::to_owned)).collect()
    }
}

/// `^kdeconnect(\.[a-z_]+)+$`
fn is_valid_kind(kind: &str) -> bool {
    let Some(rest) = kind.strip_prefix("kdeconnect.") else {
        return false;
    };
    rest.split('.').all(|part| !part.is_empty() && part.bytes().all(|byte| byte.is_ascii_lowercase() || byte == b'_'))
}

pub(crate) fn now_millis() -> i64 {
    let elapsed = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).unwrap_or_default();
    i64::try_from(elapsed.as_millis()).unwrap_or(i64::MAX)
}
