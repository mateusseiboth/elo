//! Protocolo do Elo: KDE Connect v8 mais as extensões `kdeconnect.elo.*`.
//!
//! Este crate não faz IO: só monta, lê e valida pacotes. Rede e TLS ficam no `elo-link`.

mod error;
mod identity;
mod packet;
mod pairing;
pub mod types;

pub use error::ProtocolError;
pub use identity::{
    Announcement, DeviceType, Identity, PROTOCOL_VERSION, generate_device_id, is_valid_device_id, sanitize_device_name,
};
pub use packet::Packet;
pub use pairing::{
    PairMessage, PairOutcome, PairState, apply_pair_message, build_pair_request, build_pair_response, is_pair_timestamp_fresh,
    verification_key,
};
