package com.locusable.admh.capture

import com.locusable.admh.domain.memory.isSingleCharacterMemory

import org.junit.Assert.*
import org.junit.Test

class MemoryDisplayFilterTest {
    @Test fun filtersSingleWordsInOtherSpaceSeparatedLanguages() {
        listOf("Привет!", "«Спасибо».", "Bonjour !", "Évidemment.", "l’été", "c'est!",
            "Cafe\u0301!", "¡Sí!", "Grüße!", "Olá!", "Ευχαριστώ!", "مرحبا!",
            "شُكْرًا", "שלום!", "नमस्ते!", "շնորհակալություն", "გამარჯობა").forEach {
            assertTrue(it, isSingleCharacterMemory(it))
        }
        listOf("Привет мир!", "Bonjour à tous!", "Très bien", "Привет,мир!", "你好Bonjour",
            "Bоnjour", "مرحبا بالعالم", "नमस्ते दुनिया", "ขอบคุณ", "ຂອບໃຈ",
            "ကျေးဇူးတင်ပါတယ်", "こんにちは", "안녕하세요").forEach {
            assertFalse(it, isSingleCharacterMemory(it))
        }
    }

    @Test fun filtersSingleEnglishWordsWithPunctuation() {
        listOf("Hello", "Hello!", " “Okay.” ", "don't!", "I'm.").forEach {
            assertTrue(it, isSingleCharacterMemory(it))
        }
        listOf("Hello world!", "Hello,world!", "well-known", "Hello你好", "abc123").forEach {
            assertFalse(it, isSingleCharacterMemory(it))
        }
    }

    @Test fun filtersTwoJapaneseOrKoreanCharactersWithoutCountingPunctuation() {
        listOf("はい。", "「いい」！", "あ、い", "カナ！", "えー", "ﾊｲ!", "行く。", "안녕!", "네,요.").forEach {
            assertTrue(it, isSingleCharacterMemory(it))
        }
        listOf("すごい。", "カメラ", "좋아요!", "你好。", "あA", "한A").forEach {
            assertFalse(it, isSingleCharacterMemory(it))
        }
    }

    @Test fun ignoresPunctuationAndWhitespaceAndCountsUnicodeCharacters() {
        listOf("", ".", "。！？", " ", "嗯", "啊。", "「好」！", "  哦，\n", "𠮷。", "1!", "嗯嗯。", "嗯，嗯！", "哈 哈\n哈", "𠮷，𠮷", "111").forEach {
            assertTrue(it, isSingleCharacterMemory(it))
        }
        listOf("嗯啊", "好 的", "明天见。", "12", "𠮷好", "嗯嗯啊", "你好你好").forEach {
            assertFalse(it, isSingleCharacterMemory(it))
        }
    }
}
