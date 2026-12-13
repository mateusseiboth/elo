# CapivaConnect: instruções do projeto

Integração Android ↔ Linux no estilo Continuity da Apple, sobre o protocolo KDE Connect v8.

## Estrutura

- `protocol/`: contrato. `README.md` descreve a base KDE Connect e as extensões `kdeconnect.elo.*`;
  `fixtures/` tem os pacotes de exemplo e o vetor do código de pareamento. Mudou pacote, mude aqui primeiro.
- `linux/`: workspace Rust.
  - `elo-protocol`: pacote, identidade, pareamento (sem IO).
  - `elo-link`: certificado, TLS (rustls), descoberta UDP, handshake, payload.
  - `elo-daemon`: `elod`, plugins e API D-Bus `br.com.capivapp.connect.Daemon`.
  - `elo-gtk`: app GTK4/libadwaita que fala com o daemon pelo D-Bus.
- `android/`: Kotlin + Jetpack Compose. `:protocol` (JVM puro, espelho do `elo-protocol`) e `:app`.

## Regras deste projeto

- **Sem TDD aqui**: o dono dispensou testes novos ("não precisa de testes, segue sem"). Os testes
  que já existem em `linux/crates/elo-protocol/tests` continuam e precisam passar.
- **Build em série e com prioridade baixa**: a máquina compila o LineageOS ao mesmo tempo. Todo
  build passa pelo mesmo lock:
  `flock <raiz do repo>/.build.lock nice -n 19 <cargo ... | ./gradlew ...>`.
- Plugins são **Strategy**: um mapa tipo de pacote → handler. Nada de `if`/`else` em cadeia por tipo.
- Nomes: verbo/prefixo em inglês (`send`, `upload`, `find`, `is`, `has`, `on`), substantivo do domínio pode
  ficar em português.
- Texto de tela do Android: inglês em `res/values` (padrão) e português em `values-pt-rBR`/`values-pt`; toda string nova entra nos três arquivos. Idioma do app: padrão do sistema, com seletor em Configurações (`core/AppLocale.kt`, `res/xml/locales_config.xml`). Texto de tela curto, sem travessão, dizendo o que aconteceu e o que fazer.
- Não instale nada no celular nem rode `adb install` sem o dono pedir.
- Portão de saída: Linux `cargo fmt --check`, `cargo clippy --all-targets` (pedantic, sem avisos),
  `cargo test`; Android `./gradlew :app:assembleDebug :protocol:build :app:lint` sem erros.
- O dono quer o app **bonito**: visual é requisito, não acabamento. Linux usa `elo-gtk/src/style.css`
  sobre as cores do libadwaita; Android usa Material You.

## Descobertas que poupam tempo

- Rust: `linux/rust-toolchain.toml` fixa 1.100.1 (gtk-rs 0.11 exige ≥ 1.92); o `stable` padrão da
  máquina fica em 1.90 por causa do Mosaic. zbus 6: sem API bloqueante (`zbus::block_on`),
  `zvariant::Value` virou `zbus::Variant`, builders só falham no `build()`.
- Android: `JAVA_HOME=/usr/lib/jvm/java-17-temurin-jdk` (o diretório do JDK 21 está vazio).
- `gstreamer-rs` usa glib 0.21 e o gtk4 usa 0.22: o `paintable` do `gtk4paintablesink` atravessa por
  ponteiro (`elo-gtk/src/mirror.rs`).
- Testar sem celular: dois `elod` na mesma máquina, o segundo em `dbus-run-session` com
  `XDG_CONFIG_HOME` próprio e `deviceType: "phone"` no `config.json`. Para ver a interface sem mexer na
  área de trabalho: `gtk4-broadwayd :N --port 80N` + `GDK_BACKEND=broadway` + `google-chrome --headless
  --screenshot`, um `broadwayd` novo por captura (reaproveitar mostra quadro velho).
- Testar SMS e chamada sem celular: AVD `android-36` (Play Store) com `-gpu host` e `DISPLAY` de um
  Xvfb (SwiftShader e ANGLE dão segfault aqui; sem display o GL não sobe). Rodar tudo num
  `unshare -rn` com interface dummy (IPv4 e IPv6, senão o modem do emulador não resolve `::1`), adb
  com `ADB_VENDOR_KEYS=~/.android/adbkey`, `elod` de teste com `extraAddresses: ["127.0.0.2"]` e
  `nft` fazendo DNAT de `127.0.0.2:1716/udp` para a porta do `adb emu redir add udp:<porta>:1716`.
  SMS e chamada: `adb emu sms send` / `adb emu gsm call`. O roteiro do vídeo está em
  `android/store/declaracoes.md`.
- `elo-gtk` fora da sessão: nunca exporte `GTK_THEME` (nem vazio), o libadwaita perde o estilo e os
  diálogos ficam sem fundo. Os ícones do app estão em `~/.local/share`: inclua no `XDG_DATA_DIRS`.
- Nunca `pkill -f` com texto que apareça na própria linha de comando do shell: ele mata o shell.
  E nunca `pkill -x elod` durante testes: derruba também o serviço real do dono. Encerre só os de
  teste pelo executável (`readlink /proc/<pid>/exe` terminando em `target/debug/elod`).
- O GNOME 51 só carrega provedores de busca de diretórios de sistema; por isso a busca do CapivaConnect é
  registrada pela extensão. Para testar a extensão sem mexer na sessão: `gnome-shell --headless
  --virtual-monitor 1280x800` em `dbus-run-session`, com `GSETTINGS_BACKEND=keyfile`,
  `XDG_CONFIG_HOME`/`XDG_DATA_HOME` próprios e `XDG_RUNTIME_DIR` curto (socket ≤ 108 bytes).
