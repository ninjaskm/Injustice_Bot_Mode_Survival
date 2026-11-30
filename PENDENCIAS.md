# Estado e pendências do bot

Checkpoint de referência: **v0.185**, conforme o APK gerado em 30/11/2026. Os itens abaixo refletem o comportamento relatado pelo usuário; ainda precisam de validação em jogo após cada correção.

## Funcionando segundo o usuário

- Combate estável na maior parte do tempo.
- AVANÇAR e Zona Fantasma são reconhecidos e prosseguidos.
- CONTINUAR após a luta, roleta, LUTAR/REPETIR e Home são reconhecidos e prosseguidos.
- Minigame da barra funciona; o minigame da seta funciona.
- A bolinha é reconhecida e o bot tenta executá-la.
- A troca para a equipe 2 após a equipe 1 morrer funciona e retorna à tela de equipamentos.
- Equipamentos da equipe 1 estão corretos.

## Pendências para investigar

- **Combo:** configura 8 arrastos individuais, 180 ms cada, ciclo-alvo de 1,8 s e direção direita→esquerda. O intervalo de 250 ms é máximo; runtime reduz para até 231 ms e não espera outro intervalo depois do último gesto. Um gesto cancelado ocupa sua posição e é descartado sem encerrar o combo. Validar em jogo; atraso de despacho do Android ainda pode alongar ciclos reais.
- **Equipe 2:** removida a Armadura LexCorp duplicada; o Caçador agora recebe o Capacete Divino e a armadura fica no Batman. Validar em jogo se os três itens de cada personagem permanecem equipados.
- **Troca de personagem no lobby:** a v0.163 reaproveita a captura do lobby já confirmado e tenta abrir o próximo personagem antes de uma nova leitura integral; a leitura da transição ocorre em quadros novos, com o fluxo antigo como fallback. A pausa entre tentativas caiu para 500 ms. Validar em jogo se reduz a demora sem tocar no cartão errado.
- **Rolagem de equipamentos:** o trecho em cada direção aumentou de 25 s para 30 s antes de inverter; a resolução máxima do OCR nas metades da lista subiu de 720 para 960 px. Validar se a janela maior e a leitura mais nítida encontram todos os equipamentos disponíveis.
- **Minigames:** ao tocar no poder, o combo pausa por 50 ms; a leitura continua em paralelo a cada 15 ms. Minigame confirmado segue para o executor existente; sem confirmação, volta ao combate. Todos os quatro executores compartilham limite total de 2,5 s. Validar no jogo.
- **Minigames encadeados:** segundo tipo reconhecido durante o primeiro executor fica guardado até ser iniciado; o executor atual interrompe no próximo ponto de leitura e o segundo roda antes do combo. Um segundo tipo diferente também pode ser iniciado se o OCR terminar logo após o primeiro executor. Validar em especiais com dois minigames.
- **Pré-inicialização da troca de personagem:** ao confirmar o personagem de um slot, a comparação visual do próximo personagem é aquecida em background com o quadro atual; a busca normal continua sendo responsável pela confirmação e pelo arrasto. Validar se reduz a demora entre slots sem afetar o restante do ciclo.
- **Botão FECHAR:** independe do texto do modal; se não for lido na tela inteira, relê a faixa inferior em maior escala e toca na posição reconhecida por OCR. Validar no jogo.
- **Interface e padrões:** removeu campos obsoletos de lotes/ritmo do combo; agora expõe os parâmetros atuais (8, 180 ms, 250 ms, ciclo-alvo de 1800 ms). Reconhecimento visual virou opção liga/desliga; as preferências antigas do combo/artVeto são limpas. Validar os valores após atualização.
- **Temporizador do especial:** linha própria atualizada em rotina independente a cada 1 s, inclusive durante minigames; reinicia visualmente em 0 a cada 35 s. O reset agora exige duas leituras novas dos slots do jogador, limitados à metade esquerda inferior; OCR de minigame/efeitos do oponente não confirmam consumo. Validar em jogo.
- **Ping pong:** reconhecido, mas não executa como esperado.
- **Número da luta:** ao reconhecer o lobby, salva um recorte do título e analisa recortes de quadros novos em background por até 20 s. Exige cinco votos com margem de três; tenta atualizar por 500 ms sem impedir LUTAR/REPETIR e pode atualizar o contador depois que a luta começa. Validar em jogo, inclusive lutas 10–13; a captura diagnóstica fica em `debug/lobby_numero_roi_*.jpg`.
- **Tela do Coringa:** guardada a captura completa e a referência recortada da face grande. Se uma tela permanecer desconhecida por 3 s, o bot compara a face e, se confirmar, procura um botão de ação pelo OCR. Validar no jogo.
- **Filtro do app ativo:** leitura e gestos do ciclo principal e do vigia ficam habilitados apenas quando a janela de aplicativo focada/ativa é `com.wb.goog.injustice`; o serviço agora recupera as janelas interativas. Validar ao alternar entre o jogo e outros apps.
