#[derive(Debug, thiserror::Error)]
pub enum ProtocolError {
    #[error("pacote inválido: {0}")]
    InvalidPacket(String),
    #[error("identidade inválida: {0}")]
    InvalidIdentity(String),
}
