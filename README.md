<p align="center"><img src="linux/dist/br.com.capivapp.connect.png" width="128" alt=""></p>

# CapivaConnect

Celular Android e computador Linux funcionando como um só, no estilo da integração entre iPhone e
Mac: a música do celular aparece no controle de mídia do GNOME, o que você copia num lado cola no
outro, as fotos do celular abrem no computador, as notificações e os SMS chegam na mesa, e a
câmera do celular vira webcam.

O CapivaConnect fala o protocolo do **KDE Connect** (versão 8), com extensões próprias para o que o KDE
Connect não tem. Por isso também conversa com o KDE Connect oficial, o GSConnect e o Valent.

| Escuro | Claro | Galeria do celular |
|---|---|---|
| ![](docs/screenshots/device-dark.png) | ![](docs/screenshots/device-light.png) | ![](docs/screenshots/gallery.png) |

## O que faz

| Função | Celular → computador | Computador → celular |
|---|---|---|
| Mídia | Players do celular viram players MPRIS: aparecem no GNOME e respondem às teclas de mídia | Controle dos players do computador, com capa |
| Área de transferência | Texto, imagem e arquivo: copiou, colou do outro lado ("Copiar no computador" no menu de compartilhar) | Igual: imagem copiada vira anexo ao colar no WhatsApp |
| Compartilhar | Arquivos, links e texto pelo menu de compartilhar | Arquivos, links e texto (Nautilus, app, `elo send`) |
| Galeria | Navegar nas fotos do celular com miniaturas; foto nova avisa e abre na hora | O celular navega em `~/Imagens` e `~/Vídeos` |
| Notificações | Espelhadas, com ações, resposta rápida e dispensa sincronizada | Opcional (desligado por padrão) |
| SMS | Conversas, leitura e envio pelo computador | |
| Chamadas | Aviso com atender, recusar e silenciar; a música do computador pausa | "Ligar" pela busca do GNOME ou pela conversa: o celular disca |
| Handoff | Sugestão "continuar no computador" | Sugestão "continuar no celular" |
| Webcam | Câmera do celular como câmera do PipeWire | |
| Tela | Espelhar e controlar o celular com mouse e teclado | |
| Controle remoto (touchpad e teclado) | | Celular controla o computador (GNOME pelo portal; LineageOS para PCs pelo app do sistema) |
| Tela do PC | | Ver a tela do PC no celular e controlar com toque, touchpad e teclado, depois que a pessoa permite no PC (LineageOS para PCs) |
| Ponto de acesso | | O PC sem internet pede, e o celular passa o nome e a senha do ponto de acesso (LineageOS para PCs) |
| Encontrar | Faz o computador tocar | Faz o celular tocar alto |
| GNOME | Celular no topo da tela (bateria, sinal, o que toca, notificações, ações rápidas) e contatos e conversas na busca da Visão Geral | |
| Mais | Bateria, sinal da operadora, contatos | Bateria, volume, bloquear, comandos |

O app Android está na versão 0.4.1 e vem em inglês, português e russo (tradução de abdurrohmanc1k-usm).

## Estrutura

| Pasta | O que é |
|---|---|
| [`protocol/`](protocol) | O contrato entre os dois apps: base KDE Connect e extensões `kdeconnect.elo.*`, com fixtures lidas pelos dois lados |
| [`linux/`](linux) | Rust: `elod` (daemon), `elo-gtk` (app GTK4/libadwaita), `elo` (linha de comando), extensão do GNOME Shell |
| [`android/`](android) | Kotlin + Jetpack Compose (Material You) |

## Instalar

**Linux** (sem root, em `~/.local`):

```sh
cd linux
./install.sh
```

Depois, saia e entre na sessão para ativar a extensão do GNOME que permite a área de
transferência automática. Detalhes em [`linux/README.md`](linux/README.md).

**Android**: veja [`android/README.md`](android/README.md). O APK de depuração sai em
`android/app/build/outputs/apk/debug/app-debug.apk`.

Os dois aparelhos precisam estar na mesma rede (ou use "Adicionar por endereço" para VPN). No
Fedora Workstation as portas 1716 a 1764 já ficam liberadas no firewall.

## Licença

GPL-3.0-or-later.
