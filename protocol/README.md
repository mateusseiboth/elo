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

Na galeria, `kdeconnect.elo.gallery.thumbnail` **sem payload** e com `missing: true` quer dizer que não
há miniatura para o item (vídeo sem prévia, arquivo ilegível): o pedido não fica pendurado.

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
