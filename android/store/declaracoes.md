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
  (computador pareado), a mesma do KDE Connect. Declarado assim na 0.2.1.
- **Permissões:** `READ_SMS`, `SEND_SMS`, `RECEIVE_SMS`, `READ_CALL_LOG`, `READ_PHONE_STATE`,
  `ANSWER_PHONE_CALLS`, `CALL_PHONE`, `READ_CONTACTS`.
- **Vídeo de demonstração:** mostrar uma SMS chegando e sendo respondida no computador, e uma
  chamada atendida pelo computador.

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
