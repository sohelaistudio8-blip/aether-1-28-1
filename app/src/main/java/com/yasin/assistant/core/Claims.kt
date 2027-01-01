package com.yasin.assistant.core

/**
 * Guards assistant claims against the action evidence returned by device tools.
 * Evidence is deliberately action-specific: a verified play/like/open operation must never
 * authorize a claim that a message was sent, a call started, or an alarm was saved.
 */
object Claims {

    private val PLAY_RX = Regex(
        "(চালিয়ে\\s*দিয়েছি|চালিয়ে\\s*দিলাম|চালু\\s*করে\\s*দিয়েছি|বাজছে|বাজিয়ে\\s*দিয়েছি|বাজানো\\s*শুরু|playing\\s+now|now\\s+playing|started\\s+playing|is\\s+playing|song\\s+is\\s+on|playing\\s+it)",
        RegexOption.IGNORE_CASE
    )
    private val NEGATION_RX = Regex(
        "(চালাতে\\s*পারিনি|চালানো\\s*হয়নি|বাজছে\\s*না|বাজানো\\s*যায়নি|not\\s+playing|could\\s+not\\s+play|couldn't\\s+play|did\\s+not\\s+play|failed)",
        RegexOption.IGNORE_CASE
    )
    private val SENT_RX = Regex(
        "(পাঠিয়ে\\s*দিয়েছি|পাঠিয়ে\\s*দিলাম|মেসেজ\\s*দেওয়া\\s*হয়েছে|message\\s+sent|email\\s+sent|sent\\s+the\\s+(email|whatsapp|imo|telegram|messenger|instagram|sms|\\w+\\s+)?message|sent\\s+(it|the\\s+message)|whatsapp\\s+message\\s+sent|imo\\s+message\\s+sent)",
        RegexOption.IGNORE_CASE
    )
    private val SENT_NEG_RX = Regex(
        "(পাঠানো\\s*যায়নি|পাঠাতে\\s*পারিনি|পাঠানো\\s*হয়নি|not\\s+sent|was\\s+not\\s+sent|could\\s*not\\s+send|couldn't\\s+send|not\\s+confirmed|sending\\s+failed|failed\\s+to\\s+send)",
        RegexOption.IGNORE_CASE
    )
    private val OPENED_RX = Regex("(খুলে\\s*দিয়েছি|খুলে\\s*দিলাম|opened\\s+the\\s+app|app\\s+is\\s+open)", RegexOption.IGNORE_CASE)
    private val OPENED_NEG_RX = Regex("(খোলা\\s*যায়নি|খুলতে\\s*পারিনি|could\\s+not\\s+open|couldn't\\s+open|failed\\s+to\\s+open)", RegexOption.IGNORE_CASE)
    private val REMIND_RX = Regex("(রিমাইন্ডার\\s*সেট\\s*করে\\s*দিয়েছি|রিমাইন্ডার\\s*দিয়ে\\s*দিয়েছি|reminder\\s+is\\s+set|reminder\\s+set)", RegexOption.IGNORE_CASE)
    private val REMIND_NEG_RX = Regex("(রিমাইন্ডার\\s*সেট\\s*হয়নি|reminder\\s+was\\s+not\\s+set|reminder\\s+not\\s+set)", RegexOption.IGNORE_CASE)
    private val CALL_RX = Regex("(কল\\s*(করেছি|করে\\s*দিয়েছি|লাগিয়েছি|চালু\\s*হয়েছে)|ফোন\\s*করেছি|call\\s+(started|connected|is\\s+active|placed)|calling\\s+\\S+|i\\s+called)", RegexOption.IGNORE_CASE)
    private val CALL_NEG_RX = Regex("(কল\\s*(করা\\s*হয়নি|চালু\\s*হয়নি|লাগেনি)|call\\s+(was\\s+not\\s+started|did\\s+not\\s+start|could\\s+not\\s+be\\s+started|not\\s+connected)|not\\s+calling)", RegexOption.IGNORE_CASE)
    private val ALARM_RX = Regex("(অ্যালার্ম\\s*(সেট\\s*(করে\\s*দিয়েছি|করেছি|হয়েছে)|দিয়ে\\s*দিয়েছি)|\\b(?:set|scheduled)\\s+(?:an?\\s+)?alarm\\b|\\balarm\\s+(?:has\\s+been\\s+)?(?:set|scheduled)\\b|\\balarm\\s+is\\s+(?:set|scheduled)\\b)", RegexOption.IGNORE_CASE)
    private val ALARM_NEG_RX = Regex("(অ্যালার্ম\\s*সেট\\s*হয়নি|alarm\\s+(was\\s+not\\s+set|not\\s+set|could\\s+not\\s+be\\s+set))", RegexOption.IGNORE_CASE)

    fun claimsPlayed(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return false
        return PLAY_RX.containsMatchIn(NEGATION_RX.replace(t, " ").replace(SENT_NEG_RX, " "))
    }

    fun claimsSent(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty() || t.startsWith("NOT CONFIRMED", true) || t.startsWith("Error", true)) return false
        return SENT_RX.containsMatchIn(SENT_NEG_RX.replace(t, " "))
    }

    fun claimsOpened(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return false
        return OPENED_RX.containsMatchIn(OPENED_NEG_RX.replace(t, " "))
    }

    fun claimsReminded(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return false
        return REMIND_RX.containsMatchIn(REMIND_NEG_RX.replace(t, " "))
    }

    fun claimsCalled(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return false
        return CALL_RX.containsMatchIn(CALL_NEG_RX.replace(t, " "))
    }

    fun claimsAlarmSet(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return false
        return ALARM_RX.containsMatchIn(ALARM_NEG_RX.replace(t, " "))
    }

    /** Returns an honest replacement when the reply claims an action without matching proof. */
    fun guard(textIn: String, verified: Set<String>, bn: Boolean): String {
        val text = textIn.trim()
        if (text.isEmpty()) return text
        if (claimsPlayed(text) && "play" !in verified) {
            return if (bn) "গানটা এখনো চালানো হয়নি—যাচাই না করে বাজছে বলব না।"
            else "The song is not playing yet. I will not say it plays until it is verified."
        }
        if (claimsSent(text) && "send" !in verified) {
            return if (bn) "মেসেজটা পাঠানো হয়নি—যাচাই করা যায়নি, তাই পাঠিয়েছি বলব না।"
            else "The message was not verified as sent, so I will not say it was sent."
        }
        if (claimsOpened(text) && "open_app" !in verified) {
            return if (bn) "অ্যাপটা খুলেছে যাচাই করা যায়নি, তাই খুলে দিয়েছি বলব না।"
            else "The app opening was not verified, so I will not say it was opened."
        }
        if (claimsReminded(text) && "reminder" !in verified) {
            return if (bn) "রিমাইন্ডার সেট হয়েছে যাচাই করা যায়নি, তাই নিশ্চিত বলব না।"
            else "The reminder was not verified, so I will not say it was set."
        }
        if (claimsCalled(text) && "call" !in verified) {
            return if (bn) "কল চালু হয়েছে যাচাই করা যায়নি, তাই কল হয়েছে বলব না।"
            else "The call was not verified as started, so I will not say it connected."
        }
        if (claimsAlarmSet(text) && "alarm" !in verified) {
            return if (bn) "ঘড়ির অ্যাপ অ্যালার্ম সংরক্ষণের নিশ্চিত প্রমাণ দেয়নি।"
            else "The clock app did not confirm that the alarm was saved."
        }
        return text
    }

    /** Only exact, action-specific tool evidence may authorize a success claim. */
    fun verifiedTags(tool: String, result: String): Set<String> {
        val out = HashSet<String>()
        val lines = result.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        val failed = result.trimStart().startsWith("Error", true) ||
            result.trimStart().startsWith("NOT CONFIRMED", true) ||
            result.trimStart().startsWith("The user cancelled", true)
        if (failed) return emptySet()

        // These social-action markers are emitted only by the consolidated phone_control tool.
        // An unrelated tool's screen text must never become proof for a different action.
        if (tool == "phone_control") {
            if (lines.any { it.startsWith("play: done (verified:", true) }) out.add("play")
            if (lines.any { it.startsWith("comment: done (verified:", true) }) out.add("comment")
            if (lines.any { it.startsWith("like: done (verified:", true) }) out.add("like")
            if (lines.any { it.startsWith("subscribe: done (verified:", true) }) out.add("subscribe")
        }

        val verifiedChatSend = tool in setOf("send_message", "send_whatsapp", "universal_message", "screen_find_contact", "phone_control", "routed_message") &&
            result.startsWith("Message sent to '", true) &&
            result.contains("(verified: a new message bubble appeared in the thread).", true)
        val verifiedEmailSend = tool == "compose_email" && result.startsWith("Email sent to ", true) &&
            (result.contains("Gmail showed 'Message sent'.", true) || result.contains("the subject appears in Sent", true))
        if (verifiedChatSend || verifiedEmailSend) out.add("send")

        if (tool == "routed_call" && result.startsWith("Call started to '", true) &&
            result.contains("(verified: the call screen shows Calling/Ringing).", true)) out.add("call")
        if (tool == "set_reminder" && result.startsWith("Reminder set for ", true)) out.add("reminder")
        if (tool == "open_app" && result.startsWith("Opened ", true) &&
            result.contains("(verified: foreground package is ", true)) out.add("open_app")
        return out
    }
}
