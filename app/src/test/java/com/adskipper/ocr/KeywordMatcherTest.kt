package com.adskipper.ocr

import com.adskipper.data.DEFAULT_KEYWORDS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class KeywordMatcherTest {

    @Test
    fun `case spaces and punctuation are normalized`() {
        assertEquals("nordvpn", KeywordMatcher.normalize("Nord VPN"))
        assertEquals("nordvpn", KeywordMatcher.normalize("NORDVPN"))
        assertEquals("nordvpn", KeywordMatcher.normalize("Nord-VPN!"))
    }

    @Test
    fun `cyrillic and latin lookalikes normalize equal`() {
        // OCR может прочитать кириллическую «М» как латинскую M и т.п.
        // Нормализация сводит такие пары к одному skeleton.
        assertEquals(
            KeywordMatcher.normalize("Мусор Дроп"),
            KeywordMatcher.normalize("Mycop Дроп"),
        )
        assertEquals(
            KeywordMatcher.normalize("Рубап"),
            KeywordMatcher.normalize("Pyban"),
        )
        assertEquals("mycopdpon", KeywordMatcher.normalize("Мусор Дроп"))
    }

    @Test
    fun `finds latin keyword in mixed text`() {
        val match = KeywordMatcher.findMatch(
            "Реклама: NordVPN — лучший VPN",
            setOf("nordvpn"),
        )
        assertNotNull(match)
        assertEquals("nordvpn", match?.normalizedKeyword)
    }

    @Test
    fun `finds cyrillic keyword`() {
        val match = KeywordMatcher.findMatch(
            "Смотрите: Мусор Дроп уже здесь",
            setOf("мусор дроп"),
        )
        assertNotNull(match)
    }

    @Test
    fun `finds default keyword rubapp`() {
        val match = KeywordMatcher.findMatch("Скачай RubApp", DEFAULT_KEYWORDS)
        assertNotNull(match)
    }

    @Test
    fun `does not match unrelated text`() {
        assertNull(
            KeywordMatcher.findMatch(
                "обычный ролик про кота",
                setOf("nordvpn", "мусор дроп"),
            ),
        )
    }

    @Test
    fun `ignores too short keywords`() {
        assertNull(KeywordMatcher.findMatch("ад и рай", setOf("ад")))
    }

    @Test
    fun `hashtag is ignored when enabled`() {
        assertNull(
            KeywordMatcher.findMatch(
                text = "Смотрите #рубап в профиле",
                keywords = setOf("рубап"),
                ignoreHashtags = true,
            ),
        )
    }

    @Test
    fun `hashtag matches when ignoring is disabled`() {
        assertNotNull(
            KeywordMatcher.findMatch(
                text = "Смотрите #рубап в профиле",
                keywords = setOf("рубап"),
                ignoreHashtags = false,
            ),
        )
    }

    @Test
    fun `excluded keyword cancels match`() {
        assertNull(
            KeywordMatcher.findMatch(
                text = "Обзор: NordVPN за 5 минут",
                keywords = setOf("nordvpn"),
                excludedKeywords = setOf("обзор"),
            ),
        )
    }

    @Test
    fun `excluded keyword does not cancel clean match`() {
        assertNotNull(
            KeywordMatcher.findMatch(
                text = "NordVPN — скидка 70%",
                keywords = setOf("nordvpn"),
                excludedKeywords = setOf("обзор"),
            ),
        )
    }

    @Test
    fun `generic words never match`() {
        // «games» в подписи обычного ролика — не реклама. Именно это слово
        // давало ложные перемотки на каждом втором видео.
        assertNull(
            KeywordMatcher.findMatch(
                text = "Лучшие #games 2024 — прохождение",
                keywords = setOf("games"),
            ),
        )
        assertNull(
            KeywordMatcher.findMatch(
                text = "random games сборник",
                keywords = setOf("random", "games"),
            ),
        )
        assertNull(
            KeywordMatcher.findMatch(
                text = "RandomGames — кейсы CS2",
                keywords = setOf("randomgames"),
            ),
        )
        // А конкретный бренд по-прежнему ловится.
        assertNotNull(
            KeywordMatcher.findMatch(
                text = "BeeCase — открывай кейсы",
                keywords = setOf("beecase"),
            ),
        )
    }
}
