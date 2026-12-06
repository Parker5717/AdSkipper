package com.adskipper.ocr

import com.adskipper.data.GENERIC_KEYWORDS
import java.util.Locale

data class KeywordMatch(
    val keyword: String,
    val normalizedKeyword: String,
    val normalizedText: String,
)

/**
 * Нормализация текста для сравнения с ключевыми словами.
 *
 * - нижний регистр;
 * - удаляются пробелы, пунктуация и прочие не-буквы/цифры;
 * - латинские/кириллические визуальные двойники сводятся к одному символу,
 *   чтобы OCR-ошибки вида M↔М, c↔с, p↔р не ломали совпадение.
 */
object KeywordMatcher {

    private const val MIN_KEYWORD_LENGTH = 3

    private val LOOKALIKES: Map<Char, Char> = mapOf(
        'а' to 'a',
        'б' to 'b',
        'в' to 'b',
        'г' to 'g',
        'д' to 'd',
        'е' to 'e',
        'ё' to 'e',
        'и' to 'i',
        'й' to 'i',
        'к' to 'k',
        'л' to 'l',
        'м' to 'm',
        'н' to 'h',
        'о' to 'o',
        'п' to 'n',
        'р' to 'p',
        'с' to 'c',
        'т' to 't',
        'у' to 'y',
        'ф' to 'f',
        'х' to 'x',
        'ц' to 'c',
        'ы' to 'y',
        'э' to 'e',
        'ю' to 'u',
        'я' to 'r',
        'і' to 'i',
        'ј' to 'j',
        'ѕ' to 's',
    )

    fun normalize(input: String): String {
        val lower = input.lowercase(Locale.ROOT)
        val output = StringBuilder(lower.length)
        for (character in lower) {
            val mapped = LOOKALIKES[character] ?: character
            if (mapped.isLetterOrDigit()) {
                output.append(mapped)
            }
        }
        return output.toString()
    }

    /**
     * Хештеги в подписи TikTok — это метаданные ролика, а не рекламный баннер.
     * Если включён [ignoreHashtags], токены вида `#рубап` вырезаются до сравнения.
     */
    private val HASHTAG_REGEX = Regex("#[\\p{L}\\p{N}_]+")

    fun findMatch(
        text: String,
        keywords: Set<String>,
        excludedKeywords: Set<String> = emptySet(),
        ignoreHashtags: Boolean = false,
    ): KeywordMatch? {
        val source = if (ignoreHashtags) HASHTAG_REGEX.replace(text, " ") else text
        val normalizedText = normalize(source)
        if (normalizedText.isEmpty()) return null

        for (excluded in excludedKeywords) {
            val normalizedExcluded = normalize(excluded)
            if (normalizedExcluded.length >= MIN_KEYWORD_LENGTH &&
                normalizedText.contains(normalizedExcluded)
            ) {
                return null
            }
        }

        for (keyword in keywords) {
            val normalizedKeyword = normalize(keyword)
            if (normalizedKeyword.length < MIN_KEYWORD_LENGTH) continue
            // Слова вроде `games` встречаются в обычных подписях и хештегах:
            // совпадение по ним — это ложное срабатывание, а не реклама.
            if (normalizedKeyword in GENERIC_KEYWORDS || keyword.lowercase(Locale.ROOT) in GENERIC_KEYWORDS) {
                continue
            }
            if (normalizedText.contains(normalizedKeyword)) {
                return KeywordMatch(
                    keyword = keyword,
                    normalizedKeyword = normalizedKeyword,
                    normalizedText = normalizedText,
                )
            }
        }
        return null
    }
}
