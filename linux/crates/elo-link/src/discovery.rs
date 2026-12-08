use std::net::{IpAddr, Ipv4Addr, SocketAddr};

use elo_protocol::{Announcement, Identity, Packet};
use socket2::{Domain, Protocol, Socket, Type};
use tokio::net::{TcpListener, UdpSocket};

use crate::LinkError;

pub const UDP_PORT: u16 = 1716;
const TCP_PORTS: std::ops::RangeInclusive<u16> = 1716..=1764;

/// Socket UDP de descoberta: anuncia e escuta anúncios na porta 1716.
pub struct Discovery {
    socket: UdpSocket,
}

impl Discovery {
    pub fn bind() -> Result<Discovery, LinkError> {
        let socket = Socket::new(Domain::IPV4, Type::DGRAM, Some(Protocol::UDP))?;
        socket.set_reuse_address(true)?;
        socket.set_reuse_port(true)?;
        socket.set_broadcast(true)?;
        socket.set_nonblocking(true)?;
        socket.bind(&SocketAddr::from((Ipv4Addr::UNSPECIFIED, UDP_PORT)).into())?;
        Ok(Discovery { socket: UdpSocket::from_std(socket.into())? })
    }

    /// Broadcast em todas as redes, mais os endereços cadastrados à mão.
    pub async fn announce(&self, identity: &Identity, tcp_port: u16, extra: &[IpAddr]) {
        let line = identity.to_discovery_packet(tcp_port).to_line();
        let broadcasts = find_broadcast_addresses().into_iter().map(IpAddr::V4);
        for address in broadcasts.chain(extra.iter().copied()) {
            if let Err(error) = self.socket.send_to(&line, (address, UDP_PORT)).await {
                tracing::debug!("anúncio para {address} falhou: {error}");
            }
        }
    }

    pub async fn announce_to(&self, identity: &Identity, tcp_port: u16, address: IpAddr) -> Result<(), LinkError> {
        self.socket.send_to(&identity.to_discovery_packet(tcp_port).to_line(), (address, UDP_PORT)).await?;
        Ok(())
    }

    /// Próximo anúncio válido de outro aparelho.
    pub async fn receive(&self, own_device_id: &str) -> Result<(IpAddr, Announcement), LinkError> {
        let mut buffer = vec![0u8; 8192];
        loop {
            let (size, sender) = self.socket.recv_from(&mut buffer).await?;
            let parsed = Packet::parse(&buffer[..size]).ok().and_then(|packet| Announcement::from_packet(&packet).ok());
            let Some(announcement) = parsed else {
                continue;
            };
            if announcement.device_id == own_device_id || announcement.tcp_port.is_none() {
                continue;
            }
            return Ok((sender.ip(), announcement));
        }
    }
}

fn find_broadcast_addresses() -> Vec<Ipv4Addr> {
    let interfaces = if_addrs::get_if_addrs().unwrap_or_default();
    let directed =
        interfaces.into_iter().filter(|interface| !interface.is_loopback()).filter_map(|interface| match interface.addr {
            if_addrs::IfAddr::V4(address) => address.broadcast,
            if_addrs::IfAddr::V6(_) => None,
        });
    let mut addresses: Vec<Ipv4Addr> = std::iter::once(Ipv4Addr::BROADCAST).chain(directed).collect();
    addresses.dedup();
    addresses
}

/// Primeira porta TCP livre entre 1716 e 1764.
pub async fn bind_tcp_listener() -> Result<(TcpListener, u16), LinkError> {
    for port in TCP_PORTS {
        if let Ok(listener) = TcpListener::bind((Ipv4Addr::UNSPECIFIED, port)).await {
            return Ok((listener, port));
        }
    }
    Err(LinkError::Handshake("nenhuma porta livre entre 1716 e 1764".into()))
}
