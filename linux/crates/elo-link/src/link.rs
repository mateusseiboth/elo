use std::net::SocketAddr;

use elo_protocol::{Identity, Packet};
use rustls::pki_types::CertificateDer;
use tokio::io::{AsyncBufReadExt, AsyncReadExt, AsyncWriteExt, BufReader, ReadHalf, WriteHalf};
use tokio::net::TcpStream;

use crate::LinkError;

pub type TlsStream = tokio_rustls::TlsStream<TcpStream>;

/// Maior linha aceita numa conexão já estabelecida (igual ao kdeconnect-kde).
const MAX_PACKET_SIZE: u64 = 32 * 1024 * 1024;

/// Conexão TLS estabelecida e identificada com outro aparelho.
pub struct Link {
    pub identity: Identity,
    pub certificate: CertificateDer<'static>,
    pub address: SocketAddr,
    pub reader: LinkReader,
    pub writer: LinkWriter,
}

pub struct LinkReader {
    inner: BufReader<ReadHalf<TlsStream>>,
}

impl LinkReader {
    pub(crate) fn new(inner: BufReader<ReadHalf<TlsStream>>) -> LinkReader {
        LinkReader { inner }
    }

    /// Próximo pacote válido. `None` quando o outro lado fecha. Linhas inválidas são puladas.
    pub async fn read_packet(&mut self) -> Result<Option<Packet>, LinkError> {
        loop {
            let Some(line) = read_line(&mut self.inner, MAX_PACKET_SIZE).await? else {
                return Ok(None);
            };
            match Packet::parse(&line) {
                Ok(packet) => return Ok(Some(packet)),
                Err(error) => tracing::warn!("pacote descartado: {error}"),
            }
        }
    }
}

pub struct LinkWriter {
    inner: WriteHalf<TlsStream>,
}

impl LinkWriter {
    pub(crate) fn new(inner: WriteHalf<TlsStream>) -> LinkWriter {
        LinkWriter { inner }
    }

    pub async fn send(&mut self, packet: &Packet) -> Result<(), LinkError> {
        self.inner.write_all(&packet.to_line()).await?;
        self.inner.flush().await?;
        Ok(())
    }

    pub async fn close(mut self) {
        let _ = self.inner.shutdown().await;
    }
}

/// Lê até `\n`. `None` em fim de fluxo sem dados; erro se passar de `limit`.
pub(crate) async fn read_line<R>(reader: &mut R, limit: u64) -> Result<Option<Vec<u8>>, LinkError>
where
    R: tokio::io::AsyncBufRead + Unpin,
{
    let mut line = Vec::new();
    let read = reader.take(limit + 1).read_until(b'\n', &mut line).await?;
    if read == 0 {
        return Ok(None);
    }
    if line.last() != Some(&b'\n') {
        let reason = match u64::try_from(line.len()).unwrap_or(u64::MAX) > limit {
            true => "pacote grande demais",
            false => "conexão fechada no meio de um pacote",
        };
        return Err(LinkError::Handshake(reason.into()));
    }
    Ok(Some(line))
}
