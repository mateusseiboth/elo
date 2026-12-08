# CapivaConnect no Linux

| Crate | Binário | O que é |
|---|---|---|
| `elo-protocol` | | Pacote, identidade e pareamento do KDE Connect v8 (sem IO) |
| `elo-link` | | Certificado, TLS (rustls), descoberta UDP, handshake e payload |
| `elo-daemon` | `elod` | O serviço: aparelhos, pareamento, plugins e a API D-Bus `br.com.capivapp.connect.Daemon` |
| `elo-gtk` | `elo-gtk` | O app (GTK4 + libadwaita); também a janela de resposta rápida e o espelhamento |
| `elo-cli` | `elo` | Linha de comando, para scripts e para o Nautilus |

`gnome-extension/` tem a extensão do CapivaConnect (`connect@capivapp.com.br`), em três partes:

- `clipboard.js`: o GNOME não deixa programas em segundo plano observarem a área de transferência no
  Wayland; a extensão faz essa ponte pelo D-Bus (`br.com.capivapp.connect.Clipboard`), com texto, imagem e arquivos
  copiados no Nautilus. Sem ela (KDE, Sway, Hyprland), o `elod` usa o `wl-paste --watch`, só texto.
- `indicator.js`: o celular no topo da tela, com bateria, sinal, o que está tocando, notificações e
  ações rápidas.
- `search.js`: contatos ("Ligar para Ana"), conversas de SMS e ações do celular na busca da Visão
  Geral. O GNOME 51 só lê provedores de busca de diretórios de sistema, então a extensão registra o
  dela direto (API interna, protegida: se mudar, só a busca some).

Depois de instalar, saia e entre na sessão uma vez para o GNOME carregar a extensão.

## Compilar

O workspace fixa a toolchain em `rust-toolchain.toml` (1.100.1); o gtk-rs atual pede rustc 1.92
ou mais novo. O padrão da máquina não muda.

Dependências do sistema (Fedora): `gtk4-devel`, `libadwaita-devel`, `gstreamer1-devel`,
`gstreamer1-plugins-base-devel`, e em tempo de execução `gstreamer1-plugins-bad-free` (pipewiresink,
gtk4paintablesink), `gstreamer1-plugin-libav` ou `openh264` (H.264), `wl-clipboard`, `pipewire-utils`.

```sh
cargo build --release
./install.sh --no-build   # ou só ./install.sh, que compila antes
```

O `install.sh` coloca os binários em `~/.local/bin`, o atalho e o ícone em `~/.local/share`, o
serviço em `~/.config/systemd/user/elod.service` (já habilitado), o script "Enviar para o celular"
do Nautilus e a extensão do GNOME Shell.

## Uso

- **App**: "CapivaConnect" no menu de aplicativos. `elo-gtk --device <id> --open gallery|messages` abre direto.
- **Nautilus**: botão direito, Scripts, Enviar para o celular.
- **Linha de comando**:

```text
elo devices                 lista os aparelhos
elo send <arquivo>...       envia arquivos
elo url <endereço>          abre um link no aparelho
elo text <texto>            manda texto
elo clipboard               manda o que está copiado
elo ring                    faz o aparelho tocar
elo ping [mensagem]         chama a atenção no aparelho
elo handoff <link>          sugere continuar o link no aparelho
elo invoke <ação> [json]    qualquer ação do daemon (veja ListActions no D-Bus)
```

## Configuração

`~/.config/elo/config.json`:

| Campo | Para quê |
|---|---|
| `deviceName` | Nome anunciado (padrão: nome da máquina) |
| `deviceType` | `desktop`, `laptop`, `phone`, `tablet` ou `tv` (padrão: detecta pela bateria) |
| `disabledPlugins` | Plugins desligados, pela chave (`sendnotifications` vem desligado) |
| `extraAddresses` | IPs que recebem o anúncio mesmo fora da rede local (VPN) |

Outros arquivos na mesma pasta: `trusted.json` (aparelhos pareados e seus certificados),
`certificate.der` e `private_key.der` (modo 0600), `commands.json` (comandos que o celular pode
disparar: `{"id": {"name": "...", "command": "..."}}`) e `remote-desktop.token` (permissão do
portal para o celular controlar mouse e teclado).

Log: `ELO_LOG=debug elod`, ou `journalctl --user -u elod`.

## API D-Bus

`br.com.capivapp.connect.Daemon` em `/br/com/capivapp/connect/Daemon`. Dados estruturados vão em JSON:

| Método | |
|---|---|
| `LocalDevice() → s` | este computador |
| `ListDevices() → s` | aparelhos, com estado do pareamento e o `status` de cada plugin |
| `ListActions() → as` | ações disponíveis (`share.files`, `gallery.items`, `sms.send`...) |
| `RequestPairing(s)`, `AcceptPairing(s)`, `RejectPairing(s)`, `Unpair(s)` | pareamento |
| `Refresh()`, `ConnectAddress(s)` | procurar aparelhos |
| `Invoke(aparelho, ação, json) → json` | chama uma ação de plugin |

Sinais: `DevicesChanged`, `DeviceChanged(id)`, `PairRequested(id, nome, código)`, `Notice(id, tipo, json)`.

## Plugins

Cada plugin declara os tipos de pacote que consome e produz e as ações que expõe; o registro é um
mapa tipo → plugin (Strategy). Estão em `crates/elo-daemon/src/plugins/`: `battery`, `camera`,
`clipboard`, `connectivity`, `contacts`, `findmyphone`, `gallery`, `handoff`, `lock`, `mousepad`,
`mpris_control`, `mpris_remote`, `notifications`, `ping`, `runcommand`, `screen`,
`send_notifications`, `share`, `sms`, `systemvolume`, `telephony`.
