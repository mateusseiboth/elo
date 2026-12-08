//! Transporte do Elo: certificado, TLS, descoberta UDP, handshake e payload.

mod credentials;
mod discovery;
mod error;
mod handshake;
mod link;
mod payload;
mod tls;

pub use credentials::{Credentials, read_common_name, read_public_key};
pub use discovery::{Discovery, UDP_PORT, bind_tcp_listener};
pub use error::LinkError;
pub use handshake::{LocalDevice, TrustStore, accept_from, connect_to};
pub use link::{Link, LinkReader, LinkWriter, TlsStream};
pub use payload::{PayloadOffer, open_payload};
pub use rustls::pki_types::CertificateDer;
