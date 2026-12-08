//! SMS no computador: conversas, mensagens, envio e anexos.

use std::collections::{BTreeMap, HashMap};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use anyhow::anyhow;
use elo_protocol::{Packet, types};
use serde_json::{Value, json};

use super::{ActionResult, Plugin, require_str};
use crate::config::cache_dir;
use crate::device::DeviceHandle;

const REPLY_TIMEOUT: Duration = Duration::from_secs(10);
const SMS_VERSION: i64 = 2;

/// conversa → mensagem (`_id`) → mensagem.
type Threads = BTreeMap<i64, BTreeMap<i64, Value>>;

#[derive(Default)]
pub struct Sms {
    /// aparelho → conversas.
    threads: Mutex<HashMap<String, Threads>>,
}

impl Sms {
    fn merge(&self, device_id: &str, messages: &[Value]) -> Vec<i64> {
        let Ok(mut threads) = self.threads.lock() else {
            return Vec::new();
        };
        let device_threads = threads.entry(device_id.to_owned()).or_default();
        let mut touched = Vec::new();
        for message in messages {
            let (Some(thread), Some(id)) = (message["thread_id"].as_i64(), message["_id"].as_i64()) else {
                continue;
            };
            device_threads.entry(thread).or_default().insert(id, message.clone());
            touched.push(thread);
        }
        touched.sort_unstable();
        touched.dedup();
        touched
    }

    /// Última mensagem de cada conversa, da mais recente para a mais antiga.
    fn list_conversations(&self, device_id: &str) -> Value {
        let Ok(threads) = self.threads.lock() else {
            return json!([]);
        };
        let mut latest: Vec<Value> = threads.get(device_id).map_or_default(|threads| {
            threads
                .values()
                .filter_map(|messages| messages.values().max_by_key(|message| message["date"].as_i64().unwrap_or(0)).cloned())
                .collect()
        });
        latest.sort_by_key(|message| std::cmp::Reverse(message["date"].as_i64().unwrap_or(0)));
        Value::Array(latest)
    }

    /// Resumo leve para o app e a busca do GNOME: a última mensagem de cada conversa.
    fn summarize_conversations(&self, device_id: &str) -> Value {
        const MAX_THREADS: usize = 60;
        const MAX_PREVIEW: usize = 90;
        let summary: Vec<Value> = self
            .list_conversations(device_id)
            .as_array()
            .into_iter()
            .flatten()
            .take(MAX_THREADS)
            .map(|message| {
                json!({
                    "threadId": message["thread_id"],
                    "address": message["addresses"][0]["address"],
                    "body": message["body"].as_str().unwrap_or_default().chars().take(MAX_PREVIEW).collect::<String>(),
                    "date": message["date"],
                })
            })
            .collect();
        Value::Array(summary)
    }

    fn list_messages(&self, device_id: &str, thread_id: i64) -> Value {
        let Ok(threads) = self.threads.lock() else {
            return json!([]);
        };
        let mut messages: Vec<Value> = threads
            .get(device_id)
            .and_then(|threads| threads.get(&thread_id))
            .map_or_default(|messages| messages.values().cloned().collect());
        messages.sort_by_key(|message| message["date"].as_i64().unwrap_or(0));
        Value::Array(messages)
    }

    async fn request_conversations(&self, device: &DeviceHandle) -> Value {
        let request = Packet::new(types::SMS_REQUEST_CONVERSATIONS, json!({}));
        let _ = device.request(request, "sms.messages", REPLY_TIMEOUT).await;
        self.list_conversations(&device.id)
    }

    async fn request_conversation(&self, device: &DeviceHandle, args: &Value) -> anyhow::Result<Value> {
        let thread_id = args["threadId"].as_i64().ok_or_else(|| anyhow!("falta o argumento threadId"))?;
        let mut body = json!({ "threadID": thread_id });
        if let Some(count) = args["numberToRequest"].as_i64() {
            body["numberToRequest"] = json!(count);
        }
        if let Some(start) = args["rangeStartTimestamp"].as_i64() {
            body["rangeStartTimestamp"] = json!(start);
        }
        let _ = device.request(Packet::new(types::SMS_REQUEST_CONVERSATION, body), "sms.messages", REPLY_TIMEOUT).await;
        Ok(self.list_messages(&device.id, thread_id))
    }

    async fn request_attachment(device: &DeviceHandle, args: &Value) -> anyhow::Result<Value> {
        let unique = require_str(args, "uniqueIdentifier")?.to_owned();
        let path = cache_dir("sms").join(unique.replace(['/', '\\'], "_"));
        if path.exists() {
            return Ok(json!({ "path": path }));
        }
        let body = json!({ "part_id": args["partId"].as_i64().unwrap_or(0), "unique_identifier": unique });
        let packet = device
            .request(Packet::new(types::SMS_REQUEST_ATTACHMENT, body), &format!("sms.attachment:{unique}"), REPLY_TIMEOUT)
            .await?;
        let path = device.download_to(&packet, &path).await?;
        Ok(json!({ "path": path }))
    }
}

fn send_message(device: &DeviceHandle, args: &Value) -> anyhow::Result<Value> {
    let addresses: Vec<Value> = args["addresses"]
        .as_array()
        .ok_or_else(|| anyhow!("falta o argumento addresses"))?
        .iter()
        .filter_map(Value::as_str)
        .map(|address| json!({ "address": address }))
        .collect();
    let mut body = json!({ "addresses": addresses, "messageBody": require_str(args, "text")?, "version": SMS_VERSION });
    if let Some(sub_id) = args["subId"].as_i64() {
        body["subID"] = json!(sub_id);
    }
    Ok(json!({ "sent": device.send(Packet::new(types::SMS_REQUEST, body)) }))
}

impl Plugin for Sms {
    fn key(&self) -> &'static str {
        "sms"
    }

    fn incoming(&self) -> &'static [&'static str] {
        &[types::SMS_MESSAGES, types::SMS_ATTACHMENT_FILE]
    }

    fn outgoing(&self) -> &'static [&'static str] {
        &[types::SMS_REQUEST, types::SMS_REQUEST_CONVERSATIONS, types::SMS_REQUEST_CONVERSATION, types::SMS_REQUEST_ATTACHMENT]
    }

    fn actions(&self) -> &'static [&'static str] {
        &["conversations", "conversation", "send", "attachment"]
    }

    /// Pede a última mensagem de cada conversa: alimenta o app e a busca do GNOME.
    fn on_connected(self: Arc<Self>, device: &DeviceHandle) {
        device.send(Packet::new(types::SMS_REQUEST_CONVERSATIONS, json!({})));
    }

    fn on_disconnected(self: Arc<Self>, device: &DeviceHandle) {
        if let Ok(mut threads) = self.threads.lock() {
            threads.remove(&device.id);
        }
    }

    fn on_packet(self: Arc<Self>, device: &DeviceHandle, packet: Packet) {
        if packet.is(types::SMS_ATTACHMENT_FILE) {
            let unique = packet.body_str("filename").unwrap_or_default().to_owned();
            device.resolve(&format!("sms.attachment:{unique}"), packet);
            return;
        }
        let messages = packet.body.get("messages").and_then(Value::as_array).cloned().unwrap_or_default();
        let threads = self.merge(&device.id, &messages);
        device.set_status("conversations", self.summarize_conversations(&device.id));
        device.resolve("sms.messages", packet);
        device.notice("sms.updated", json!({ "threadIds": threads }));
    }

    fn invoke(self: Arc<Self>, device: DeviceHandle, action: &str, args: Value) -> ActionResult {
        let action = action.to_owned();
        Box::pin(async move {
            match action.as_str() {
                "conversations" => Ok(self.request_conversations(&device).await),
                "conversation" => self.request_conversation(&device, &args).await,
                "attachment" => Self::request_attachment(&device, &args).await,
                _ => send_message(&device, &args),
            }
        })
    }
}
