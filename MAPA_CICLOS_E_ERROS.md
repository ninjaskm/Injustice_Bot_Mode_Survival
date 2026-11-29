# Mapa dos ciclos e recuperação de erros

Branch conferida: `codex/refactor-performance`.

## Ciclo principal

```mermaid
flowchart TD
    A[Play] --> B{Pausado?}
    B -- Sim --> B1[Espera 200 ms]
    B1 --> B
    B -- Não --> C{Acessibilidade e captura disponíveis?}
    C -- Não --> C1[Aguarda e tenta de novo]
    C -- Sim --> D[Captura quadro e calcula sinais visuais]
    D --> E{8 s sem gesto?}
    E -- Sim --> F[Watchdog: relê a tela e procura ação segura]
    F --> G{Reconheceu tela ou botão?}
    G -- Não --> D
    G -- Sim --> H[Segue o fluxo reconhecido]
    E -- Não --> I{Passaram 5 s?}
    I -- Sim --> I1[OCR completo obrigatório em modo de sondagem]
    I1 --> J{Combate ou menu?}
    I -- Não --> J
    J -- Combate --> K[Ciclo de combate]
    J -- Menu --> L[Ciclo de navegação]
    K --> D
    L --> D
```

## Combate e minigames

```mermaid
flowchart TD
    A[Watcher lê poderes e formas] --> B[Brain entra no combate]
    B --> C{Há minigame reconhecido após clique aceito na ult?}
    C -- Sim --> D[Classifica o texto e a forma]
    D --> E{Qual tipo?}
    E -- Ping pong --> E1[Acompanha a agulha e toca no cruzamento]
    E -- Seta --> E2[Arrasta ao longo da seta]
    E -- Toque rápido --> E3[Separa bolinha e barra pela forma]
    E3 --> E4[Bolinha: rajada de toques]
    E3 --> E5[Barra: confirma círculo e haste; rajada no ponto detectado]
    E1 --> F[Volta ao combate]
    E2 --> F
    E4 --> F
    E5 --> F
    C -- Não --> G{Poder elegível?}
    G -- Sim --> H[Toca o poder elegível]
    H --> H0{Foi a ult e o toque foi aceito?}
    H0 -- Não --> G
    H0 -- Sim --> H1[Espera até 300 ms; lê minigame por até 2 s]
    H1 --> D
    G -- Não --> I[Executa arrasto longo alternado: 28–36% da tela, 160 ms]
    I --> J{Poder ficou pronto?}
    J -- Sim --> H
    J -- Não --> K{Fez 6 arrastos?}
    K -- Sim --> K1[Pausa 500 ms, consultando somente os poderes]
    K1 --> G
    K -- Não --> K2[Espera o intervalo do próximo arrasto, consultando somente os poderes]
    K2 --> G
```

**Regras atuais nesta branch:** o combo é somente de arrastos, alterna a direção e faz seis por ciclo por padrão; cada gesto dura 160 ms (200 ms no reenvio), com cerca de 260 ms entre inícios e pausa monitorada de 500 ms a cada seis. Entre os arrastos, confere somente os poderes. Só um toque aceito na ult arma o pré-início; espera até 300 ms pela primeira classificação e mantém OCR ativo por até 2 s. Se o evento aparecer enquanto o combo já está rodando, os arrastos cedem ao minigame. O OCR também pode continuar durante um minigame ativo para reconhecer uma sequência encadeada. A barra usa rajadas rápidas no ponto que o detector localiza. O ponto pode ser calibrado ao redor do círculo, mas as capturas estáticas atuais só confirmam a localização da forma, não qual posição ao redor registra mais acertos.

Na validação final dos equipamentos, cada quadrado precisa de duas leituras positivas em até seis quadros. Leituras inconclusivas não removem confirmações acumuladas; detectar o nome de outro equipamento zera a confirmação daquele quadrado. Se a confirmação final falha, o fluxo retoma a busca em vez de sair da tela.

## Navegação da sobrevivência

```mermaid
flowchart LR
    A[Home] --> B[SOBREVIVENTE]
    B --> C{Equipe 1 já montada?}
    C -- Não --> D[Escolhe personagens e equipamentos]
    D --> E[CRIE SUA EQUIPE]
    C -- Sim --> F[Lê lobby]
    E --> F
    F --> F1[OCR lê próxima luta N; contador concluído = N−1]
    F1 --> G{LUTAR ou REPETIR?}
    G -- Sim --> H[Toca o botão e arma a leitura da roleta]
    H --> I{Tela reconhecida como roleta?}
    I -- Sim --> J[Arrasta para girar; repete só se a roleta continuar visível]
    J --> K[Espera o combate]
    I -- Não --> F
    K --> L[Combate]
    L --> M{Time derrotado?}
    M -- Time 1 --> N[EQUIPE: substitui personagens e confirma]
    N --> O[Retorna ao lobby]
    O --> G
    M -- Time 2 --> P[Pausa: fim do ciclo]
    M -- Não --> Q[AVANÇAR, CONTINUAR ou recompensa]
    Q --> F
    G -- Meta atingida --> R[PARAR E RECEBER]
    R --> S[Pausa]
```

## O que acontece quando dá erro

| Situação | Recuperação atual |
|---|---|
| Erro numa volta de `Brain.loop()` | Registra `erro_ciclo_N`, limpa estado visual transitório e tenta novamente com espera crescente até 5 s. Cancelamento da coroutine é propagado. |
| 8 s sem gesto | `unstick` relê a tela; só toca em controles seguros que o OCR reconhece. Sem alvo, continua relendo sem toque aleatório. |
| Tela desconhecida | Não toca às cegas. Salva uma captura na primeira ocorrência; a cada 120 leituras salva outra e avisa, mas **não pausa automaticamente**. |
| Erro ao criar equipe 1 | Avisa, limpa votos e volta a reconhecer a tela após cerca de 1 s. |
| Falha durante troca para equipe 2 | `TeamSwap` devolve o erro; o fluxo da equipe 1 tenta retomar a troca. A troca já confirmada não é repetida. |
| Serviço de captura encerra ou OpenCV não inicia | `BotService` chama `shutdown()` e encerra o serviço. Falha ao carregar referências de arte é tolerada: segue com OCR. |
| Equipe 2 derrotada, meta atingida ou pausa manual | Para/pausa o ciclo conforme a condição. Erros comuns de leitura não pausam o bot. |

### Diagnóstico

- Capturas e dados de sessão ficam na pasta `debug/` do app.
- Nomes úteis: `erro_ciclo_N`, `parado_8s`, `desconhecida`, `troca_falha` e capturas de minigame.
- O comentário no fluxo de tela desconhecida menciona pausa, mas o comportamento atual é continuar tentando; após 120 leituras só registra e avisa.
