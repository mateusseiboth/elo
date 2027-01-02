# CapivaConnect para Android

App Android do CapivaConnect: integração celular ↔ computador no estilo Continuity, sobre o protocolo
KDE Connect v8 (contrato em [`../protocol/README.md`](../protocol/README.md)). Conversa com o
`elod` do CapivaConnect e também com o KDE Connect oficial e o GSConnect.

- applicationId `br.com.capivapp.connect`, minSdk 29, targetSdk 36, compileSdk 37 (as bibliotecas
  AndroidX atuais exigem compilar contra a 37).
- Kotlin 2.5, Jetpack Compose (Material 3), Gradle 9.9.3, AGP 9.5.3.
- Módulos:
  - `:protocol`: Kotlin/JVM puro, espelho do crate `elo-protocol` (`Packet`, `Identity`,
    `Announcement`, `PairState`/`PairMessage`/`PairOutcome`/`applyPairMessage`,
    `verificationKey`, `PacketTypes`).
  - `:app`: o aplicativo.

## Como compilar

O JDK 21 de `/usr/lib/jvm/java-21-openjdk` está vazio nesta máquina (só tem `man`); o build usa
o Temurin 17, que o Gradle 9 e o AGP 9 aceitam.

```sh
cd elo/android
export JAVA_HOME=/usr/lib/jvm/java-17-temurin-jdk
flock ../.build.lock nice -n 19 ./gradlew --no-daemon :protocol:build :app:assembleDebug
flock ../.build.lock nice -n 19 ./gradlew --no-daemon :app:lint
```

APK de depuração: `app/build/outputs/apk/debug/app-debug.apk`.
`local.properties` aponta para `~/Android/Sdk` e não vai para o git.

## Arquitetura

```
app/src/main/kotlin/app/elo/android/
  CapivaConnect.kt                 raiz das dependências (criada no Application)
  core/                  identidade local, certificado, aparelhos pareados, notificações, Downloads
  link/                  TLS, descoberta UDP e mDNS, servidor TCP, handshake, DeviceLink, payload
  device/                Device, DeviceRegistry (StateFlow dos aparelhos), pareamento
  plugin/                Plugin + PacketHandler (Strategy), PluginFactory, PluginHost e os plugins
  stream/                encoder H.264 (Annex-B) e a ponte para payload de tamanho -1
  service/               EloService (primeiro plano, connectedDevice) e BootReceiver
  ui/                    Compose: tema, navegação, telas e componentes
```

- **Identidade**: `deviceId` é um UUID sem hífens, guardado em preferências privadas.
- **Certificado**: EC P-256 autoassinado, `CN=<deviceId>, O=KDE, OU=KDE Connect`, validade de
  1 ano antes a 10 anos depois. A chave fica em PKCS#8 em `filesDir` (o AndroidKeyStore não
  serve para o `KeyManager` do TLS montado à mão).
- **Rede**: UDP 1716 (broadcast com `MulticastLock`, também unicast para o último endereço dos
  pareados), mDNS `_kdeconnect._udp`, TCP na primeira porta livre entre 1716 e 1764.
- **Handshake**: quem recebe o UDP abre o TCP, manda a identidade em texto puro e é o servidor
  TLS; quem aceitou é o cliente. Depois do TLS (1.2, como o kdeconnect-android) os dois trocam a
  identidade completa em até 1 s; `deviceId` e `protocolVersion` precisam bater, e o CN do
  certificado tem que ser o `deviceId`. Pareados só passam com o certificado guardado (pinagem).
- **Payload**: quem envia escuta entre 1739 e 1764 e é servidor TLS; quem recebe conecta como
  cliente, com o certificado pareado. `payloadSize: -1` é fluxo contínuo (câmera, tela).
- **Plugins**: cada plugin declara um mapa `tipo de pacote → PacketHandler` e os tipos que envia.
  O `PluginHost` junta os ligados num único mapa e nas capacidades da identidade. Só pareados
  recebem pacotes, e só dos tipos que o outro lado anunciou.
- **Reconexão**: anúncio a cada mudança de rede, a cada 60 s enquanto houver pareado fora de
  alcance e no botão de procurar. Keepalive TCP derruba conexão morta em cerca de 60 s.

## Funções

| Função | O que faz | Pacotes |
| --- | --- | --- |
| Pareamento | Pedir, aceitar, recusar, desparear. Diálogo e notificação com o código de 8 dígitos (o mesmo nos dois lados). Expira em 30 s. | `kdeconnect.pair` |
| Ping | Envia pelo menu do aparelho e mostra o recebido como notificação. | `ping` |
| Bateria | Envia a do celular (ao conectar e a cada mudança, aviso abaixo de 15%) e mostra a do PC. | `battery` |
| Área de transferência | Recebe em segundo plano; envia pelo botão, pelo bloco das Configurações Rápidas ou com o app aberto. `clipboard.connect` na conexão. | `clipboard`, `clipboard.connect` |
| Compartilhar | Recebe arquivos em `Downloads/Elo` (MediaStore) com progresso; link abre pela notificação; texto vai para a área de transferência. "Enviar para o PC" no menu de compartilhamento, vários arquivos com `share.request.update`. | `share.request`, `share.request.update` |
| Notificações no PC | `NotificationListenerService` envia as notificações com ícone (payload PNG, hash MD5), ações, conversa e resposta via `RemoteInput`; dispensar no PC fecha no celular. A ação tocada no PC vem pela posição (`actionIndex`) e abre a tela dela quando o Android deixa (app visível; veja o protocolo). | `notification`, `.request`, `.action`, `.reply` |
| Notificações do PC | Mostra as do PC com ícone, ações (mandadas com a posição, `actionIndex`), resposta e dispensa sincronizada. | os mesmos, no outro sentido |
| Controle de mídia | Players do PC: tela com capa grande (cor do cartão tirada da capa), progresso, busca e volume; notificação de mídia com sessão (tela de bloqueio e fones). | `mpris`, `mpris.request` |
| Mídia do celular | Expõe as MediaSessions do celular ao PC, com capa como payload JPEG. Usa o acesso às notificações. | `mpris`, `mpris.request` |
| Chamadas | `ringing`, `talking`, `missedCall` e `isCancel`, com nome e foto do contato; `request_mute` silencia o toque; extensão `elo.telephony.action` atende, recusa e desliga pelo `TelecomManager`. | `telephony`, `telephony.request_mute`, `elo.telephony.action` |
| Mensagens | SMS versão 2: lista de conversas, conversa com `rangeStartTimestamp`/`numberToRequest`, envio (multiparte, escolha de chip), anexos de MMS (miniatura base64 e arquivo como payload), mensagens novas enviadas sozinhas. | `sms.*` |
| Fotos no PC | Serve álbuns, itens (paginação por `before`), miniaturas e arquivos pelo MediaStore; `changed` quando entra foto nova; `thumbnail` com `missing: true` quando não há miniatura. | `elo.gallery.*` |
| Galeria do PC | Grade com cabeçalhos por data, abertura animada da foto e baixar para `Downloads/Elo`. | `elo.gallery.*` |
| Encontrar | O PC faz o celular tocar no volume máximo até tocar em Parar (tela cheia); o botão Tocar faz o PC tocar. | `findmyphone.request` |
| Controle remoto | Tela "Controle remoto": touchpad em tela cheia com resposta tátil (um dedo move, toque clica, dois dedos rolam, toque com dois dedos é o botão direito e com três o do meio, toque longo segura o botão para arrastar), botões do mouse, teclado remoto que envia cada letra na hora com Ctrl, Alt, Shift e Super valendo para a próxima tecla, e uma folha de sensibilidade (velocidade e aceleração do ponteiro, velocidade e sentido da rolagem). Quando o PC responde `keyboardstate` com `false` (o PC com LineageOS antes de a pessoa permitir este celular), a tela mostra um aviso. | `mousepad.request`, `mousepad.keyboardstate` |
| Tela do PC | Ação rápida "Ver a tela", só para o PC que anuncia receber `elo.screen.request` (LineageOS para PCs). O PC pergunta à pessoa (ou lembra do celular); a imagem chega em H.264 por payload `-1` e é decodificada direto num `SurfaceView`. Toque direto (toque clica, toque longo é o botão direito, arrastar arrasta, dois dedos rolam) ou touchpad por cima, teclado remoto e Voltar, Início e Recentes. Esperando, recusado, bloqueado, ocupado e parado aparecem na tela com Tentar de novo. Sair da tela encerra. | `elo.screen.request`, `elo.screen`, `elo.screen.input` |
| Ponto de acesso para o PC | O nome, a senha e a segurança do ponto de acesso deste celular, digitados uma vez nas Configurações (um app não consegue ligar o ponto de acesso nem ler esses dados). Quando o PC sem internet pede, responde na hora se o ponto de acesso está ligado; senão avisa com uma notificação que abre as configurações do ponto de acesso e manda o nome e a senha quando ele liga (aviso do sistema) ou em "Está ligado". Avisa o PC quando o ponto de acesso desliga. | `elo.hotspot.request`, `elo.hotspot` |
| Comandos | Lista os comandos do PC, executa e mostra a saída. | `runcommand*` |
| Volume do PC | Volume, mudo e saída padrão de cada saída de som. | `systemvolume*` |
| Sinal da operadora | Envia o sinal e o tipo de rede de cada chip. | `connectivity_report` |
| Webcam | O PC pede, o celular mostra uma notificação; tocando, a câmera transmite H.264 Annex-B por payload `-1` num serviço do tipo câmera (continua com a tela apagada). | `elo.camera`, `elo.camera.request` |
| Espelhar tela | O PC pede, o usuário consente (MediaProjection), a tela vai em H.264 por payload `-1`. Toques, gestos, voltar/início/recentes, texto e teclas pelo serviço de acessibilidade. | `elo.screen*` |

Cada função pode ser desligada em Configurações; mudar a lista reconecta para atualizar as
capacidades.

## Permissões

Pedidas só quando a função é usada, com uma explicação curta antes:

| Permissão | Função |
| --- | --- |
| Notificações (Android 13+) | Pedidos de pareamento, arquivos, notificações do PC |
| Acesso às notificações (Configurações) | Notificações no PC e mídia do celular |
| SMS e contatos | Mensagens |
| Telefone, registro de chamadas, contatos, atender chamadas | Chamadas |
| Fotos e vídeos | Fotos no PC |
| Câmera | Webcam |
| Acessibilidade (Configurações) | Controlar a tela espelhada pelo PC |
| Telefone | Sinal da operadora |

Rede, multicast, serviço em primeiro plano e início com o sistema são permissões normais.

## Visual

Material 3 com cor dinâmica (Android 12+) e tema escuro; sem cor dinâmica, paleta própria
azul-petróleo. Tela inicial com o aparelho pareado em destaque (estado, bateria, o que está
tocando e ações rápidas), lista de aparelhos por perto com botão Parear, transições de
navegação, ícones arredondados, ícone adaptativo (dois elos) e splash screen.

## Pendente ou parcial

- **Envio de MMS**: o pedido de SMS com vários destinatários vira um SMS para cada um, e anexos
  no envio são ignorados. Montar o PDU de MMS em grupo exige uma biblioteca (o KDE usa
  `android-smsmms`). Ler MMS (texto, anexos, miniaturas) funciona.
- **Protocolo 7**: aparelhos com protocolo menor que 8 são ignorados.
- **Webcam**: começa só depois do toque na notificação (o Android não libera a câmera para app
  em segundo plano). Não há pré-visualização na tela do celular; os quadros saem na orientação
  do sensor (o PC gira se precisar).
- **Espelhar tela**: o tamanho é fixado no início; girar o celular não redimensiona o fluxo.
  Teclas `up`/`down` dependem do Android 13+, `enter` do Android 11+. O consentimento do Android
  é pedido a cada sessão.
- **Ações que abrem uma tela, tocadas no PC**: o Android 14+ só deixa um app da Play Store abrir
  uma tela com o app visível ou logo depois de sair dele. Com o celular apagado, bloqueado ou com
  outro app na frente, a ação fica barrada (BAL). Ações sem tela (marcar como lida, arquivar,
  responder) funcionam sempre.
- **Atender e desligar**: usam `TelecomManager.acceptRingingCall`/`endCall` (obsoletos, ainda
  funcionam com `ANSWER_PHONE_CALLS`); em alguns fabricantes podem não ter efeito.
- **Sem testes automatizados** (dispensados pelo dono). O `verificationKey` do módulo
  `:protocol` foi conferido à mão contra `protocol/fixtures/pairing-verification-vector.json`.
- Nada foi testado em aparelho real nem contra o `elod`/KDE Connect ainda.

## Avisos do lint que ficaram

- `OldTargetApi`: targetSdk 36 de propósito (a 37 traz a permissão `ACCESS_LOCAL_NETWORK`, que
  exigiria outro fluxo de permissão).
- `TrustAllX509TrustManager`: aponta para dentro do jar do BouncyCastle, não para código do
  CapivaConnect. O nosso `TrustManager` aceita qualquer certificado só antes do pareamento (TOFU, como o
  protocolo manda) e faz pinagem depois.

## Idiomas

O app vem em inglês (`res/values`, padrão), português do Brasil (`res/values-pt-rBR`; `values-pt` é cópia para os demais
falantes de português) e russo (`res/values-ru`, de abdurrohmanc1k-usm). Por padrão segue o idioma do sistema. Em
Configurações > Idioma o usuário escolhe Padrão do sistema, English, Português ou Русский. No Android 13+ a escolha usa o `LocaleManager` (a mesma lista de Configurações do Android >
Idioma do app, declarada em `res/xml/locales_config.xml`); antes disso `core/AppLocale.kt` guarda a escolha e aplica em
`attachBaseContext` de cada Activity, Service e do Application. String nova entra nos quatro `strings.xml`.
