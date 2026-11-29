package id.nuckelavee.core

import kotlin.test.*

class SecretFilterTest {
    @Test fun catchesApiKeysSoTheyAreNeverRecorded() {
        // Kunci Groq/OpenAI/Anthropic/Google/xAI (contoh sintetis, bukan kunci asli).
        listOf(
            "gsk_ABCdef0123456789ABCdef0123456789ABCdef01",
            "sk-ant-api03-AbCd1234EfGh5678IjKl90",
            "sk-proj-0123456789ABCDEFghij",
            "sk-or-v1-0123456789abcdef0123",
            "xai-ABCdef0123456789ABCdef",
            "AIzaSyA1b2C3d4E5f6G7h8I9j0K1l2M3n4O5p6",
        ).forEach { key ->
            assertTrue(SecretFilter.containsSecret(key), "harus dikenali rahasia: $key")
            assertNull(PrivacyGuard.scrub("ini keyku $key tolong simpan"), "teks dgn kunci harus disaring jadi null")
            assertFalse(SecretFilter.redact("pakai $key").contains(key), "redact harus menghapus kunci")
        }
    }

    @Test fun doesNotOverScrubOrdinaryTypedText() {
        listOf("halo apa kabar", "balas: besok ya kak", "buka whatsapp lalu chat budi", "jam 8 pagi", "harga 150000").forEach {
            assertFalse(SecretFilter.containsSecret(it), "teks biasa tidak boleh dianggap rahasia: $it")
            assertEquals(it, PrivacyGuard.scrub(it))
        }
    }

    @Test fun stillCatchesOtpAndCards() {
        assertTrue(SecretFilter.containsSecret("kode OTP 839201"))
        assertTrue(SecretFilter.containsSecret("4111 1111 1111 1111"))
    }
}
