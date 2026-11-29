# Bot Sobrevivente

Aplicativo Android em Kotlin que lê a tela do modo Sobrevivente e automatiza toques e arrastos. Este README é o índice principal: consulte as seções abaixo e os documentos especializados antes de alterar o código.

## Índice

1. [Começar e instalar](#1-começar-e-instalar)
2. [Como o bot decide e age](#2-como-o-bot-decide-e-age)
3. [Combate e tempos atuais](#3-combate-e-tempos-atuais)
4. [Reconhecimento e montagem dos times](#4-reconhecimento-e-montagem-dos-times)
5. [Diagnóstico e validação](#5-diagnóstico-e-validação)
6. [Estrutura do projeto](#6-estrutura-do-projeto)
7. [Documentos relacionados](#7-documentos-relacionados)

## 1. Começar e instalar

Na raiz do projeto, abra o PowerShell e rode:

```powershell
.\bot.ps1 start
```

O script compila o APK de depuração, instala/atualiza no único Android autorizado pelo ADB e abre o app. Se houver mais de um dispositivo, ele pede a escolha; também aceita `-Serial <serial>`. `bot.ps1 version` compara versão do projeto e versão instalada. `bot.ps1 release` incrementa `versionName` em `0.001`, aumenta `versionCode`, compila e salva o APK em Downloads; se o build falhar, restaura a versão anterior. Para usar `bot start`, `bot version` ou `bot release` sem `./`, configure uma função no perfil do PowerShell; os comandos com `.ot.ps1` funcionam sem configuração.

Requisitos locais: Android SDK Platform-Tools (ADB), Gradle 8.9 disponível no cache do projeto ou no `PATH`, JDK compatível (o script seleciona JDK 21 se o encontrar) e celular/emulador autorizado no ADB. A mensagem de sucesso aparece depois que o Android confirma a instalação.

## 2. Como o bot decide e age

- **OCR:** Google ML Kit lê textos, nomes e botões em português. O reconhecimento normaliza maiúsculas e acentos.
- **Visão:** OpenCV identifica formas e cores de combate/minigames; arte de carta ajuda a separar versões visuais de personagens e equipamentos.
- **Ação:** `BotAccessibilityService` envia gestos pela acessibilidade. Toques e arrastos usam coordenadas proporcionais ao quadro capturado.
- **Segurança de estado:** `Brain` classifica a tela antes de agir. Os botões de navegação são localizados pelo OCR; o mesmo botão não recebe um segundo toque por 1,2 s enquanto o app relê a tela. Se o estado não mudar, o fluxo pode tentar novamente. Roleta, equipe, equipamento e minigames também verificam o resultado antes de avançar. Sem alvo reconhecido, o watchdog relê em vez de tocar no centro.
- **Lobby e roleta:** “partida” e “recompensas” também aparecem no texto de ajuda do lobby, então não bastam para iniciar a roleta. “LUTAR”/“REPETIR” e o título da Sobrevivência priorizam o lobby.

### Quando cria a equipe

Na tela “CRIE SUA EQUIPE”, o bot arrasta os três personagens e toca no lado esquerdo do botão, sobre a palavra **CRIE**. A posição horizontal vem primeiro do centro OCR da palavra isolada e fica limitada à área esquerda do botão; se o OCR só devolver a frase inteira, usa um ponto seguro sobre o “C”. Depois do toque, espera a tela do lobby. Se detectar as opções do popup “CLASSIFICAR POR”, fecha com Voltar do Android, relê a tela e tenta novamente. Assim não continua tocando enquanto o menu estiver aberto.

## 3. Combate e tempos atuais

Valores conferidos no código em 28/11/2026:

| Ação | Comportamento |
|---|---|
| Combo | 6 arrastos por ciclo; instalações que ainda tinham o antigo valor 4 são atualizadas para 6; gesto de 160 ms, percurso horizontal longo e alternado; tenta espaçar os inícios em ~260 ms. |
| Pausa entre grupos | Após 6 arrastos, pausa monitorada de 500 ms; só um poder pronto pode interrompê-la. |
| Busca de minigame pós-poder | Após a ult, procura o aviso por OCR e confirma seta/bolinha/barra também pela forma em duas capturas; pingue-pongue também pode ser reconhecido pelo marcador em movimento. Percentual de dano não classifica minigame. Mantém a busca por até 15 s; um segundo tipo encadeado exige duas capturas. |
| Poderes | Poder 2 tem prioridade; poder 1 obedece ao temporizador configurado; ult 3 só é elegível conforme a política/caixa de configuração e a disponibilidade do slot 2. |
| Entrada no minigame de bolinha/barra | Espera a forma aparecer; a forma da barra só é aceita com contexto OCR recente de toque/barra; se não confirmar uma forma, não toca num ponto padrão às cegas. |
| Seta | O rastreador procura a seta pelo OCR ou por duas detecções visuais estáveis e arrasta na direção indicada; sem seta confirmada, não faz arrasto de fallback no centro. |
| Ping pong | Só toca quando confirma e rastreia o marcador claro; prevê o cruzamento e compensa apenas o atraso de entrada medido. Sem marcador suficiente para estimar o movimento, não envia toque. |
| Iniciar luta | LUTAR/REPETIR reconhecido ou anel do botão confirmado pode iniciar mesmo sem ler o número. No lobby, o título indica a próxima luta; o contador de concluídas é sincronizado para uma a menos, evitando parar a meta uma rodada antes. Dois sinais visuais de equipe derrotada vetam o anel. |

O combo consiste somente em arrastos: seis por ciclo por padrão, alternando a direção e usando um percurso de 28–36% da largura da captura. Cada gesto dura 160 ms (200 ms se o Android cancelar) e os inícios ficam espaçados em aproximadamente 260 ms. Poderes são conferidos entre arrastos e durante a pausa monitorada de 500 ms após cada grupo. Após um clique aceito da ult, o bot aguarda até 700 ms pela primeira leitura OCR e mantém a leitura ativa por até 15 s. O executor confirma visualmente a forma antes de agir; se outro tipo for confirmado em duas capturas durante o primeiro minigame, interrompe o gesto atual e encaminha o próximo. Os tempos são parâmetros do código, não garantias de desempenho iguais em todos os aparelhos.

## 4. Reconhecimento e montagem dos times

### Personagens

O modo de reconhecimento usa arte primeiro e valida rapidamente o nome por OCR. O limiar de aceitação da arte é 50% por padrão; o limite de veto é 30%. A configuração pode ser alterada na tela do app. Se OCR e arte não confirmarem a identidade, o bot continua procurando em vez de arrastar um candidato incerto.

### Equipamentos

A busca tenta reconhecer primeiro a imagem do equipamento e usa OCR/texto como confirmação ou fallback. Confere o nome antes de arrastar. Na confirmação final, cada um dos três quadrados precisa de duas leituras positivas em até seis quadros; uma leitura negativa isolada não apaga as positivas, mas um nome reconhecido como outro item zera a confirmação daquele quadrado. Se a validação continuar inconclusiva, o fluxo volta à busca e tenta novamente. O movimento de procura da lista de equipamentos foi aumentado em 15% sobre a duração-base atual (240 ms); a velocidade percebida ainda depende do aparelho e da lista.

### Times configurados no código

Os alvos são fixos em `TeamCatalog.kt`:

- **Time 1:** Apocalipse (Contenção), Flash Reverso, Nevasca.
- **Time 2:** Caçador de Marte (Noite Mais Densa, nível 50), Cavaleiro Arkham, Batman (Ninja).

Os equipamentos dos times também estão nesse arquivo. O Batman agora usa Placa Peitoral Divina do Quarto Mundo, Maça Divina do Quarto Mundo e Armadura Peitoral LexCorp V2 (substituiu as Facas de Adepto). Para trocar os personagens-alvo ou a ordem, edite `targets`/`team1`; mantenha as linhas correspondentes de `equip1`/`equip2` na mesma ordem. Fotos de referência só são necessárias para desambiguar arte difícil; mantenha-as nos diretórios de assets correspondentes e atualize os índices do catálogo.

## 5. Diagnóstico e validação

O app grava arquivos de diagnóstico em `debug/` no armazenamento do app, incluindo `perf.txt`, `sessao_*.txt`, `pingpong_acertos.txt`, `arte_scores.txt` e capturas de falhas. “Coletar quadros do combate” grava amostras e dados de leitura em `debug/dataset/`; isso consome armazenamento e pode aumentar o uso de CPU durante a captura.

Há testes unitários de decisão e testes instrumentados de replay visual em `app/src/test` e `app/src/androidTest`. Os testes de replay que precisam de dataset são ignorados quando não há dataset configurado. Uma métrica de replay só descreve os quadros daquele conjunto; confirme o comportamento real no dispositivo antes de considerar um ajuste validado.

## 6. Estrutura do projeto

| Caminho | Responsabilidade |
|---|---|
| `app/src/main/java/com/matheus/bot/Brain.kt` | Ciclo principal, leitura de tela, combate, minigames e recuperação. |
| `Heur.kt`, `CombatDecision.kt`, `PowerPolicy.kt` | Detectores visuais e decisões de combate/poderes. |
| `TeamSwap.kt`, `TeamCatalog.kt` | Busca, seleção, equipagem e dados fixos dos times. |
| `TextVision.kt`, `CardArt.kt`, `EquipmentArt.kt` | OCR e reconhecimento visual por arte. |
| `BotAccessibilityService.kt`, `Capture.kt` | Gestos e captura da tela. |
| `BotConfig.kt`, `MainActivity.kt` | Preferências e interface de configuração. |
| `app/src/test`, `app/src/androidTest` | Testes de regras e replay. |
| `bot.ps1` | Compilação/instalação, comparação de versões e geração de releases incrementais. |

## 7. Documentos relacionados

- [CONTEXTO.md](CONTEXTO.md): regras estáveis e referência a imagens externas.
- [PLANO_PERFORMANCE.md](PLANO_PERFORMANCE.md): estado de implementação, validação e próximas melhorias.
- [MAPA_CICLOS_E_ERROS.md](MAPA_CICLOS_E_ERROS.md): diagramas do ciclo de combate, navegação e recuperação de erros.

Se houver divergência, o código é a fonte de verdade para o comportamento executado; confirme qualquer mudança nos arquivos indicados na seção 6.
