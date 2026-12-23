package com.geminiwings.app.safety

object SafetyGuard {

    private val sensitivePhrases = listOf(
        "confirm order",
        "place order",
        "buy now",
        "pay now",
        "proceed to pay",
        "make payment",
        "complete payment",
        "send money",
        "transfer money",
        "delete account",
        "permanently delete",
        "checkout",
        "uninstall",
        "factory reset",
        "erase all"
    )

    private val sensitiveWords = setOf(
        "pay",
        "send",
        "transfer",
        "delete",
        "remove",
        "post",
        "publish",
        "purchase",
        "buy",
        "order",
        "checkout",
        "uninstall"
    )

    private val affirmativeWords = listOf(
        "yes", "yeah", "yep", "sure", "confirm", "go ahead", "do it", "proceed", "ok", "okay", "approve"
    )

    private val negativeWords = listOf(
        "no", "nope", "cancel", "stop", "don't", "do not", "abort", "wait", "never mind", "nevermind"
    )

    fun isBlockedPackage(packageName: String, blockedKeywords: List<String>): Boolean {
        val pkg = packageName.lowercase().trim()
        if (pkg.isBlank()) return false
        return blockedKeywords.any { keyword ->
            keyword.isNotBlank() && pkg.contains(keyword)
        }
    }

    fun requiresConfirmation(nodeTextOrDesc: String): Boolean {
        val normalized = nodeTextOrDesc.lowercase().trim()
        if (normalized.isBlank()) return false

        if (sensitivePhrases.any { normalized.contains(it) }) {
            return true
        }

        // Tokenize on non-alphanumeric characters to avoid matching substrings like "sender" or "replay".
        val tokens = normalized.split(Regex("[^a-z0-9]+")).filter { it.isNotBlank() }
        // Only treat very short button-like labels with single sensitive verbs as confirmation gates
        // to avoid false positives on long informational paragraphs.
        if (tokens.size <= 6 && tokens.any { it in sensitiveWords }) {
            return true
        }

        return false
    }

    fun parseConfirmationResponse(spokenText: String): Boolean? {
        val normalized = spokenText.lowercase().trim()
        if (normalized.isBlank()) return null

        if (negativeWords.any { Regex("\\b${Regex.escape(it)}\\b").containsMatchIn(normalized) }) {
            return false
        }
        if (affirmativeWords.any { Regex("\\b${Regex.escape(it)}\\b").containsMatchIn(normalized) }) {
            return true
        }
        return null
    }
}
