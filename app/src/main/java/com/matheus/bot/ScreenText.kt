package com.matheus.bot

/** Uma palavra/linha lida na tela. x,y,w,h em proporção da tela (0..1). */
class Word(val text: String, val cx: Float, val cy: Float, val w: Float, val h: Float)

/** Tudo que foi lido num quadro. Esta representação não depende do OCR ou de Android. */
class Screen(val words: List<Word>) {
    private fun lev(a: String, b: String): Int {
        val d = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = d[0]; d[0] = i
            for (j in 1..b.length) {
                val tmp = d[j]
                d[j] = minOf(d[j] + 1, d[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1)
                prev = tmp
            }
        }
        return d[b.length]
    }

    /** Contém a chave, ou tem uma palavra com no máximo 1 letra errada (só para chaves longas). */
    private fun matches(text: String, key: String): Boolean {
        if (text.contains(key)) return true
        if (key.length < 6) return false
        return text.split(' ').any { it.length in (key.length - 1)..(key.length + 1) && lev(it, key) <= 1 }
    }

    /** Maior palavra que combina com [key] (sem acento/maiúscula), opcionalmente dentro de uma região. */
    fun find(
        key: String,
        xMin: Float = 0f, xMax: Float = 1f, yMin: Float = 0f, yMax: Float = 1f,
    ): Word? = words.filter { matches(it.text, key) && it.cx in xMin..xMax && it.cy in yMin..yMax }
        .maxByOrNull { it.w * it.h }

    fun has(key: String, xMin: Float = 0f, xMax: Float = 1f, yMin: Float = 0f, yMax: Float = 1f) =
        find(key, xMin, xMax, yMin, yMax) != null

    fun hasAny(vararg keys: String) = keys.any { has(it) }
}
