//! Contatos do celular (vCard), para dar nome a números em SMS e chamadas.

use std::collections::BTreeMap;
use std::sync::Arc;

use elo_protocol::{Packet, types};
use serde_json::{Value, json};

use super::{ActionResult, Plugin};
use crate::device::DeviceHandle;

#[derive(Default)]
pub struct Contacts;

/// `(nome, telefones)` de um vCard 2.1/3.0.
fn parse_vcard(vcard: &str) -> (String, Vec<String>) {
    let mut name = String::new();
    let mut numbers = Vec::new();
    for line in vcard.lines() {
        let Some((key, value)) = line.split_once(':') else {
            continue;
        };
        let field = key.split(';').next().unwrap_or_default().to_ascii_uppercase();
        match field.as_str() {
            "FN" => value.trim().clone_into(&mut name),
            "TEL" => numbers.push(value.trim().to_owned()),
            _ => {}
        }
    }
    (name, numbers)
}

fn receive_vcards(device: &DeviceHandle, packet: &Packet) {
    let mut contacts: BTreeMap<String, Value> =
        device.status("contacts").and_then(|value| value.as_object().cloned()).map_or_default(|map| map.into_iter().collect());
    for uid in packet.body_strings("uids") {
        let Some(vcard) = packet.body_str(&uid) else {
            continue;
        };
        let (name, numbers) = parse_vcard(vcard);
        contacts.insert(uid, json!({ "name": name, "numbers": numbers }));
    }
    device.set_status("contacts", Value::Object(contacts.into_iter().collect()));
}

impl Plugin for Contacts {
    fn key(&self) -> &'static str {
        "contacts"
    }

    fn incoming(&self) -> &'static [&'static str] {
        &[types::CONTACTS_RESPONSE_UIDS, types::CONTACTS_RESPONSE_VCARDS]
    }

    fn outgoing(&self) -> &'static [&'static str] {
        &[types::CONTACTS_REQUEST_ALL, types::CONTACTS_REQUEST_VCARDS]
    }

    fn actions(&self) -> &'static [&'static str] {
        &["refresh"]
    }

    fn on_connected(self: Arc<Self>, device: &DeviceHandle) {
        device.send(Packet::new(types::CONTACTS_REQUEST_ALL, json!({})));
    }

    fn on_packet(self: Arc<Self>, device: &DeviceHandle, packet: Packet) {
        if packet.is(types::CONTACTS_RESPONSE_VCARDS) {
            receive_vcards(device, &packet);
            return;
        }
        let uids = packet.body_strings("uids");
        if !uids.is_empty() {
            device.send(Packet::new(types::CONTACTS_REQUEST_VCARDS, json!({ "uids": uids })));
        }
    }

    fn invoke(self: Arc<Self>, device: DeviceHandle, _action: &str, _args: Value) -> ActionResult {
        Box::pin(async move { Ok(json!({ "sent": device.send(Packet::new(types::CONTACTS_REQUEST_ALL, json!({}))) })) })
    }
}
