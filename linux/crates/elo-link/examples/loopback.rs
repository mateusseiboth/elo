//! Verificação manual do transporte: dois aparelhos no mesmo processo, handshake e payload.
//! `cargo run -p elo-link --example loopback`

use std::net::{IpAddr, Ipv4Addr};

use elo_link::{CertificateDer, Credentials, LocalDevice, PayloadOffer, TrustStore, accept_from, connect_to, open_payload};
use elo_protocol::{Announcement, DeviceType, Identity, Packet, generate_device_id};
use tokio::io::AsyncReadExt;
use tokio::net::TcpListener;

struct NoTrust;

impl TrustStore for NoTrust {
    fn find_certificate(&self, _device_id: &str) -> Option<CertificateDer<'static>> {
        None
    }
}

fn build_device(name: &str) -> LocalDevice {
    let device_id = generate_device_id();
    LocalDevice {
        credentials: Credentials::generate(&device_id).unwrap(),
        identity: Identity {
            device_id,
            device_name: name.into(),
            device_type: DeviceType::Laptop,
            protocol_version: 8,
            incoming_capabilities: vec!["kdeconnect.ping".into()],
            outgoing_capabilities: vec!["kdeconnect.ping".into()],
        },
    }
}

#[tokio::main]
async fn main() {
    let pc = build_device("PC");
    let phone = build_device("Celular");
    let listener = TcpListener::bind((Ipv4Addr::LOCALHOST, 0)).await.unwrap();
    let port = listener.local_addr().unwrap().port();

    let announcement = Announcement::from_packet(&pc.identity.to_discovery_packet(port)).unwrap();
    let pc_side = {
        let pc = pc.clone();
        tokio::spawn(async move {
            let (stream, peer) = listener.accept().await.unwrap();
            accept_from(&pc, &NoTrust, stream, peer).await.unwrap()
        })
    };
    let mut phone_link = connect_to(&phone, &NoTrust, IpAddr::V4(Ipv4Addr::LOCALHOST), &announcement).await.unwrap();
    let mut pc_link = pc_side.await.unwrap();
    println!("celular vê: {} ({})", phone_link.identity.device_name, phone_link.identity.device_id);
    println!("PC vê: {} ({})", pc_link.identity.device_name, pc_link.identity.device_id);

    phone_link.writer.send(&Packet::new("kdeconnect.ping", serde_json::json!({ "message": "olá" }))).await.unwrap();
    let ping = pc_link.reader.read_packet().await.unwrap().unwrap();
    println!("PC recebeu: {} {:?}", ping.kind, ping.body_str("message"));

    let offer = PayloadOffer::open(&pc.credentials, pc_link.certificate.clone()).await.unwrap();
    let payload_port = offer.port;
    let upload = tokio::spawn(offer.send(&b"conteudo do arquivo"[..]));
    let mut download =
        open_payload(&phone.credentials, phone_link.certificate.clone(), IpAddr::V4(Ipv4Addr::LOCALHOST), payload_port)
            .await
            .unwrap();
    let mut received = String::new();
    download.read_to_string(&mut received).await.unwrap();
    println!("payload pela porta {payload_port}: {received:?} ({} bytes enviados)", upload.await.unwrap().unwrap());

    let key_pc = elo_protocol::verification_key(
        &pc.credentials.public_key(),
        &elo_link::read_public_key(&pc_link.certificate).unwrap(),
        1,
    );
    let key_phone = elo_protocol::verification_key(
        &phone.credentials.public_key(),
        &elo_link::read_public_key(&phone_link.certificate).unwrap(),
        1,
    );
    println!("código de verificação: PC {key_pc} / celular {key_phone}");
}
