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

Referência do código da **v0.185**:

| Ação | Comportamento |
|---|---|
| Combo | 8 arrastos individuais por ciclo-alvo de 1,8 s; cada arrasto dura 180 ms e vai da direita para a esquerda. O intervalo configurado de 250 ms é um máximo: o bot o reduz para 231 ms para que o último arrasto termine dentro do ciclo. Não agrupa gestos; um arrasto cancelado é descartado sem encerrar o combo. |
| Interrupções do combo | Confere poderes entre gestos; sondagens pequenas procuram Zona Fantasma e AVANÇAR a cada 150 ms. |
| Bolinha | Até 2,5 s no total, incluindo a procura inicial da forma; toque de 4 ms, intervalo de 1 ms e atualização da posição a cada ~20 ms. |
| Barra | Até 2,5 s no total, incluindo a procura inicial da forma; toque de 4 ms, intervalo de 1 ms e conferência da forma a cada ~20 ms. |
| Seta | Até 2,5 s; arrasto de 15 ms, intervalo de 2 ms, leitura a cada ~20 ms e mínimo de 33 arrastos. |
| Ping pong | Até 2,5 s no total, incluindo leitura após o toque; acompanha cada quadro novo capturado e tenta prever o cruzamento do marcador. |
| Número da luta | Captura e salva o recorte do título no momento em que reconhece o lobby. Analisa recortes dos quadros novos em background por até 20 s; exige cinco votos com margem de três. Tenta por 500 ms antes do toque, sem bloquear LUTAR/REPETIR, e pode atualizar o contador depois que a luta começa. |

Na interface, os ajustes do combo são quantidade de arrastos por ciclo (8), duração do gesto (180 ms), intervalo máximo entre inícios (250 ms) e duração-alvo do ciclo (1800 ms); a direção fica fixa da direita para a esquerda. O bot encurta o intervalo efetivo quando necessário para caber no ciclo. Se a própria duração total dos gestos não couber no ciclo configurado, reduz a quantidade ao máximo possível.

O cronômetro do especial aparece em uma linha própria do painel e atualiza em uma rotina independente a cada 1 s, inclusive durante minigames. Ele reinicia visualmente em `0:00` a cada 35 s e não altera a decisão de uso dos poderes. Só é resetado após duas leituras novas confirmarem que um dos slots do jogador foi consumido; esses slots são lidos no lado esquerdo da tela. Avisos de minigame e efeitos do lado do oponente não servem como confirmação.

Após tocar em um poder, o combo pausa por 50 ms. A leitura do minigame continua em paralelo, consultando quadros a cada 15 ms; se confirmar, o executor existente começa logo, e sem confirmação o bot retoma o combate. Se um segundo tipo for reconhecido durante o primeiro minigame, ele fica enfileirado e interrompe o executor atual em um ponto de leitura; o segundo executor roda antes de liberar o combo. Se não houver segundo evento, o fluxo do combo permanece normal.

Na troca de personagem, após confirmar um personagem no slot, a arte do próximo personagem é pré-calculada em background sobre o quadro já capturado. Esse aquecimento é oportunista: não altera o alvo nem os gestos da busca normal.

Avisos e modais não dependem de uma frase de título: se **FECHAR** não aparecer no OCR geral, o bot relê a faixa inferior em maior escala e toca apenas na posição de **FECHAR** reconhecida.

Se uma tela ficar desconhecida por 3 s, o bot também compara a região central com a referência da grande face do Coringa em `app/src/main/assets/reference/joker_face_reference.jpg`. A captura completa está guardada como `joker_screen_reference.jpg`; após confirmar, o bot só age se o OCR localizar um botão seguro.

O ciclo principal e o vigia só leem/processam quadros quando a janela de aplicativo focada/ativa pertence ao pacote `com.wb.goog.injustice` (Injustice: Gods Among Us). O serviço de Acessibilidade recupera as janelas interativas; se outro app ficar em primeiro plano, análise e gestos aguardam o retorno do jogo.

Os tempos de execução podem variar conforme o aparelho e a captura. O estado relatado pelo usuário e os defeitos pendentes estão em [PENDENCIAS.md](PENDENCIAS.md).

## 4. Reconhecimento e montagem dos times

### Personagens

O modo de reconhecimento usa arte primeiro e valida rapidamente o nome por OCR. O limiar de aceitação da arte é 50% por padrão; o limite de veto é 30%. A configuração pode ser alterada na tela do app. Se OCR e arte não confirmarem a identidade, o bot continua procurando em vez de arrastar um candidato incerto.

### Equipamentos

A busca tenta reconhecer primeiro a imagem do equipamento e usa OCR/texto como confirmação ou fallback. Confere o nome antes de arrastar. Na confirmação final, cada um dos três quadrados precisa de duas leituras positivas em até seis quadros; uma leitura negativa isolada não apaga as positivas, mas um nome reconhecido como outro item zera a confirmação daquele quadrado. Se a validação continuar inconclusiva, o fluxo volta à busca e tenta novamente. O movimento de procura da lista de equipamentos foi aumentado em 15% sobre a duração-base atual (240 ms); a velocidade percebida ainda depende do aparelho e da lista.

### Times configurados no código

Os alvos são fixos em `TeamCatalog.kt`:

- **Time 1:** Apocalipse (Contenção), Flash Reverso, Nevasca.
- **Time 2:** Caçador de Marte (Noite Mais Densa, nível 50), Cavaleiro Arkham, Batman (Ninja).

Os equipamentos dos times também estão nesse arquivo. No time 2, o Caçador usa Bastões de Escrima Energizados, Capacete Divino do Quarto Mundo e Traje do Caçador de Marte; o Batman usa Placa Peitoral Divina do Quarto Mundo, Maça Divina do Quarto Mundo e Armadura Peitoral LexCorp V2. A armadura fica apenas no Batman para evitar disputar a mesma cópia com o Caçador. A rolagem de equipamentos percorre 30 s em cada direção antes de inverter, por padrão; o OCR da lista usa recortes de até 960 px para ler melhor os nomes dos cartões. Para trocar os personagens-alvo ou a ordem, edite `targets`/`team1`; mantenha as linhas correspondentes de `equip1`/`equip2` na mesma ordem. Fotos de referência só são necessárias para desambiguar arte difícil; mantenha-as nos diretórios de assets correspondentes e atualize os índices do catálogo.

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
| `JokerScreenVision.kt` | Referência visual da tela desconhecida do Coringa. |
| `BotAccessibilityService.kt`, `Capture.kt` | Gestos e captura da tela. |
| `BotConfig.kt`, `MainActivity.kt` | Preferências e interface de configuração. |
| `app/src/test`, `app/src/androidTest` | Testes de regras e replay. |
| `bot.ps1` | Compilação/instalação, comparação de versões e geração de releases incrementais. |

## 7. Documentos relacionados

- [CONTEXTO.md](CONTEXTO.md): regras estáveis e referência a imagens externas.
- [PENDENCIAS.md](PENDENCIAS.md): checkpoint v0.185, funcionamento relatado e falhas a investigar.

Se houver divergência, o código é a fonte de verdade para o comportamento executado; confirme qualquer mudança nos arquivos indicados na seção 6.
