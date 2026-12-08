//! Handshake do KDE Connect v8.
//!
//! Quem recebeu o UDP abre o TCP, manda a identidade curta em texto puro e vira o **servidor**
//! TLS. Quem aceitou o TCP lê essa identidade e vira o **cliente** TLS. Depois os dois trocam a
//! identidade completa já cifrada, que tem que bater com a de antes.

use std::net::{IpAddr, SocketAddr};
use std::time::Duration;

use elo_protocol::{Announcement, Identity, PROTOCOL_VERSION, Packet};
use rustls::pki_types::{CertificateDer, ServerName};
use socket2::{SockRef, TcpKeepalive};
use tokio::io::{AsyncReadExt, AsyncWriteExt, BufReader};
use tokio::net::TcpStream;
use tokio_rustls::{TlsAcceptor, TlsConnector};

use crate::error::with_timeout;
use crate::link::read_line;
use crate::tls::{build_client_config, build_server_config};
use crate::{Credentials, Link, LinkError, LinkReader, LinkWriter, TlsStream, read_common_name};

const MAX_IDENTITY_SIZE: usize = 8192;
const CONNECT_SECONDS: u64 = 5;
const IDENTITY_SECONDS: u64 = 5;

/// O próprio aparelho: identidade anunciada e certificado.
#[derive(Debug, Clone)]
pub struct LocalDevice {
    pub identity: Identity,
    pub credentials: Credentials,
}

/// Onde o handshake procura o certificado guardado de um aparelho pareado.
pub trait TrustStore: Send + Sync {
    fn find_certificate(&self, device_id: &str) -> Option<CertificateDer<'static>>;
}

/// Conecta a um aparelho que se anunciou por UDP.
pub async fn connect_to(
    local: &LocalDevice,
    trust: &dyn TrustStore,
    address: IpAddr,
    announcement: &Announcement,
) -> Result<Link, LinkError> {
    require_supported_version(announcement.protocol_version)?;
    let port = announcement.tcp_port.ok_or_else(|| LinkError::Handshake("anúncio sem tcpPort".into()))?;
    let peer = SocketAddr::new(address, port);
    let mut stream = with_timeout(CONNECT_SECONDS, "conexão TCP", async { Ok(TcpStream::connect(peer).await?) }).await?;
    configure_socket(&stream);
    let hello = local.identity.to_connection_packet(&announcement.device_id, announcement.protocol_version);
    stream.write_all(&hello.to_line()).await?;

    let config = build_server_config(&local.credentials, trust.find_certificate(&announcement.device_id))?;
    let tls = with_timeout(CONNECT_SECONDS, "TLS", async { Ok(TlsAcceptor::from(config).accept(stream).await?) }).await?;
    finish(local, TlsStream::from(tls), peer, announcement).await
}

/// Atende uma conexão TCP que outro aparelho abriu até nós.
pub async fn accept_from(
    local: &LocalDevice,
    trust: &dyn TrustStore,
    mut stream: TcpStream,
    peer: SocketAddr,
) -> Result<Link, LinkError> {
    configure_socket(&stream);
    let line = with_timeout(IDENTITY_SECONDS, "identidade", read_plain_line(&mut stream)).await?;
    let announcement = Announcement::from_packet(&Packet::parse(&line)?)?;
    require_supported_version(announcement.protocol_version)?;
    require_target(&announcement, &local.identity.device_id)?;

    let config = build_client_config(&local.credentials, trust.find_certificate(&announcement.device_id))?;
    let server_name = ServerName::IpAddress(peer.ip().into());
    let tls = with_timeout(CONNECT_SECONDS, "TLS", async { Ok(TlsConnector::from(config).connect(server_name, stream).await?) })
        .await?;
    finish(local, TlsStream::from(tls), peer, &announcement).await
}

async fn finish(local: &LocalDevice, tls: TlsStream, peer: SocketAddr, announcement: &Announcement) -> Result<Link, LinkError> {
    let certificate = read_peer_certificate(&tls)?;
    let (read, mut write) = tokio::io::split(tls);
    write.write_all(&local.identity.to_packet().to_line()).await?;
    write.flush().await?;

    let mut reader = BufReader::new(read);
    let line = with_timeout(IDENTITY_SECONDS, "identidade segura", async {
        read_line(&mut reader, 32 * 1024 * 1024).await?.ok_or_else(|| LinkError::Handshake("conexão fechada".into()))
    })
    .await?;
    let identity = Identity::from_packet(&Packet::parse(&line)?)?;
    require_same_device(&identity, announcement)?;
    require_certificate_of(&certificate, &identity.device_id)?;

    Ok(Link { identity, certificate, address: peer, reader: LinkReader::new(reader), writer: LinkWriter::new(write) })
}

fn read_peer_certificate(tls: &TlsStream) -> Result<CertificateDer<'static>, LinkError> {
    let (_, connection) = tls.get_ref();
    let certificates = connection.peer_certificates().unwrap_or_default();
    let first = certificates.first().ok_or_else(|| LinkError::Handshake("o outro lado não mandou certificado".into()))?;
    Ok(first.clone().into_owned())
}

/// Lê byte a byte: o que vier depois do `\n` já é TLS e não pode ser consumido aqui.
async fn read_plain_line(stream: &mut TcpStream) -> Result<Vec<u8>, LinkError> {
    let mut line = Vec::with_capacity(512);
    loop {
        let byte = stream.read_u8().await?;
        if byte == b'\n' {
            return Ok(line);
        }
        if line.len() >= MAX_IDENTITY_SIZE {
            return Err(LinkError::Handshake("identidade grande demais".into()));
        }
        line.push(byte);
    }
}

fn require_supported_version(version: u32) -> Result<(), LinkError> {
    match version >= PROTOCOL_VERSION {
        true => Ok(()),
        false => Err(LinkError::Handshake(format!("protocolo {version} antigo demais"))),
    }
}

fn require_target(announcement: &Announcement, own_device_id: &str) -> Result<(), LinkError> {
    match announcement.target_device_id.as_deref() {
        Some(target) if target != own_device_id => Err(LinkError::Handshake(format!("conexão destinada a {target}"))),
        _ => Ok(()),
    }
}

fn require_same_device(identity: &Identity, announcement: &Announcement) -> Result<(), LinkError> {
    if identity.device_id != announcement.device_id {
        return Err(LinkError::Handshake("deviceId mudou no meio do handshake".into()));
    }
    if identity.protocol_version != announcement.protocol_version {
        return Err(LinkError::Handshake("protocolVersion mudou no meio do handshake".into()));
    }
    Ok(())
}

fn require_certificate_of(certificate: &CertificateDer<'_>, device_id: &str) -> Result<(), LinkError> {
    match read_common_name(certificate).as_deref() == Some(device_id) {
        true => Ok(()),
        false => Err(LinkError::Handshake("o certificado não é do aparelho anunciado".into())),
    }
}

/// Keepalive agressivo como no kdeconnect-kde: queda de Wi-Fi é detectada em menos de um minuto.
pub(crate) fn configure_socket(stream: &TcpStream) {
    let socket = SockRef::from(stream);
    let keepalive = TcpKeepalive::new().with_time(Duration::from_secs(10)).with_interval(Duration::from_secs(5)).with_retries(3);
    let _ = socket.set_tcp_keepalive(&keepalive);
    let _ = socket.set_tcp_user_timeout(Some(Duration::from_secs(60)));
    let _ = stream.set_nodelay(true);
}
