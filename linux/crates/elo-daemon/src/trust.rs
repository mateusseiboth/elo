use std::collections::BTreeMap;
use std::sync::RwLock;

use elo_link::{CertificateDer, TrustStore};
use serde::{Deserialize, Serialize};

use crate::config::config_dir;

/// Aparelho pareado, como fica gravado em `~/.config/elo/trusted.json`.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TrustedDevice {
    pub name: String,
    pub device_type: String,
    /// Certificado DER em hexadecimal.
    pub certificate: String,
}

#[derive(Default)]
pub struct TrustedDevices {
    devices: RwLock<BTreeMap<String, TrustedDevice>>,
}

impl TrustedDevices {
    pub fn load() -> TrustedDevices {
        let stored = std::fs::read_to_string(config_dir().join("trusted.json"))
            .ok()
            .and_then(|text| serde_json::from_str(&text).ok())
            .unwrap_or_default();
        TrustedDevices { devices: RwLock::new(stored) }
    }

    pub fn list(&self) -> Vec<(String, TrustedDevice)> {
        self.read().iter().map(|(id, device)| (id.clone(), device.clone())).collect()
    }

    pub fn is_trusted(&self, device_id: &str) -> bool {
        self.read().contains_key(device_id)
    }

    pub fn save_device(&self, device_id: &str, device: TrustedDevice) {
        self.write().insert(device_id.to_owned(), device);
        self.persist();
    }

    pub fn remove_device(&self, device_id: &str) {
        self.write().remove(device_id);
        self.persist();
    }

    fn persist(&self) {
        let text = serde_json::to_vec_pretty(&*self.read()).expect("mapa simples sempre serializa");
        let path = config_dir().join("trusted.json");
        if let Err(error) = std::fs::create_dir_all(config_dir()).and_then(|()| std::fs::write(&path, text)) {
            tracing::error!("não consegui gravar {}: {error}", path.display());
        }
    }

    fn read(&self) -> std::sync::RwLockReadGuard<'_, BTreeMap<String, TrustedDevice>> {
        self.devices.read().unwrap_or_else(std::sync::PoisonError::into_inner)
    }

    fn write(&self) -> std::sync::RwLockWriteGuard<'_, BTreeMap<String, TrustedDevice>> {
        self.devices.write().unwrap_or_else(std::sync::PoisonError::into_inner)
    }
}

impl TrustStore for TrustedDevices {
    fn find_certificate(&self, device_id: &str) -> Option<CertificateDer<'static>> {
        let hex_der = self.read().get(device_id)?.certificate.clone();
        hex::decode(hex_der).ok().map(CertificateDer::from)
    }
}
