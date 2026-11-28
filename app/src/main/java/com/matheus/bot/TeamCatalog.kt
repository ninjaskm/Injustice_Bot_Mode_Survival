package com.matheus.bot

/** Descrição de um personagem ou equipamento procurado na montagem dos times. */
internal class Target(
    val label: String,
    val key: String,
    val exact: Boolean,
    val sub: String? = null,
    val notSub: String? = null,
    val minLevel: Int = 0,
    val strict: Boolean = false,
    val alt: String? = null,
    val listAlt: String? = null,
    val artKey: String? = null,
)

/** Geometria e comportamento da lista/tela de destino durante uma busca. */
internal class Layout(
    val slotX: FloatArray,
    val slotY: Float,
    val slotBand: ClosedFloatingPointRange<Float>,
    val slotDx: Float,
    val stripMinY: Float,
    val srcDy: Float,
    val scrollFrom: Float,
    val scrollTo: Float,
    val staysInList: Boolean,
)

/** Dados fixos do projeto separados dos algoritmos OCR, busca e gesto de [TeamSwap]. */
internal object TeamCatalog {
    // Ordem do time 2: Caçador de Marte, Cavaleiro Arkham, Batman Ninja.
    // Batman é exato para não casar "Batman Ninja" usado como subtítulo em outra carta.
    // O Caçador usa "DE MARTE" para não casar com o Lobo e exige a versão nível 50.
    val targets = listOf(
        Target("Caçador de Marte", "DE MARTE", false, sub = "NOITE|DENSA", minLevel = 50, strict = true),
        Target("Cavaleiro Arkham", "CAVALEIRO", false, minLevel = 50),
        Target("Batman (Ninja)", "BATMAN", true, sub = "NINJA", notSub = "FOICE|MART", minLevel = 50, strict = true),
    )

    // Ordem do time 1: Apocalipse primeiro, Flash Reverso segundo, Nevasca terceiro.
    val team1 = listOf(
        Target("Apocalipse (Contenção)", "APOCALIPSE", false, sub = "CONTEN", minLevel = 40),
        Target("Flash Reverso", "REVERSO", false, minLevel = 30),
        Target("Nevasca", "NEVASCA", false, notSub = "REGIME", minLevel = 40),
    )

    val characterSlotX = floatArrayOf(0.1375f, 0.306f, 0.476f)
    const val characterSlotY = 0.23f

    // Na tela de substituição em alguns aparelhos, o nome aparece por volta de 24% da altura;
    // a faixa anterior começava em 28% e ignorava os personagens já colocados nos quadrados.
    val characterLayout = Layout(characterSlotX, characterSlotY, 0.20f..0.50f, 0.10f, 0.50f, 0.08f, 0.78f, 0.23f, false)
    val equipmentLayout = Layout(floatArrayOf(0.328f, 0.494f, 0.658f), 0.32f, 0.37f..0.47f, 0.09f, 0.62f, 0.09f, 0.765f, 0.293f, true)

    private val gearAlt = mapOf(
        "ARMADURA" to "LEXCORP", "KAMA" to "REINO", "BASTOES" to "ESCRIMA",
        "MANHA" to "ENESIMO", "FACAS" to "ADEPTO", "DIVINO" to "CAPACETE",
    )
    // Alternativas únicas para quando o OCR falha na palavra principal, especialmente sobre arte brilhante.
    private val gearListAlt = mapOf(
        "BASTOES" to "ESCRIMA|ENERGIZADOS",
        "KAMA" to "REINO|INFERIOR",
    )
    private fun gear(label: String, key: String, notSub: String? = null, artKey: String? = null) =
        Target(label, key, false, notSub = notSub, alt = gearAlt[key], listAlt = gearListAlt[key], artKey = artKey)

    /** Outros equipamentos visíveis nas seis capturas; servem para rejeitar um item conhecido no slot errado. */
    val otherGearKeys = listOf(
        "MANOPLAS", "LAMINA", "COMPANHIA", "MATERNA", "BATMOVEL", "VARINHA", "NULIFICACAO", "PISTOLA",
        "CARBONO", "SHIVA", "MANTO", "GARRAS", "GANCHO", "LAZARO", "KRYPTONITA", "ESPADA",
        "CRIOPISTOLA", "BATALHA", "ANEL", "SIMBOLO", "PROTOTIPO", "FEITICEIRO", "CHOQUE", "SOCORROS",
        "CAMPO", "PROTECAO",
    )

    val equip2 = listOf(
        listOf(gear("Bastões de Escrima Energizados", "BASTOES"), gear("Armadura Peitoral LexCorp V2", "ARMADURA", notSub = "V1"),
            gear("Traje do Caçador de Marte", "CACADOR")),
        listOf(gear("Rifle Personalizado", "PERSONALIZADO", artKey = "RIFLE"), gear("Kama do Reino Inferior", "KAMA"),
            gear("Estrela da Manhã de Metal Enésimo", "MANHA")),
        listOf(gear("Placa Peitoral Divina do Quarto Mundo", "PLACA"), gear("Maça Divina do Quarto Mundo", "MACA"),
            gear("Armadura Peitoral LexCorp V2", "ARMADURA", notSub = "V1")),
    )

    // Os índices acompanham a ordem de team1.
    val equip1 = listOf(
        listOf(gear("Bastões de Escrima Energizados", "BASTOES"), gear("Estrela da Manhã de Metal Enésimo", "MANHA"),
            gear("Kama do Reino Inferior", "KAMA")),
        listOf(gear("Rifle Personalizado", "PERSONALIZADO", artKey = "RIFLE"), gear("Armadura Peitoral LexCorp V2", "ARMADURA", notSub = "V1"),
            gear("Traje de Hipervelocidade Revestido", "REVESTIDO")),
        listOf(gear("Placa Peitoral Divina do Quarto Mundo", "PLACA"), gear("Maça Divina do Quarto Mundo", "MACA"),
            gear("Capacete Divino do Quarto Mundo", "DIVINO")),
    )

    val lobbyCardX = floatArrayOf(0.1435f, 0.305f, 0.466f)
}
