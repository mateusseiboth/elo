use elo_protocol::{
    Announcement, DeviceType, Identity, Packet, ProtocolError, generate_device_id, is_valid_device_id, sanitize_device_name,
};
use serde_json::Value;

fn read_fixture(name: &str) -> Packet {
    let path = concat!(env!("CARGO_MANIFEST_DIR"), "/../../../protocol/fixtures/packets.json");
    let all: serde_json::Map<String, Value> = serde_json::from_str(&std::fs::read_to_string(path).unwrap()).unwrap();
    Packet::parse(&serde_json::to_vec(&all[name]).unwrap()).unwrap()
}

fn build_notebook() -> Identity {
    Identity {
        device_id: "740bd4b9b4184ee497d6caf1da8151be".into(),
        device_name: "Notebook".into(),
        device_type: DeviceType::Laptop,
        protocol_version: 8,
        incoming_capabilities: vec!["kdeconnect.ping".into(), "kdeconnect.elo.gallery.request".into()],
        outgoing_capabilities: vec!["kdeconnect.ping".into(), "kdeconnect.elo.gallery.items".into()],
    }
}

#[test]
fn identity_is_read_from_the_full_packet() {
    let identity = Identity::from_packet(&read_fixture("identity-full")).unwrap();

    assert_eq!(identity, build_notebook());
}

#[test]
fn identity_packet_matches_the_fixture_body() {
    let packet = build_notebook().to_packet();

    assert_eq!(packet.kind, "kdeconnect.identity");
    assert_eq!(packet.body, read_fixture("identity-full").body);
}

#[test]
fn discovery_packet_matches_the_fixture_body() {
    let packet = build_notebook().to_discovery_packet(1716);

    assert_eq!(packet.body, read_fixture("identity-discovery").body);
}

#[test]
fn connection_packet_matches_the_fixture_body() {
    let packet = build_notebook().to_connection_packet("abcdef1234567890abcdef1234567890", 8);

    assert_eq!(packet.body, read_fixture("identity-connection").body);
}

#[test]
fn announcement_reads_the_discovery_packet() {
    let announcement = Announcement::from_packet(&read_fixture("identity-discovery")).unwrap();

    assert_eq!(announcement.device_id, "740bd4b9b4184ee497d6caf1da8151be");
    assert_eq!(announcement.protocol_version, 8);
    assert_eq!(announcement.tcp_port, Some(1716));
    assert_eq!(announcement.target_device_id, None);
}

#[test]
fn announcement_reads_the_connection_target() {
    let announcement = Announcement::from_packet(&read_fixture("identity-connection")).unwrap();

    assert_eq!(announcement.target_device_id.as_deref(), Some("abcdef1234567890abcdef1234567890"));
    assert_eq!(announcement.target_protocol_version, Some(8));
}

#[test]
fn identity_rejects_an_invalid_device_id() {
    let mut packet = build_notebook().to_packet();
    packet.body.insert("deviceId".into(), "curto".into());

    assert!(matches!(Identity::from_packet(&packet), Err(ProtocolError::InvalidIdentity(_))));
}

#[test]
fn identity_rejects_another_packet_type() {
    assert!(matches!(Identity::from_packet(&read_fixture("ping")), Err(ProtocolError::InvalidIdentity(_))));
}

#[test]
fn identity_sanitizes_the_received_name_and_defaults_the_type() {
    let mut packet = build_notebook().to_packet();
    packet.body.insert("deviceName".into(), "Celular (da Ana)!".into());
    packet.body.insert("deviceType".into(), "geladeira".into());

    let identity = Identity::from_packet(&packet).unwrap();

    assert_eq!(identity.device_name, "Celular da Ana");
    assert_eq!(identity.device_type, DeviceType::Desktop);
}

#[test]
fn device_name_is_limited_to_32_characters() {
    let name = sanitize_device_name(&"á".repeat(40));

    assert_eq!(name.chars().count(), 32);
}

#[test]
fn empty_device_name_falls_back_to_a_default() {
    assert_eq!(sanitize_device_name("!!!"), "Dispositivo");
}

#[test]
fn generated_device_id_is_valid() {
    let id = generate_device_id();

    assert_eq!(id.len(), 32);
    assert!(is_valid_device_id(&id));
}

#[test]
fn device_id_validation_follows_the_protocol() {
    assert!(is_valid_device_id("740bd4b9b4184ee497d6caf1da8151be"));
    assert!(is_valid_device_id("740bd4b9-b418-4ee4-97d6-caf1da8151be"));
    assert!(!is_valid_device_id("740bd4b9b4184ee497d6caf1da8151"));
    assert!(!is_valid_device_id("740bd4b9b4184ee497d6caf1da8151be/"));
}
