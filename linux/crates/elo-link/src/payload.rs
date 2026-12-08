//! Payload: arquivo ou fluxo que acompanha um pacote, numa conexão TLS separada.
//!
//! Quem envia escuta numa porta entre 1739 e 1764 e é o servidor TLS; quem recebe conecta como
//! cliente. Só entre aparelhos pareados, então os dois lados exigem o certificado guardado.

use std::net::{IpAddr, Ipv4Addr};
use std::sync::Arc;

use rustls::ServerConfig;
use rustls::pki_types::{CertificateDer, ServerName};
use tokio::io::{AsyncRead, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};
use tokio_rustls::{TlsAcceptor, TlsConnector};

use crate::error::with_timeout;
use crate::handshake::configure_socket;
use crate::tls::{build_client_config, build_server_config};
use crate::{Credentials, LinkError, TlsStream};

const PAYLOAD_PORTS: std::ops::RangeInclusive<u16> = 1739..=1764;
const ACCEPT_SECONDS: u64 = 30;

/// Porta aberta esperando o outro lado buscar o payload.
pub struct PayloadOffer {
    listener: TcpListener,
    pub port: u16,
    config: Arc<ServerConfig>,
}

impl PayloadOffer {
    pub async fn open(credentials: &Credentials, peer_certificate: CertificateDer<'static>) -> Result<PayloadOffer, LinkError> {
        let config = build_server_config(credentials, Some(peer_certificate))?;
        for port in PAYLOAD_PORTS {
            if let Ok(listener) = TcpListener::bind((Ipv4Addr::UNSPECIFIED, port)).await {
                return Ok(PayloadOffer { listener, port, config });
            }
        }
        Err(LinkError::Handshake("nenhuma porta livre para o payload".into()))
    }

    /// Espera a conexão e devolve o canal cifrado, para quem vai escrever um fluxo contínuo.
    pub async fn accept(self) -> Result<TlsStream, LinkError> {
        let (stream, _) = with_timeout(ACCEPT_SECONDS, "busca do payload", async { Ok(self.listener.accept().await?) }).await?;
        configure_socket(&stream);
        let tls =
            with_timeout(ACCEPT_SECONDS, "TLS do payload", async { Ok(TlsAcceptor::from(self.config).accept(stream).await?) })
                .await?;
        Ok(TlsStream::from(tls))
    }

    /// Espera a conexão, copia `source` inteiro e fecha. Devolve os bytes enviados.
    pub async fn send(self, mut source: impl AsyncRead + Unpin) -> Result<u64, LinkError> {
        let mut tls = self.accept().await?;
        let sent = tokio::io::copy(&mut source, &mut tls).await?;
        tls.shutdown().await?;
        Ok(sent)
    }
}

/// Conecta à porta anunciada e devolve o fluxo do payload para leitura.
pub async fn open_payload(
    credentials: &Credentials,
    peer_certificate: CertificateDer<'static>,
    address: IpAddr,
    port: u16,
) -> Result<TlsStream, LinkError> {
    let config = build_client_config(credentials, Some(peer_certificate))?;
    let stream =
        with_timeout(ACCEPT_SECONDS, "conexão do payload", async { Ok(TcpStream::connect((address, port)).await?) }).await?;
    configure_socket(&stream);
    let tls = TlsConnector::from(config).connect(ServerName::IpAddress(address.into()), stream).await?;
    Ok(TlsStream::from(tls))
}
