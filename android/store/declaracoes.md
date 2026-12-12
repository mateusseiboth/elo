# Declarações da Play Console (Conteúdo do app)

Textos prontos para os formulários. Quem envia é o desenvolvedor: confira antes de enviar.

## Política de privacidade

https://capivapp.com.br/privacidade/

## Anúncios

O app não tem anúncios.

## Acesso ao app

Todas as funções ficam disponíveis sem login. Para testar, instale o CapivaConnect no Linux
(https://github.com/mateusseiboth/elo) ou o KDE Connect num computador na mesma rede e pareie.

## Público-alvo

18 anos ou mais. O app não é direcionado a crianças.

## Segurança dos dados

- **Coleta:** nenhum dado é enviado ao desenvolvedor nem a terceiros. Não há servidor.
- **Transferência:** os dados vão só para o computador do próprio usuário, pareado por ele, com
  criptografia em trânsito (TLS) e confirmação por código. A orientação da Play trata transferência
  iniciada pelo usuário para outro aparelho dele de forma específica: confira no formulário se ela se
  enquadra como "não coletado".
- **Criptografia em trânsito:** sim (TLS).
- **Exclusão:** o usuário apaga tudo desinstalando o app; não há dados em servidor.

## SMS e registro de chamadas

- **Função principal:** espelhar no computador as mensagens e chamadas do celular (ler e responder
  SMS, ver quem liga, atender, recusar, discar pelo computador).
- **Exceção da política:** "Sincronização ou transferência de SMS ou chamadas entre dispositivos"
  (computador pareado), a mesma do KDE Connect.
- **Permissões:** `READ_SMS`, `SEND_SMS`, `READ_CALL_LOG`, `READ_PHONE_STATE`,
  `ANSWER_PHONE_CALLS`, `CALL_PHONE`, `READ_CONTACTS`.
- **Rejeição da 0.2.1 (dez/2026):** "Missing user prompt for permissions access" e "Unable to verify
  core functionality". O pedido só aparecia com um PC pareado, então o revisor não viu nem o diálogo
  nem a função. Na 0.2.2 a tela de primeiro uso (`WelcomeScreen`) pede SMS, chamadas e avisos logo
  ao abrir o app, sempre com a explicação antes do diálogo do sistema.
- **Vídeo:** https://github.com/mateusseiboth/elo/releases/download/v0.2.1/capivaconnect-sms-chamadas.mp4
  Mostra, sem cortes: a tela de primeiro uso, os diálogos do sistema, o pareamento, uma SMS chegando e
  respondida no computador, e uma chamada atendida pelo computador. Mudou o fluxo, grave de novo.

Campo "Instruções para revisão" (limite de 500 caracteres, em inglês, que é o que a revisão lê).
O texto da 0.2.1 dizia que cada permissão só era pedida ao ligar a função, e foi isso que a revisão
não conseguiu ver:

```text
The first screen asks for each permission: tap Permitir next to Mensagens (SMS) or Chamadas (calls), then Continuar, and Android's dialogs appear. To verify: install CapivaConnect for Linux (github.com/mateusseiboth/elo) on a PC on the same Wi-Fi, tap the PC in the app, Parear, accept on the PC. SMS received show on the PC (Mensagens) and replies typed there are sent by the phone. Calls show on the PC with Atender/Recusar. No server: data only goes to the paired PC. See the video.
```

Campo "Instruções do vídeo": o link do vídeo acima. Na 0.2.1 ele ficou vazio.

Como o vídeo foi gravado: AVD `android-36` (Play Store) num namespace de rede próprio (`unshare -rn`)
com um `elod` de teste, `elo-gtk` num Xvfb (sem `GTK_THEME` no ambiente, senão o libadwaita perde o
estilo) e SMS e chamada simulados pelo console do emulador (`adb emu sms send`, `adb emu gsm call`).
O emulador só sobe com `-gpu host` apontando para o Xvfb; SwiftShader e ANGLE caem nesta máquina.

## Serviço de acessibilidade

- **Não é ferramenta de acessibilidade** (`isAccessibilityTool = false`).
- **Uso:** durante o espelhamento iniciado pelo usuário, permitir que ele toque e digite no celular a
  partir do mouse e do teclado do computador. O serviço não lê o conteúdo da tela nem coleta dados.
- **Divulgação:** o diálogo "Controle da tela pelo PC" (`permission_screen_control`) diz o que o
  serviço acessa e para quê, com botão Aceitar, antes de abrir a tela de ativação. Mudou o texto, grave
  o vídeo de novo.
- **Declarado:** uso "Funcionalidade do app", sem dados sensíveis.
- **Vídeo:** https://github.com/mateusseiboth/elo/releases/download/v0.2.1/capivaconnect-acessibilidade.mp4

## Serviços em primeiro plano

| Tipo | Por quê |
| --- | --- |
| `connectedDevice` | Manter a conexão com o computador pareado: receber arquivos, notificações e comandos enquanto o app não está aberto. |
| `camera` | Enviar a imagem da câmera ao computador enquanto o usuário usa o celular como webcam. Para quando ele desliga. |
| `mediaProjection` | Enviar a imagem da tela ao computador enquanto o usuário espelha a tela. Para quando ele encerra. |

Tarefas declaradas e vídeos (release v0.2.1 no GitHub):

- câmera, "Stream da câmera em segundo plano": `capivaconnect-webcam.mp4`
- dispositivo conectado, "Transferência contínua de dados para um dispositivo externo": `capivaconnect-dispositivo-conectado.mp4`
- projeção de mídia, "Streaming e projeção de mídia e conteúdo": `capivaconnect-espelhamento.mp4`

## Intent para tela cheia

Funcionalidade principal "Outro": o app usa só em Encontrar celular e no pedido da câmera.

## Fotos e vídeos

`READ_MEDIA_IMAGES`/`READ_MEDIA_VIDEO`: o computador navega na galeria inteira e é avisado de foto
nova; o seletor do sistema não lista tudo nem observa novidades.

## Gravar os vídeos

`adb shell screenrecord` no celular, ações do PC pelo `busctl ... Invoke` do `elod`. Antes: tela
destravada (a tela de bloqueio sai preta e mostra nome e telefone), notificações limpas, e nada da tela
inicial (o papel de parede é pessoal): comece dentro do app ou da Calculadora.

## Acesso às notificações

Usado para mostrar no computador as notificações do celular e ler o que está tocando nos apps de
mídia. Pedido com explicação, só quando o usuário liga essas funções.
