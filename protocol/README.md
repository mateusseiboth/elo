# Protocolo do CapivaConnect

O CapivaConnect fala o **protocolo KDE Connect versão 8**. Qualquer app CapivaConnect conversa com o KDE Connect
oficial, o GSConnect e o Valent, e o contrário também vale. Tudo o que o KDE Connect não cobre
entra como **extensão**, em pacotes `kdeconnect.elo.*`: o nome segue o padrão
`^kdeconnect(\.[a-z_]+)+$` da especificação, e implementações que não conhecem esses tipos
simplesmente os ignoram.

Especificação oficial da base: <https://invent.kde.org/network/kdeconnect-meta/-/blob/master/protocol.md>.
As fixtures em [`fixtures/`](fixtures) são lidas pelos testes do Linux **e** do Android: mudar
um pacote é mudar o JSON aqui, e os dois lados quebram juntos.

## Base (KDE Connect v8): o que a especificação não deixa explícito

Conferido no código do `kdeconnect-kde` e do `kdeconnect-android`.

| Item | Valor |
| --- | --- |
| Enquadramento | JSON compacto terminado em `\n`. `id` é sempre preenchido (com o horário em ms) e nunca lido. |
| Descoberta | UDP 1716, broadcast do pacote de identidade com `deviceId`, `deviceName`, `protocolVersion` e `tcpPort`. Também mDNS `_kdeconnect._udp` (TXT `id`, `protocol`). |
| Porta TCP | A primeira livre entre 1716 e 1764. |
| Handshake | Quem recebe o UDP abre o TCP e manda, em texto puro, `kdeconnect.identity` com `targetDeviceId` e `targetProtocolVersion`. **Quem abriu o TCP é o servidor TLS**; quem aceitou é o cliente. |
| Identidade segura | Depois do TLS, os dois lados mandam a identidade completa. `deviceId` e `protocolVersion` diferentes dos de antes = conexão abortada. Prazo: 1 s. Tamanho máximo antes do TLS: 8192 bytes. |
| Certificado | Autoassinado, EC P-256 (o Android antigo usa RSA 2048: aceitar os dois). Subject `CN=<deviceId>, O=KDE, OU=KDE Connect`. Validade de 1 ano antes a 10 anos depois. |
| Confiança | Antes do pareamento, qualquer certificado (TOFU). Depois, só o certificado guardado. |
| Pareamento | `kdeconnect.pair {pair: true, timestamp}` com o horário em segundos; descarta se a diferença passar de 30 min. Resposta `pair: true` aceita, `pair: false` recusa ou desfaz. Expira em 30 s. |
| Código de verificação | `SHA-256(maior ‖ menor ‖ timestamp)`, onde `maior`/`menor` são as chaves públicas em SPKI DER comparadas byte a byte sem sinal, e o timestamp vai em decimal ASCII. Os 8 primeiros dígitos hex, maiúsculos. Vetor: [`pairing-verification-vector.json`](fixtures/pairing-verification-vector.json). |
| Payload | O pacote traz `payloadSize` e `payloadTransferInfo.port`. Quem envia escuta entre 1739 e 1764 e é o **servidor TLS**; quem recebe conecta como cliente, com o certificado já pareado. `payloadSize: -1` = fluxo sem tamanho definido (usado pelas extensões de vídeo). |
| Pacote máximo | 32 MiB por linha. |

### Touchpad e teclado (`kdeconnect.mousepad.*`, base)

O celular controla o computador com o plugin padrão do KDE Connect, sem extensão. O que os nossos
lados fazem com ele:

| Campo de `kdeconnect.mousepad.request` | Efeito |
| --- | --- |
| `dx`, `dy` | Move o ponteiro (pixels, já com a velocidade e a aceleração do celular aplicadas). |
| `dx`, `dy`, `scroll: true` | Rola. O conteúdo segue os dedos: `dy` positivo (dedos para baixo) rola para cima. "Inverter a rolagem" no celular troca o sinal antes de mandar. |
| `singleclick`, `doubleclick`, `middleclick`, `rightclick` | Clica. O celular manda `singleclick` a cada toque (dois toques rápidos viram duplo clique no computador), `rightclick` no toque com dois dedos e `middleclick` com três. |
| `singlehold`, `singlerelease` | Segura e solta o botão esquerdo (toque longo e arrastar). |
| `key` | Texto, caractere por caractere. |
| `specialKey` | 1 Backspace, 2 Tab, 3 Linefeed, 4 a 7 setas (esquerda, cima, direita, baixo), 8 Page Up, 9 Page Down, 10 Home, 11 End, 12 Enter, 13 Delete, 14 Esc, 15 SysRq, 16 Scroll Lock, 17 a 20 Ctrl, Alt, Shift e Super sozinhos, 21 a 32 F1 a F12. |
| `ctrl`, `alt`, `shift`, `super` | Seguram o modificador em volta de `key` ou `specialKey` (Ctrl+C). |
| `sendAck` | Quem recebe devolve `kdeconnect.mousepad.echo` com o mesmo corpo e `isAck: true`. |

`kdeconnect.mousepad.keyboardstate {state, reason?}` vai do computador para o celular: `true` quando a
entrada é aceita. O `elod` manda `true` ao conectar. O LineageOS para PCs manda `false` até a pessoa
ligar "Controle remoto" para aquele celular nas configurações do CapivaConnect (desligado por padrão,
por celular) e manda de novo quando a chave muda. Com `false` vai `reason` (extensão, ignorada por quem
não conhece): `not_allowed` (chave desligada) ou `locked` (o PC está bloqueado ou com outro usuário na
frente). O PC manda de novo sempre que o estado muda, inclusive quando chega entrada com o PC
bloqueado e quando ele é desbloqueado. O celular mostra o aviso do motivo enquanto for `false`. Sem o
pacote (KDE Connect), o celular não mostra nada.

### Notificações (`kdeconnect.notification.*`, base)

Nos dois sentidos (celular para PC e PC para celular), com o corpo da base: `actions` é a lista de
títulos das ações sem campo de texto, na ordem em que o dono da notificação as guarda.

`kdeconnect.notification.action {key, action, actionIndex?}`: `action` é o título, como na base.
`actionIndex` (extensão, ignorada por quem não conhece) é a posição da ação na lista `actions` que
chegou. Quem recebe pega a ação nessa posição se o título confere (a notificação pode ter mudado no
caminho) e, senão ou sem `actionIndex` (KDE Connect, versões antigas), a primeira com aquele título.
Assim duas ações com o mesmo título não se confundem. O `elod` ainda manda só o título.

Quem recebe dispara o PendingIntent da ação como se a pessoa tivesse tocado ali, pedindo ao Android
para abrir a tela da ação mesmo sem janela própria (`MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS`;
`ALLOWED` no Android 14 e 15). No LineageOS para PCs a tela abre (o app do sistema tem
`START_ACTIVITIES_FROM_BACKGROUND`). No celular, o Android só deixa um app da Play Store abrir
tela com o app visível ou logo depois de sair dele: com a tela apagada, bloqueada ou outro app na
frente, a ação que abre uma tela continua barrada. Ações que não abrem tela (marcar como lida,
arquivar, responder) funcionam sempre.

No LineageOS para PCs, tocar numa notificação do celular fecha a notificação no PC e deixa a do
celular como está: o app dela está no celular. Nenhum pacote vai ao celular.

## Extensões `kdeconnect.elo.*`

O prefixo `elo` vem do primeiro nome do projeto. Ele fica assim de propósito: é formato de rede,
ninguém vê, e trocar quebraria a conversa entre versões.

Toda extensão entra em `incomingCapabilities`/`outgoingCapabilities`. O lado que não anuncia
a capacidade não recebe o pacote.

### Galeria: `kdeconnect.elo.gallery.*`

Navegar nas fotos e vídeos do outro aparelho, com miniaturas, sem montar o sistema de arquivos.

| Tipo | Sentido | Corpo |
| --- | --- | --- |
| `kdeconnect.elo.gallery.request` | quem navega → quem tem as fotos | `{requestAlbums: true}` ou `{requestItems: true, album?, before?, limit}` ou `{requestThumbnail: <itemId>, size}` ou `{requestFile: <itemId>}` |
| `kdeconnect.elo.gallery.albums` | resposta | `{albums: [{id, name, count, coverItemId}]}` |
| `kdeconnect.elo.gallery.items` | resposta | `{album?, items: [Item], hasMore}` |
| `kdeconnect.elo.gallery.thumbnail` | resposta com payload JPEG | `{itemId, size}` |
| `kdeconnect.elo.gallery.file` | resposta com payload | `{itemId, filename, mime}` |
| `kdeconnect.elo.gallery.changed` | aviso espontâneo | `{itemIds: [...]}`: itens novos (a foto que acabou de ser tirada) |

`Item`: `{id, filename, mime, takenAt (ms), size, width, height, durationMs?}`. A paginação é por
`before` (o `takenAt` do último item recebido), nunca por deslocamento: a galeria muda enquanto
alguém navega.

### Handoff: `kdeconnect.elo.handoff`

"Continuar no outro aparelho". O pacote **anuncia**, não abre: o receptor mostra a sugestão e só
abre quando o usuário tocar.

`{kind: "url" | "text", url?, text?, title, app}`. Um pacote com `{clear: true}` retira a sugestão.

### Câmera como webcam: `kdeconnect.elo.camera.*`

| Tipo | Corpo |
| --- | --- |
| `kdeconnect.elo.camera.request` | `{start: true, facing: "back" \| "front", width, height, fps}` ou `{stop: true}` |
| `kdeconnect.elo.camera` | `{streaming: true, codec: "h264", width, height, fps}` com `payloadSize: -1`; `{streaming: false}` ao parar |

O fluxo é H.264 Annex-B, pelo mesmo canal TLS de payload. No Linux vira um nó de câmera do
PipeWire, que navegadores e apps de vídeo enxergam sem módulo de kernel.

### Espelhamento e controle da tela: `kdeconnect.elo.screen.*`

| Tipo | Corpo |
| --- | --- |
| `kdeconnect.elo.screen.request` | `{start: true, maxSize, bitrate}` ou `{stop: true}` |
| `kdeconnect.elo.screen` | `{streaming: true, codec: "h264", width, height}` com `payloadSize: -1` |
| `kdeconnect.elo.screen.input` | `{action: "down" \| "move" \| "up", x, y}` (0 a 1, relativo à tela) ou `{action: "back" \| "home" \| "recents"}` ou `{text}` ou `{action: "key", key: "backspace" \| "enter" \| "tab" \| "escape" \| "left" \| "right" \| "up" \| "down"}` |

### A tela do PC no celular (`kdeconnect.elo.screen.*` no sentido inverso)

Estado: **implementado** no LineageOS para PCs (CapivaConnect, `plugin/screen`) e no app Android 0.3.0
(`plugin/screenview`, tela "Ver a tela"). O GNOME ainda não mostra a própria tela. Segunda etapa do
controle remoto: ver a tela do LineageOS para PCs no celular e controlar com toques. Reaproveita a extensão de tela acima com
os papéis trocados: quem **vê** manda `screen.request` e `screen.input`, quem **mostra** manda
`screen`. Como as capacidades são por tipo, os dois papéis convivem nos dois lados; nada muda para
quem já espelha o celular no PC.

Acréscimos, todos opcionais e ignorados por quem não conhece:

| Tipo | Campo novo | Uso |
| --- | --- | --- |
| `screen.request` | `fps` (padrão 30) | Taxa máxima pedida. |
| `screen.request` | `{sync: true}` | Pede um quadro chave (depois de perder quadros). |
| `screen` | `{streaming: false, reason}` | `denied` (a pessoa recusou no PC), `locked` (tela bloqueada), `busy` (outro celular está vendo), `not_allowed` (controle remoto deste celular desligado), `stopped`. |
| `screen` | `displayId` | Qual tela do PC está sendo mostrada. Mudou de tamanho ou de tela: um `screen` novo com um payload novo. |
| `screen.input` | `{action: "scroll", x, y, dx, dy}` | Rolagem no ponto. |
| `screen.input` | `{action: "rightclick", x, y}` | Botão direito no ponto (toque longo no celular). |

**No PC (CapivaConnect, LineageOS para PCs):**

1. Só para celular pareado **com o controle remoto ligado** (a mesma chave da etapa 1). Senão,
   `screen {streaming: false, reason: "not_allowed"}`.
2. **Consentimento a cada sessão**: o pedido abre um diálogo do CapivaConnect ("<celular> quer ver
   esta tela", Permitir, Não permitir e **Lembrar deste celular**). Sem resposta em 1 minuto, Voltar ou
   toque fora = `denied`. Celular lembrado não pergunta; a chave "Mostrar a tela sem perguntar" nas
   configurações desfaz. Depois do sim, o próprio app cria a MediaProjection
   (`IMediaProjectionManager.createProjection`, MANAGE_MEDIA_PROJECTION da assinatura da plataforma),
   então vêm de graça o chip de compartilhamento da barra de status, o indicador de privacidade e o
   "Parar" do sistema. Ninguém no PC para aceitar = não há sessão.
3. Captura: `VirtualDisplay` (espelho automático) da MediaProjection da tela principal, num serviço
   em primeiro plano do tipo `mediaProjection`. Tamanho pelo `maxSize` (lado maior, lados múltiplos
   de 8). Espelhar a tela em foco (a do cursor) em vez da principal fica para depois.
4. Encoder: `MediaCodec` `video/avc` pelo nome `c2.pc.avc.encoder` (VA-API do próprio sistema), com
   `c2.android.avc.encoder` de reserva. Sem quadros B (`KEY_MAX_B_FRAMES 0`), `KEY_LOW_LATENCY`,
   `KEY_PRIORITY 0`, quadro chave a cada 2 s, `KEY_REPEAT_PREVIOUS_FRAME_AFTER` 100 ms (tela parada
   gasta quase nada e quem entra no meio recebe imagem), VBR no `bitrate` pedido. SPS e PPS antes de
   cada quadro chave e um AUD (`00 00 00 01 09 F0`) depois de cada quadro, Annex-B: quem separa pelos
   códigos de início fecha o quadro assim que ele chega, sem esperar o próximo.
5. Transporte: o payload `payloadSize: -1` de sempre, um socket TLS **separado** do link de pacotes
   (o PC é o servidor TLS em 1739 a 1764, o celular conecta com o certificado pareado). Fila medida em
   tempo (150 ms): cheia, descarta o que não é quadro chave e pede um quadro chave ao encoder
   (`PARAMETER_KEY_REQUEST_SYNC_FRAME`). TCP basta numa rede local; RTP/UDP só se a medição mostrar
   atraso que a fila não resolve.
6. Entrada: `screen.input` usa o mouse e o teclado virtuais da etapa 1. `x, y` (0 a 1) viram pixels
   da tela mostrada; o ponteiro vai até lá com movimentos relativos corrigidos pela posição do cursor
   (`InputManager.getCursorPosition(displayId)`, porque o mouse sem tela associada não sabe a sua): move,
   espera o cursor parar, aprende a escala da velocidade do ponteiro e corrige, até 5 vezes (o cursor
   real aparece e anda). `down`/`move`/`up` apertam, arrastam (com a escala aprendida) e soltam o botão
   esquerdo, com o ponto de soltar corrigido. `back`/`home`/`recents` viram as teclas do Android
   (`KEYCODE_BACK`, `KEYCODE_HOME`, `KEYCODE_RECENT_APPS`); `text` e `key` passam pelo teclado virtual.
7. Fim da sessão: o celular manda `stop`, desconecta, o PC bloqueia ou troca de usuário (conferido a
   cada segundo), o controle remoto daquele celular é desligado, ou a pessoa toca em Parar no chip do
   sistema ou na notificação "<celular> está vendo esta tela". O PC responde
   `screen {streaming: false, reason}`.

**No celular:** ação rápida "Ver a tela", que só aparece quando o PC anuncia que recebe
`screen.request`. `SurfaceView` decodificada por `MediaCodec` `video/avc` (`KEY_LOW_LATENCY` quando o
decoder tem `FEATURE_LowLatency`), unidades NAL separadas pelos códigos de início, SPS e PPS com
`BUFFER_FLAG_CODEC_CONFIG`, as fatias de um quadro juntas num buffer (o quadro fecha no AUD ou na
primeira fatia do seguinte), cada quadro mostrado assim que sai (sem relógio de apresentação). Dois
modos: **toque direto** (toque clica no ponto, toque longo é o botão direito, arrastar arrasta, dois
dedos rolam) e **touchpad** (a etapa 1 por cima da imagem). O teclado da etapa 1 vale nos dois, com
Voltar, Início e Recentes embaixo. Sair da tela (ou o app ir para o fundo) manda `stop`; voltar pede
de novo. Pinça para ampliar só no celular ainda não existe.

**Latência e banda (rede local, Wi-Fi 5):** captura e codificação 10 a 20 ms, rede 5 a 30 ms,
decodificação 5 a 15 ms, exibição até 16 ms: alvo de 50 a 80 ms do PC até a tela do celular.
Padrões: `maxSize` 1600, 30 fps, 6 Mbit/s (1920 px a 60 fps pede uns 12 Mbit/s). Tela de desktop é
quase toda parada, então a média real fica bem abaixo do teto.

**Linux de graça:** o `elo-gtk` já é um visualizador desta extensão (`mirror.rs`), então o GNOME
também poderia ver a tela do LineageOS para PCs.

Na galeria, `kdeconnect.elo.gallery.thumbnail` **sem payload** e com `missing: true` quer dizer que não
há miniatura para o item (vídeo sem prévia, arquivo ilegível): o pedido não fica pendurado.

### Ponto de acesso instantâneo: `kdeconnect.elo.hotspot.*`

O PC sem internet entra no ponto de acesso do celular. Implementado no LineageOS para PCs
(CapivaConnect, `plugin/hotspot`) e no app Android 0.4.0 (`plugin/hotspot`).

| Tipo | Sentido | Corpo |
| --- | --- | --- |
| `kdeconnect.elo.hotspot.request` | PC → celular | `{start: true}` (quero o ponto de acesso) ou `{stop: true}` (não preciso mais) |
| `kdeconnect.elo.hotspot` | celular → PC | `{state: "ready", ssid, password, security: "wpa2" \| "wpa3" \| "open"}`, `{state: "waiting"}` (a pessoa foi avisada para ligar; `ready` vem quando ligar), `{state: "unavailable", reason: "not_set_up"}` (nome e senha não digitados no app) ou `{state: "off"}` (o ponto de acesso desligou: o PC sai da rede) |

**Por que o celular não liga o ponto de acesso sozinho:** um app da Play não consegue. O
`TetheringManager.startTethering` exige TETHER_PRIVILEGED; até o Android 15 um app com "Alterar
configurações do sistema" passava quando a operadora não exige verificação, mas pela API de sistema
(oculta), e a partir do Android 16 só o dono do aparelho ou apps da operadora. O nome e a senha do
ponto de acesso também não são legíveis (`getSoftApConfiguration` pede NETWORK_SETTINGS). O
`LocalOnlyHotspot` qualquer app abre e entrega o nome e a senha, mas é uma rede **só local, sem
internet**: não serve para o PC navegar.

**No celular:** a pessoa digita uma vez, nas Configurações do app, o nome, a senha e a segurança do
ponto de acesso. Com o pedido: sem nome e senha, `unavailable` e uma notificação que abre as
Configurações; ponto de acesso ligado, `ready` na hora; desligado, `waiting` e uma notificação que abre
as configurações do ponto de acesso (`android.settings.TETHER_SETTINGS`, ou as de rede), com "Está
ligado". O aviso do sistema `android.net.wifi.WIFI_AP_STATE_CHANGED` (protegido, com
ACCESS_WIFI_STATE desde o 12L; só o modo 1, de ponto de acesso, conta; o `LocalOnlyHotspot` de outro
app não) manda `ready` a quem espera quando liga e `off` aos PCs quando desliga.

**No PC:** chave por celular nas configurações, desligada por padrão. Sem rede validada por 15 s,
oferece "Sem internet. Conectar por <celular>?" com a bateria e o sinal do celular (os últimos vistos).
O celular ao alcance é perguntado; o nome e a senha ficam guardados no registro do pareamento, então
um celular fora de alcance (sem rede em comum, o caso comum de um PC sem internet) entra com os da
última vez, depois que a pessoa liga o ponto de acesso. A rede entra como medida, e é esquecida em
Desconectar, quando o Wi-Fi sai dela, com `off` ou quando a chave desliga.

### Área de transferência com arquivos e imagens: `kdeconnect.elo.clipboard.file`

Complementa o `kdeconnect.clipboard` da base, que só leva texto. Copiou uma imagem ou um arquivo
num aparelho, ele chega na área de transferência do outro: colar no WhatsApp anexa a foto, colar no
Nautilus cola o arquivo.

`{filename, mime}` com payload. Quem recebe guarda o arquivo numa pasta própria e põe na área de
transferência: no Linux, imagem como imagem e outros arquivos como arquivo copiado (`x-special/gnome-copied-files`);
no Android, um `content://` do app, que os apps que aceitam colar imagem anexam.

Limite de 50 MB: acima disso, use o compartilhamento normal.

### Chamadas: `kdeconnect.elo.telephony.action`

Complementa o `kdeconnect.telephony` da base: `{action: "answer" | "reject" | "hangup"}`, ou
`{action: "call", number}` para o celular discar (o "Ligar" da busca do GNOME e das mensagens).
