use std::collections::HashMap;
use std::sync::Mutex;

use elo_protocol::Packet;
use tokio::sync::oneshot;

/// Pedidos esperando resposta, por aparelho e chave (`gallery.items`, `gallery.thumbnail:123`...).
type Waiters = HashMap<(String, String), Vec<oneshot::Sender<Packet>>>;

#[derive(Default)]
pub struct PendingReplies {
    waiting: Mutex<Waiters>,
}

impl PendingReplies {
    pub fn register(&self, device_id: &str, key: &str) -> oneshot::Receiver<Packet> {
        let (sender, receiver) = oneshot::channel();
        let mut waiting = self.waiting.lock().unwrap_or_else(std::sync::PoisonError::into_inner);
        waiting.entry((device_id.to_owned(), key.to_owned())).or_default().push(sender);
        receiver
    }

    pub fn resolve(&self, device_id: &str, key: &str, packet: Packet) -> bool {
        let mut waiting = self.waiting.lock().unwrap_or_else(std::sync::PoisonError::into_inner);
        let Some(senders) = waiting.remove(&(device_id.to_owned(), key.to_owned())) else {
            return false;
        };
        let delivered = senders.into_iter().map(|sender| sender.send(packet.clone()).is_ok()).filter(|sent| *sent).count();
        delivered > 0
    }
}
