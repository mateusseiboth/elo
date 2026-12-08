use elo_protocol::ProtocolError;

#[derive(Debug, thiserror::Error)]
pub enum LinkError {
    #[error("rede: {0}")]
    Io(#[from] std::io::Error),
    #[error("TLS: {0}")]
    Tls(#[from] rustls::Error),
    #[error(transparent)]
    Protocol(#[from] ProtocolError),
    #[error("certificado: {0}")]
    Certificate(String),
    #[error("handshake: {0}")]
    Handshake(String),
    #[error("tempo esgotado: {0}")]
    Timeout(&'static str),
}

impl From<rcgen::Error> for LinkError {
    fn from(error: rcgen::Error) -> LinkError {
        LinkError::Certificate(error.to_string())
    }
}

/// Aplica um prazo e converte o estouro em `LinkError::Timeout`.
pub(crate) async fn with_timeout<T>(
    seconds: u64,
    stage: &'static str,
    future: impl Future<Output = Result<T, LinkError>>,
) -> Result<T, LinkError> {
    tokio::time::timeout(std::time::Duration::from_secs(seconds), future).await.map_err(|_| LinkError::Timeout(stage))?
}
