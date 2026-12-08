use std::collections::BTreeSet;
use std::net::IpAddr;
use std::path::PathBuf;

use serde::{Deserialize, Serialize};

/// `~/.config/elo/config.json`. Campos ausentes usam o padrão.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Config {
    pub device_id: String,
    pub device_name: String,
    /// Plugins desligados pelo usuário (pela `key` do plugin).
    pub disabled_plugins: BTreeSet<String>,
    /// Endereços que recebem o anúncio mesmo fora da rede local (VPN, outra sub-rede).
    pub extra_addresses: Vec<IpAddr>,
    /// Força o tipo anunciado (`phone`, `tablet`, `tv`...). Sem ele, detecta pela bateria.
    pub device_type: Option<String>,
}

impl Default for Config {
    fn default() -> Config {
        Config {
            device_id: elo_protocol::generate_device_id(),
            device_name: elo_protocol::sanitize_device_name(&gethostname::gethostname().to_string_lossy()),
            disabled_plugins: BTreeSet::from(["sendnotifications".to_owned()]),
            extra_addresses: Vec::new(),
            device_type: None,
        }
    }
}

impl Config {
    pub fn load_or_create() -> anyhow::Result<Config> {
        let path = config_dir().join("config.json");
        let stored = std::fs::read_to_string(&path).ok().and_then(|text| serde_json::from_str::<Config>(&text).ok());
        let config = stored.filter(|config| elo_protocol::is_valid_device_id(&config.device_id)).unwrap_or_default();
        config.save()?;
        Ok(config)
    }

    pub fn save(&self) -> anyhow::Result<()> {
        std::fs::create_dir_all(config_dir())?;
        std::fs::write(config_dir().join("config.json"), serde_json::to_vec_pretty(self)?)?;
        Ok(())
    }

    pub fn is_plugin_enabled(&self, key: &str) -> bool {
        !self.disabled_plugins.contains(key)
    }
}

pub fn config_dir() -> PathBuf {
    dirs::config_dir().unwrap_or_else(|| PathBuf::from(".config")).join("elo")
}

pub fn cache_dir(kind: &str) -> PathBuf {
    let dir = dirs::cache_dir().unwrap_or_else(std::env::temp_dir).join("elo").join(kind);
    let _ = std::fs::create_dir_all(&dir);
    dir
}

pub fn downloads_dir() -> PathBuf {
    dirs::download_dir().or_else(dirs::home_dir).unwrap_or_else(std::env::temp_dir)
}

pub fn pictures_dir() -> PathBuf {
    dirs::picture_dir().or_else(dirs::home_dir).unwrap_or_else(std::env::temp_dir)
}
