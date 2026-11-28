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
- **Poderes:** `PowerPolicy` decide qual slot pode ser usado. Após o toque, o bot confirma consumo e observa uma janela curta de evento antes de retomar o combo.
- **Identificação de personagem:** modo visual com `CardArt` prioritário e OCR como validação/fallback. A aceitação e o veto são configuráveis.
- **Identificação de equipamento:** `EquipmentArt` é priorizado quando há referência confiável; OCR textual fica como alternativa. Antes do gesto, valida o candidato e, depois, confere os slots.
- **Recuperação de tela:** `Brain` mantém a leitura quando não reconhece uma tela de imediato e tem caminhos de retomada para seleção, resultado, lobby, roleta e detalhe/equipamento.
- **Cliques de navegação:** evita repetir o mesmo rótulo por 1,2 s enquanto relê a tela. A roleta só recebe o segundo arrasto se continuar visualmente reconhecida depois do primeiro. O watchdog e a tela de recompensa não fazem mais toque no centro sem um botão identificado.
- **Criação do time:** o toque em “CRIE SUA EQUIPE” usa o centro OCR da palavra “CRIE”, limitado ao lado esquerdo do botão; se a palavra isolada não vier no OCR, usa um ponto de fallback sobre o “C”. Aguarda o lobby como confirmação. Se o popup de ordenação abrir, reconhece suas opções e o fecha com Voltar do Android antes de tentar de novo.
- **Número da luta:** antes de iniciar LUTAR/REPETIR no lobby, lê o índice junto ao título “LUTA DE SOBREVIVENTE”; se o painel flutuante encobrir o cabeçalho, esconde-o temporariamente e relê a faixa superior em resolução nativa. Sem número confiável, não inicia a partida.
- **Lobby versus roleta:** os termos comuns “PARTIDA” e “RECOMPENSAS” não identificam mais a roleta por si sós; um botão LUTAR/REPETIR reconhecido ou o título do lobby fazem prevalecer a tela de luta.
- **Replay de quadros:** existem testes unitários e instrumentados. A rotina de replay não envia gestos ao jogo. Os resultados dependem do dataset efetivamente fornecido.
- **Instalação local:** `bot.ps1 start` compila, instala via ADB e abre o app.

## 2. Valores ativos relevantes

Conferidos no código em 28/11/2026:

| Parâmetro | Valor atual | Local principal |
|---|---:|---|
| Janela rápida de leitura pós-poder/minigame | 2.000 ms | `Brain.markPower()` |
| Arrastos por ciclo de combo (padrão) | 6 | `BotConfig.comboSwipes` |
| Duração de cada arrasto de combo | 100 ms | `Brain.combo()` |
| Intervalo aproximado entre inícios de arrasto | 200 ms | `Brain.combo()` |
| Pausa monitorada após grupo de seis | 500 ms | `Brain.combo()` |
| Limiar padrão de aceitação de arte | 50% | `BotConfig.artAccept` |
| Passo base da procura de personagem | 190 ms | `TeamSwap` |
| Passo de procura de equipamento | 240 ms | `TeamSwap` |

A janela pós-poder acelera a leitura do texto e das formas por dois segundos. Ela não ordena um toque ou arrasto por si só: a decisão exige classificação compatível. As preferências do usuário no aparelho podem substituir valores padrão; confira a tela de configuração e o código antes de comparar execuções.

## 3. Validação recomendada

Faça uma execução curta no aparelho usado no dia a dia e observe estes casos:

1. **Poder e minigame:** o jogo aceita o especial, o tipo do evento é reconhecido dentro da janela de 2 s e não há combo/arrasto antecipado sobre o minigame.
2. **Seta versus barra:** verificar quadros de seta com texto e sem texto; nenhum deve ser classificado como barra nem parar o combo com toques no círculo.
3. **Seta:** a trajetória acompanha a direção observada. Quando não há seta detectável, não há arrasto de fallback.
4. **Ping pong:** o ponto claro é seguido e o toque só é enviado com marcador confirmado. Compare o resultado do jogo com `debug/pingpong_acertos.txt`.
5. **Equipamentos:** conferir os dois times, especialmente itens visualmente parecidos; comparar `debug/arte_scores.txt` e capturas `equip_*` com o slot final.
6. **Criação de equipe:** na tela “CRIE SUA EQUIPE”, verificar que o toque acerta a palavra “CRIE”, chega ao lobby e, se “CLASSIFICAR POR” abrir, o bot fecha o popup e se recupera.
7. **Retomada:** iniciar em tela de combate, resultado, roleta ou seleção e observar se o bot identifica o estado e segue o fluxo.
8. **Número da luta:** iniciar no lobby em etapas diferentes e confirmar que o valor lido no título é o usado para atualizar o contador e respeitar a meta configurada.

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
