# Estado e pendências do bot

Checkpoint de referência: **v0.169**, conforme o APK gerado em 29/11/2026. Os itens abaixo refletem o comportamento relatado pelo usuário; ainda precisam de validação em jogo após cada correção.

## Funcionando segundo o usuário

- Combate estável na maior parte do tempo.
- AVANÇAR e Zona Fantasma são reconhecidos e prosseguidos.
- CONTINUAR após a luta, roleta, LUTAR/REPETIR e Home são reconhecidos e prosseguidos.
- Minigame da barra funciona; o minigame da seta funciona.
- A bolinha é reconhecida e o bot tenta executá-la.
- A troca para a equipe 2 após a equipe 1 morrer funciona e retorna à tela de equipamentos.
- Equipamentos da equipe 1 estão corretos.

## Pendências para investigar

- **Combo:** código alterado na v0.161 para descartar apenas o arrasto cancelado pelo Android e continuar o ciclo, sem repetir aquele gesto. Validar em jogo se isso elimina as paradas totais e medir o intervalo real entre arrastos, que parece maior que o configurado.
- **Equipe 2:** removida a Armadura LexCorp duplicada; o Caçador agora recebe o Capacete Divino e a armadura fica no Batman. Validar em jogo se os três itens de cada personagem permanecem equipados.
- **Troca de personagem no lobby:** a v0.163 reaproveita a captura do lobby já confirmado e tenta abrir o próximo personagem antes de uma nova leitura integral; a leitura da transição ocorre em quadros novos, com o fluxo antigo como fallback. A pausa entre tentativas caiu para 500 ms. Validar em jogo se reduz a demora sem tocar no cartão errado.
- **Rolagem de equipamentos:** o trecho em cada direção aumentou de 25 s para 30 s antes de inverter; a resolução máxima do OCR nas metades da lista subiu de 720 para 960 px. Validar se a janela maior e a leitura mais nítida encontram todos os equipamentos disponíveis.
- **Minigames:** a espera fixa de classificação após o toque no poder caiu de 700 ms para 350 ms; OCR continua acontecendo em paralelo e pode interromper antes se reconhecer o aviso. Todos os quatro executores agora compartilham um limite total de 2,5 s, incluindo identificação da forma e pós-toque do ping pong. Validar no jogo.
- **Temporizador do especial:** contagem exibida ou medida ainda falha.
- **Ping pong:** reconhecido, mas não executa como esperado.
- **Número da luta:** antes de LUTAR/REPETIR, tenta atualizar por até 500 ms sem impedir o toque; a leitura continua por até 4 s em paralelo e pode atualizar o contador após iniciar. A grade visual do algarismo aumentou 30%, e o resultado pronto é consumido antes de reiniciar a leitura. Validar em jogo, inclusive lutas 10–13.
