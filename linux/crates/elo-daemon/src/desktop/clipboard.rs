//! Acesso à área de transferência da sessão, com duas estratégias:
//!
//! - **Extensão do GNOME Shell** (`br.com.capivapp.connect.Clipboard`): o GNOME não expõe `data-control` no
//!   Wayland, então só uma extensão consegue observar mudanças em segundo plano. Ela também lê e
//!   grava imagem e arquivos copiados.
//! - **wl-clipboard**: `wl-paste --watch` em compositores com `data-control` (KDE, wlroots). Lá a
//!   observação é só de texto; imagem e arquivo vão quando o usuário manda na hora.

use std::process::Stdio;
use std::sync::Arc;

use base64::Engine;
use futures_util::StreamExt;
use tokio::io::{AsyncBufReadExt, AsyncWriteExt};
use tokio::sync::mpsc;
use zbus::proxy;

use crate::plugins::{BoxFuture, run_program};

#[proxy(
    interface = "br.com.capivapp.connect.Clipboard",
    default_service = "br.com.capivapp.connect.Clipboard",
    default_path = "/br/com/capivapp/connect/Clipboard"
)]
trait ShellClipboard {
    fn get_text(&self) -> zbus::Result<String>;
    fn set_text(&self, text: &str) -> zbus::Result<()>;
    fn get_mime_types(&self) -> zbus::Result<Vec<String>>;
    fn get_content(&self, mime: &str) -> zbus::Result<Vec<u8>>;
    fn set_content(&self, mime: &str, data: &[u8]) -> zbus::Result<()>;
    #[zbus(signal)]
    fn changed(&self, text: String) -> zbus::Result<()>;
    #[zbus(signal)]
    fn content_changed(&self, types: Vec<String>) -> zbus::Result<()>;
}

/// O que mudou na área de transferência da sessão.
pub enum ClipboardEvent {
    Text(String),
    /// Imagem ou arquivos copiados: os tipos MIME disponíveis.
    Content(Vec<String>),
}

trait ClipboardBackend: Send + Sync {
    fn read(&self) -> BoxFuture<Option<String>>;
    fn write(&self, text: String) -> BoxFuture<()>;
    fn read_mime_types(&self) -> BoxFuture<Vec<String>>;
    fn read_content(&self, mime: String) -> BoxFuture<Option<Vec<u8>>>;
    fn write_content(&self, mime: String, data: Vec<u8>) -> BoxFuture<()>;
    fn watch(self: Arc<Self>, changes: mpsc::UnboundedSender<ClipboardEvent>);
}

struct ShellExtensionBackend {
    proxy: ShellClipboardProxy<'static>,
}

impl ClipboardBackend for ShellExtensionBackend {
    fn read(&self) -> BoxFuture<Option<String>> {
        let proxy = self.proxy.clone();
        Box::pin(async move { proxy.get_text().await.ok() })
    }

    fn write(&self, text: String) -> BoxFuture<()> {
        let proxy = self.proxy.clone();
        Box::pin(async move {
            if let Err(error) = proxy.set_text(&text).await {
                tracing::warn!("extensão não gravou a área de transferência: {error}");
            }
        })
    }

    fn read_mime_types(&self) -> BoxFuture<Vec<String>> {
        let proxy = self.proxy.clone();
        Box::pin(async move { proxy.get_mime_types().await.unwrap_or_default() })
    }

    fn read_content(&self, mime: String) -> BoxFuture<Option<Vec<u8>>> {
        let proxy = self.proxy.clone();
        Box::pin(async move { proxy.get_content(&mime).await.ok().filter(|data| !data.is_empty()) })
    }

    fn write_content(&self, mime: String, data: Vec<u8>) -> BoxFuture<()> {
        let proxy = self.proxy.clone();
        Box::pin(async move {
            if let Err(error) = proxy.set_content(&mime, &data).await {
                tracing::warn!("extensão não gravou {mime}: {error}");
            }
        })
    }

    fn watch(self: Arc<Self>, changes: mpsc::UnboundedSender<ClipboardEvent>) {
        let texts = self.clone();
        let text_changes = changes.clone();
        tokio::spawn(async move {
            let Ok(mut stream) = texts.proxy.receive_changed().await else {
                return;
            };
            while let Some(signal) = stream.next().await {
                let Ok(args) = signal.args() else {
                    continue;
                };
                if text_changes.send(ClipboardEvent::Text(args.text)).is_err() {
                    return;
                }
            }
        });
        tokio::spawn(async move {
            let Ok(mut stream) = self.proxy.receive_content_changed().await else {
                return;
            };
            while let Some(signal) = stream.next().await {
                let Ok(args) = signal.args() else {
                    continue;
                };
                if changes.send(ClipboardEvent::Content(args.types)).is_err() {
                    return;
                }
            }
        });
    }
}

struct WlClipboardBackend;

async fn read_raw(program: &str, args: &[&str]) -> Option<Vec<u8>> {
    let output = tokio::process::Command::new(program).args(args).output().await.ok()?;
    output.status.success().then_some(output.stdout).filter(|data| !data.is_empty())
}

async fn write_with_stdin(args: &[&str], data: &[u8]) {
    let child = tokio::process::Command::new("wl-copy").args(args).stdin(Stdio::piped()).spawn();
    let Ok(mut child) = child else {
        tracing::warn!("wl-copy não está instalado");
        return;
    };
    if let Some(mut stdin) = child.stdin.take() {
        let _ = stdin.write_all(data).await;
    }
    let _ = child.wait().await;
}

impl ClipboardBackend for WlClipboardBackend {
    fn read(&self) -> BoxFuture<Option<String>> {
        Box::pin(async { run_program("wl-paste", &["--no-newline", "--type", "text"]).await.ok() })
    }

    fn write(&self, text: String) -> BoxFuture<()> {
        Box::pin(async move { write_with_stdin(&[], text.as_bytes()).await })
    }

    fn read_mime_types(&self) -> BoxFuture<Vec<String>> {
        Box::pin(async {
            let listed = run_program("wl-paste", &["--list-types"]).await.unwrap_or_default();
            listed.lines().map(str::to_owned).collect()
        })
    }

    fn read_content(&self, mime: String) -> BoxFuture<Option<Vec<u8>>> {
        Box::pin(async move { read_raw("wl-paste", &["--no-newline", "--type", &mime]).await })
    }

    fn write_content(&self, mime: String, data: Vec<u8>) -> BoxFuture<()> {
        Box::pin(async move { write_with_stdin(&["--type", &mime], &data).await })
    }

    /// Cada mudança chega numa linha em base64, para o texto poder ter quebras de linha.
    fn watch(self: Arc<Self>, changes: mpsc::UnboundedSender<ClipboardEvent>) {
        tokio::spawn(async move {
            let child = tokio::process::Command::new("wl-paste")
                .args(["--no-newline", "--type", "text", "--watch", "sh", "-c", "base64 -w0; echo"])
                .stdout(Stdio::piped())
                .stderr(Stdio::null())
                .kill_on_drop(true)
                .spawn();
            let Some(stdout) = child.ok().and_then(|mut child| child.stdout.take()) else {
                tracing::warn!("sem como observar a área de transferência: instale a extensão do CapivaConnect no GNOME");
                return;
            };
            let mut lines = tokio::io::BufReader::new(stdout).lines();
            while let Ok(Some(line)) = lines.next_line().await {
                let decoded = base64::engine::general_purpose::STANDARD.decode(line.trim()).unwrap_or_default();
                if changes.send(ClipboardEvent::Text(String::from_utf8_lossy(&decoded).into_owned())).is_err() {
                    return;
                }
            }
            tracing::warn!("wl-paste --watch parou: no GNOME, instale a extensão do CapivaConnect");
        });
    }
}

/// A estratégia escolhida para esta sessão.
#[derive(Clone)]
pub struct ClipboardAccess {
    backend: Arc<dyn ClipboardBackend>,
}

impl ClipboardAccess {
    /// Extensão do GNOME se estiver ativa; senão wl-clipboard.
    pub async fn detect(bus: &zbus::Connection) -> ClipboardAccess {
        let proxy = ShellClipboardProxy::new(bus).await.ok();
        let has_extension = match &proxy {
            Some(proxy) => proxy.get_text().await.is_ok(),
            None => false,
        };
        let backend: Arc<dyn ClipboardBackend> = match (has_extension, proxy) {
            (true, Some(proxy)) => {
                tracing::info!("área de transferência: extensão do GNOME Shell");
                Arc::new(ShellExtensionBackend { proxy })
            }
            _ => {
                tracing::info!("área de transferência: wl-clipboard");
                Arc::new(WlClipboardBackend)
            }
        };
        ClipboardAccess { backend }
    }

    pub async fn read(&self) -> Option<String> {
        self.backend.read().await
    }

    pub async fn write(&self, text: String) {
        self.backend.write(text).await;
    }

    pub async fn read_mime_types(&self) -> Vec<String> {
        self.backend.read_mime_types().await
    }

    pub async fn read_content(&self, mime: &str) -> Option<Vec<u8>> {
        self.backend.read_content(mime.to_owned()).await
    }

    pub async fn write_content(&self, mime: &str, data: Vec<u8>) {
        self.backend.write_content(mime.to_owned(), data).await;
    }

    pub fn watch(&self) -> mpsc::UnboundedReceiver<ClipboardEvent> {
        let (sender, receiver) = mpsc::unbounded_channel();
        self.backend.clone().watch(sender);
        receiver
    }
}
