package com.lspledger.app.engine

import java.io.File

/**
 * Pure-Kotlin BERT/BGE Chinese WordPiece tokenizer compatible with `BAAI/bge-base-zh-v1.5` vocab.txt.
 */
class ChineseWordPieceTokenizer(vocabFile: File) {

    private val vocab: Map<String, Int>
    private val clsId: Int
    private val sepId: Int
    private val unkId: Int

    init {
        val map = HashMap<String, Int>(24_000)
        vocabFile.bufferedReader(Charsets.UTF_8).useLines { lines ->
            var idx = 0
            lines.forEach { raw ->
                val token = raw.trimEnd('\r', '\n')
                if (token.isNotEmpty() || idx == 0) {
                    map[token] = idx
                }
                idx++
            }
        }
        vocab = map
        clsId = map["[CLS]"] ?: 101
        sepId = map["[SEP]"] ?: 102
        unkId = map["[UNK]"] ?: 100
    }

    data class TokenizedInput(
        val inputIds: LongArray,
        val attentionMask: LongArray,
        val tokenTypeIds: LongArray
    )

    fun encode(text: String, maxLength: Int = 96): TokenizedInput {
        val ids = ArrayList<Long>(minOf(maxLength, 64))
        ids.add(clsId.toLong())

        val basicTokens = basicTokenize(text)
        outer@ for (word in basicTokens) {
            for (subId in wordPieceTokenize(word)) {
                if (ids.size >= maxLength - 1) break@outer
                ids.add(subId.toLong())
            }
        }
        ids.add(sepId.toLong())

        val n = ids.size
        val inputIds = LongArray(n) { ids[it] }
        val attentionMask = LongArray(n) { 1L }
        val tokenTypeIds = LongArray(n) { 0L }
        return TokenizedInput(inputIds, attentionMask, tokenTypeIds)
    }

    private fun basicTokenize(text: String): List<String> {
        val sb = StringBuilder(text.length + 16)
        for (ch in text) {
            when {
                ch.isWhitespace() || ch.code == 0 || ch.code == 0xFFFD -> sb.append(' ')
                isCjkChar(ch.code) || isPunctuation(ch) -> {
                    sb.append(' ').append(ch).append(' ')
                }
                else -> sb.append(ch.lowercaseChar())
            }
        }
        return sb.toString().split(' ').filter { it.isNotEmpty() }
    }

    private fun wordPieceTokenize(token: String): List<Int> {
        if (token.length > 48) return listOf(unkId)
        val exact = vocab[token]
        if (exact != null) return listOf(exact)

        val out = ArrayList<Int>(4)
        var start = 0
        val len = token.length
        while (start < len) {
            var end = len
            var found: Int? = null
            while (start < end) {
                val sub = if (start == 0) token.substring(start, end) else "##" + token.substring(start, end)
                val id = vocab[sub]
                if (id != null) {
                    found = id
                    break
                }
                end--
            }
            if (found == null) {
                return listOf(unkId)
            }
            out.add(found)
            start = end
        }
        return out
    }

    private fun isCjkChar(cp: Int): Boolean {
        return (cp in 0x4E00..0x9FFF) ||
            (cp in 0x3400..0x4DBF) ||
            (cp in 0xF900..0xFAFF) ||
            (cp in 0x3000..0x303F) ||
            (cp in 0xFF00..0xFFEF)
    }

    private fun isPunctuation(ch: Char): Boolean {
        val cp = ch.code
        if ((cp in 33..47) || (cp in 58..64) || (cp in 91..96) || (cp in 123..126)) return true
        val type = Character.getType(ch)
        return type == Character.CONNECTOR_PUNCTUATION.toInt() ||
            type == Character.DASH_PUNCTUATION.toInt() ||
            type == Character.END_PUNCTUATION.toInt() ||
            type == Character.FINAL_QUOTE_PUNCTUATION.toInt() ||
            type == Character.INITIAL_QUOTE_PUNCTUATION.toInt() ||
            type == Character.OTHER_PUNCTUATION.toInt() ||
            type == Character.START_PUNCTUATION.toInt() ||
            type == Character.CURRENCY_SYMBOL.toInt()
    }
}
