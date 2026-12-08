use elo_protocol::{Packet, ProtocolError};
use serde_json::{Value, json};

fn read_fixtures() -> serde_json::Map<String, Value> {
    let path = concat!(env!("CARGO_MANIFEST_DIR"), "/../../../protocol/fixtures/packets.json");
    let text = std::fs::read_to_string(path).expect("fixtures do protocolo");
    serde_json::from_str(&text).expect("fixtures em JSON válido")
}

#[test]
fn every_fixture_survives_a_round_trip() {
    for (name, expected) in read_fixtures() {
        let line = serde_json::to_vec(&expected).unwrap();
        let packet = Packet::parse(&line).unwrap_or_else(|error| panic!("{name}: {error}"));

        let written: Value = serde_json::from_slice(&packet.to_line()).unwrap();

        assert_eq!(written, expected, "{name}");
    }
}

#[test]
fn line_is_compact_json_ending_in_a_single_newline() {
    let packet = Packet::new("kdeconnect.ping", json!({ "message": "linha 1\nlinha 2" }));

    let line = packet.to_line();

    assert_eq!(line.last(), Some(&b'\n'));
    assert_eq!(line.split(|byte| *byte == b'\n').count(), 2);
}

#[test]
fn parse_accepts_the_trailing_newline() {
    let packet = Packet::parse(b"{\"id\":0,\"type\":\"kdeconnect.ping\",\"body\":{}}\n").unwrap();

    assert_eq!(packet.kind, "kdeconnect.ping");
}

#[test]
fn new_packet_carries_a_timestamp_id() {
    let packet = Packet::new("kdeconnect.ping", json!({}));

    assert!(packet.id > 1_700_000_000_000);
}

#[test]
fn parse_rejects_invalid_packets() {
    let cases: [&[u8]; 5] = [
        b"nao e json",
        b"{\"id\":0,\"body\":{}}",
        b"{\"id\":0,\"type\":\"kdeconnect.ping\",\"body\":[]}",
        b"{\"id\":0,\"type\":\"outro.ping\",\"body\":{}}",
        b"{\"id\":0,\"type\":\"kdeconnect.Ping\",\"body\":{}}",
    ];

    for line in cases {
        assert!(matches!(Packet::parse(line), Err(ProtocolError::InvalidPacket(_))), "{}", String::from_utf8_lossy(line));
    }
}

#[test]
fn payload_fields_are_exposed() {
    let packet = Packet::new("kdeconnect.share.request", json!({ "filename": "a.txt" })).with_payload(10, 1739);

    assert_eq!(packet.payload_size, Some(10));
    assert_eq!(packet.payload_port(), Some(1739));
}

#[test]
fn body_accessors_read_typed_fields() {
    let packet = Packet::new("kdeconnect.battery", json!({ "currentCharge": 15, "isCharging": true, "name": "x" }));

    assert_eq!(packet.body_i64("currentCharge"), Some(15));
    assert_eq!(packet.body_bool("isCharging"), Some(true));
    assert_eq!(packet.body_str("name"), Some("x"));
    assert_eq!(packet.body_str("ausente"), None);
}
