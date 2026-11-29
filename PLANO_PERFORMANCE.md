# Estado técnico e plano de validação

Este arquivo registra o estado atual do código e o que ainda precisa de observação em aparelho. Os valores configurados não são apresentados como garantias universais de velocidade ou acerto.

## Índice

1. [Implementado](#1-implementado)
2. [Valores ativos relevantes](#2-valores-ativos-relevantes)
3. [Validação recomendada](#3-validação-recomendada)
4. [Métricas e arquivos de diagnóstico](#4-métricas-e-arquivos-de-diagnóstico)
5. [Fontes de verdade](#5-fontes-de-verdade)

## 1. Implementado

- **Leitura do combate:** OCR em segundo plano para o texto de evento; OpenCV para formas de minigame, slots de poder, HUD e marcador de ping pong.
- **Ações protegidas:** seta só gera arrasto quando a forma foi localizada; ping pong só toca com marcador confirmado; bolinha/barra precisam de confirmação visual antes de agir.
- **Classificação sem colisão barra/seta:** a forma da barra só pode interromper o combo com OCR recente de toque/barra; texto de seta/arremesso fica fora. Preferências antigas de quatro arrastos são migradas para seis.
- **Poderes/minigame:** `PowerPolicy` decide qual slot pode ser usado. Só um toque aceito na ult arma a leitura inicial do minigame; poderes 1/2 não iniciam essa janela. O combo aguarda até 300 ms pela classificação e cede assim que o evento for reconhecido, enquanto o OCR segue atento por até 2 s após a ult.
- **Combo:** somente arrastos; alterna esquerda/direita com percurso horizontal de 28–36% da captura e gesto de 160 ms (200 ms no reenvio). Consulta os poderes entre cada arrasto e durante as pausas.
- **Identificação de personagem:** modo visual com `CardArt` prioritário e OCR como validação/fallback. A aceitação e o veto são configuráveis.
- **Identificação de equipamento:** `EquipmentArt` é priorizado quando há referência confiável; OCR textual fica como alternativa. Antes do gesto, valida o candidato. Na checagem final, cada slot precisa de duas leituras positivas entre até seis quadros distintos; uma leitura inconclusiva não apaga o progresso, enquanto detectar outro equipamento zera aquele slot.
- **Recuperação de tela:** `Brain` mantém a leitura quando não reconhece uma tela de imediato e tem caminhos de retomada para seleção, resultado, lobby, roleta e detalhe/equipamento.
- **Cliques de navegação:** evita repetir o mesmo rótulo por 1,2 s enquanto relê a tela. A roleta só recebe o segundo arrasto se continuar visualmente reconhecida depois do primeiro. O watchdog e a tela de recompensa não fazem mais toque no centro sem um botão identificado.
- **Criação do time:** o toque em “CRIE SUA EQUIPE” usa o centro OCR da palavra “CRIE”, limitado ao lado esquerdo do botão; se a palavra isolada não vier no OCR, usa um ponto de fallback sobre o “C”. Aguarda o lobby como confirmação. Se o popup de ordenação abrir, reconhece suas opções e o fecha com Voltar do Android antes de tentar de novo.
- **Número da luta:** lê o índice junto ao título “LUTA DE SOBREVIVENTE”; se o painel flutuante encobrir o cabeçalho, esconde-o temporariamente e relê a faixa superior em resolução nativa. O índice no lobby representa a próxima luta, então o contador de lutas concluídas é sincronizado para índice menos um. Isso evita um erro de uma rodada na meta. A leitura do índice não bloqueia o início quando LUTAR/REPETIR ou o anel do botão já foi confirmado. O par de sinais visuais de derrota veta o fallback pelo anel.
- **Lobby versus roleta:** os termos comuns “PARTIDA” e “RECOMPENSAS” não identificam mais a roleta por si sós; um botão LUTAR/REPETIR reconhecido ou o título do lobby fazem prevalecer a tela de luta.
- **Replay de quadros:** existem testes unitários e instrumentados. A rotina de replay não envia gestos ao jogo. Os resultados dependem do dataset efetivamente fornecido.
- **Instalação local:** `bot.ps1 start` compila, instala via ADB e abre o app.

## 2. Valores ativos relevantes

Conferidos no código em 28/11/2026:

| Parâmetro | Valor atual | Local principal |
|---|---:|---|
| Janela de leitura pós-ult | 2.000 ms após o toque aceito | `Brain.markPower()` |
| Espera inicial de classificação após ult | Até 300 ms | `Brain.useReadyPower()` |
| Arrastos por ciclo de combo (padrão) | 6 | `BotConfig.comboSwipes` |
| Duração de cada arrasto de combo | 160 ms (200 ms no reenvio) | `Brain.combo()` |
| Intervalo aproximado entre inícios de arrasto | 260 ms | `Brain.combo()` |
| Pausa monitorada após grupo de seis | 500 ms | `Brain.combo()` |
| Percurso horizontal do combo | 28–36% da largura capturada, alternando a direção | `Brain.combo()` |
| Confirmação de cada artefato equipado | 2 leituras positivas em até 6 quadros; item errado zera o slot | `TeamSwap.confirmEquipmentSlots()` |
| Limiar padrão de aceitação de arte | 50% | `BotConfig.artAccept` |
| Passo base da procura de personagem | 190 ms | `TeamSwap` |
| Passo de procura de equipamento | 240 ms | `TeamSwap` |

A janela pós-ult acelera a leitura do texto e das formas por dois segundos. Ela não ordena um toque ou arrasto por si só: a decisão exige classificação compatível. As preferências do usuário no aparelho podem substituir valores padrão; confira a tela de configuração e o código antes de comparar execuções.

## 3. Validação recomendada

Faça uma execução curta no aparelho usado no dia a dia e observe estes casos:

1. **Ult e minigame:** apenas a ult arma o pré-início; o texto/forma é reconhecido até 300 ms quando rápido, ou durante a janela de 2 s, e o combo cede ao OCR quando o evento aparecer. Poderes 1/2 não devem iniciar minigames.
2. **Seta versus barra:** verificar quadros de seta com texto e sem texto; nenhum deve ser classificado como barra nem desviar o combo de arrastos para toques no círculo.
3. **Seta:** a trajetória acompanha a direção observada. Quando não há seta detectável, não há arrasto de fallback.
4. **Ping pong:** o ponto claro é seguido e o toque só é enviado com marcador confirmado. Compare o resultado do jogo com `debug/pingpong_acertos.txt`.
5. **Equipamentos:** conferir os dois times, especialmente itens visualmente parecidos; comparar `debug/arte_scores.txt` e capturas `equip_*` com o slot final.
6. **Combo:** em dispositivo, verificar se os arrastos longos alternados produzem golpes no jogo; os testes unitários não simulam a entrega dos gestos pela acessibilidade nem a resposta do jogo.
7. **Criação de equipe:** na tela “CRIE SUA EQUIPE”, verificar que o toque acerta a palavra “CRIE”, chega ao lobby e, se “CLASSIFICAR POR” abrir, o bot fecha o popup e se recupera.
8. **Retomada:** iniciar em tela de combate, resultado, roleta ou seleção e observar se o bot identifica o estado e segue o fluxo.
9. **Número da luta:** iniciar no lobby em etapas diferentes e confirmar que o valor lido no título é usado para atualizar o contador; também conferir que a luta inicia quando o botão está reconhecido, mesmo sem o índice.

Não use um resultado de replay de uma única coleção de imagens como prova de acerto em todas as resoluções. A validação final depende do aparelho, idioma, escala de captura e estado real do jogo.

## 4. Métricas e arquivos de diagnóstico

Os diagnósticos são salvos no armazenamento privado do app, normalmente sob `debug/`:

| Arquivo | Uso |
|---|---|
| `perf.txt` | tempos de captura, OCR, heurísticas, gestos e busca de equipamento. |
| `sessao_*.txt` | resumo de lutas, poderes, minigames, telas desconhecidas e pausas. |
| `pingpong_acertos.txt` | previsão e cruzamento observado do marcador; não substitui a confirmação de acerto no jogo. |
| `arte_scores.txt` | pontuações e posições das correspondências visuais. |
| `desconhecida_*`, `equip_*`, `minigame_*` | imagens e dados de investigação de fluxo. |
| `dataset/` | quadros e leituras gravados quando “Coletar quadros do combate” está ativado. |

A coleta pode usar armazenamento e CPU extras. Desative-a quando já tiver capturado exemplos suficientes.

## 5. Fontes de verdade

- [README.md](README.md): instalação, comportamento e índice de navegação do projeto.
- [CONTEXTO.md](CONTEXTO.md): regras estáveis e localização de referências externas.
- `Brain.kt`: fluxo de telas, combate, poderes e janela de minigame.
- `TeamSwap.kt` e `TeamCatalog.kt`: busca/gestos e alvos/equipamentos.
- `BotConfig.kt`: padrões e preferências persistidas.

Se um valor deste documento ficar diferente do código, atualize a documentação após conferir a implementação. Não reintroduza números de planejamentos antigos como se ainda fossem os valores ativos.
