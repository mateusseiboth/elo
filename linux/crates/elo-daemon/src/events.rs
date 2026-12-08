use serde_json::Value;

/// O que o daemon avisa para fora (D-Bus e quem mais escutar).
#[derive(Debug, Clone)]
pub enum DaemonEvent {
    DevicesChanged,
    DeviceChanged {
        device_id: String,
    },
    PairRequested {
        device_id: String,
        name: String,
        code: String,
    },
    /// Aviso de plugin: `kind` tipo `sms.updated`, `share.received`, `gallery.changed`.
    Notice {
        device_id: String,
        kind: String,
        data: Value,
    },
}
