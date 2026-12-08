//! Cliente da API D-Bus `br.com.capivapp.connect.Daemon` do `elod`.

use serde_json::Value;

#[zbus::proxy(
    interface = "br.com.capivapp.connect.Daemon",
    default_service = "br.com.capivapp.connect.Daemon",
    default_path = "/br/com/capivapp/connect/Daemon"
)]
pub trait Daemon {
    fn local_device(&self) -> zbus::Result<String>;
    fn list_devices(&self) -> zbus::Result<String>;
    fn request_pairing(&self, device_id: &str) -> zbus::Result<bool>;
    fn accept_pairing(&self, device_id: &str) -> zbus::Result<bool>;
    fn reject_pairing(&self, device_id: &str) -> zbus::Result<bool>;
    fn unpair(&self, device_id: &str) -> zbus::Result<bool>;
    fn refresh(&self) -> zbus::Result<()>;
    fn connect_address(&self, address: &str) -> zbus::Result<()>;
    fn invoke(&self, device_id: &str, action: &str, args: &str) -> zbus::Result<String>;

    #[zbus(signal)]
    fn devices_changed(&self) -> zbus::Result<()>;
    #[zbus(signal)]
    fn device_changed(&self, device_id: String) -> zbus::Result<()>;
    #[zbus(signal)]
    fn pair_requested(&self, device_id: String, name: String, code: String) -> zbus::Result<()>;
    #[zbus(signal)]
    fn notice(&self, device_id: String, kind: String, data: String) -> zbus::Result<()>;
}

#[derive(Clone)]
pub struct Client {
    pub proxy: DaemonProxy<'static>,
}

impl Client {
    pub async fn connect() -> zbus::Result<Client> {
        let bus = zbus::Connection::session().await?;
        Ok(Client { proxy: DaemonProxy::new(&bus).await? })
    }

    pub async fn devices(&self) -> Vec<Value> {
        let text = self.proxy.list_devices().await.unwrap_or_default();
        serde_json::from_str(&text).unwrap_or_default()
    }

    pub async fn device(&self, device_id: &str) -> Option<Value> {
        self.devices().await.into_iter().find(|device| device["id"] == device_id)
    }

    /// Ação `<plugin>.<ação>` com argumentos e resultado em JSON.
    pub async fn invoke(&self, device_id: &str, action: &str, args: Value) -> Result<Value, String> {
        let text = self.proxy.invoke(device_id, action, &args.to_string()).await.map_err(|error| describe_error(&error))?;
        Ok(serde_json::from_str(&text).unwrap_or(Value::Null))
    }
}

/// Mensagem de erro do daemon sem o prefixo do D-Bus.
pub fn describe_error(error: &zbus::Error) -> String {
    match error {
        zbus::Error::MethodError(_, Some(message), _) => message.clone(),
        other => other.to_string(),
    }
}
