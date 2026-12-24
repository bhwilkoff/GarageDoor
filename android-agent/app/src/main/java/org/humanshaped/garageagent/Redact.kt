package org.humanshaped.garageagent

/**
 * Takes the personal out of Share report, which people paste into a public issue:
 * names, addresses, ids, and any myQ text other than the door's status words.
 */
object Redact {
    private val status = Regex("(open|opening|closed|closing|stopped)( (for|since) [a-z0-9: ]{1,30})?", RegexOption.IGNORE_CASE)

    /** A log entry is one line: Share report masks line by line, so a second line would go through unmasked. */
    fun oneLine(s: String): String = s.replace(lineBreaks, " ")

    private val lineBreaks = Regex("[\\r\\n\\u2028\\u2029]+")

    /** One piece of text from myQ's screen. */
    fun screenText(s: String): String = if (s == "device state icon" || status.matches(s.trim())) s else "…"

    private val afterMarker = Regex("(myQ notification:|myQ shows \\[|Visible text: \\[|No door on the hidden display \\(|New hidden display has no door yet \\(|Still no door \\(|Hidden display has no myQ door \\().*")
    private val hapBody = Regex("( HAP .*?)\\{.*")
    private val quoted = Regex("\"([^\"\n]*)\"")
    private val aliasOnly = Regex("door [A-Z]")
    private val email = Regex("[\\w.+-]+@[\\w-]+(\\.[\\w-]+)+")
    private val ipv4 = Regex("\\b\\d{1,3}(\\.\\d{1,3}){3}\\b")
    private val ipv6 = Regex("([0-9A-Fa-f]{0,4}:){3,}[0-9A-Fa-f]{0,4}(%\\w+)?")
    private val uuid = Regex("\\b[0-9A-Fa-f]{8}(-[0-9A-Fa-f]{4}){3}-[0-9A-Fa-f]{12}\\b")
    private val shortId = Regex("\\b[0-9A-F]{8}\\b")

    fun report(text: String, doorNames: List<String>, setupCode: String): String {
        val names = doorNames.filter { it.isNotBlank() }.distinct().sortedByDescending { it.length }
            .mapIndexed { i, n -> Regex("(?<!\\w)${Regex.escape(n)}(?!\\w)", RegexOption.IGNORE_CASE) to "door ${'A' + i}" }
        return text.lines().joinToString("\n") { line ->
            var l = line.replace(setupCode, "xxx-xx-xxx")
            l = afterMarker.replace(l) { "${it.groupValues[1]} …" }
            l = hapBody.replace(l) { "${it.groupValues[1]}{…}" }
            for ((pattern, alias) in names) l = pattern.replace(l, alias)
            // Quoted text is a name or something myQ showed; a door since renamed or removed has no alias.
            l = quoted.replace(l) { q -> q.groupValues[1].let { if (aliasOnly.matches(it)) q.value else "\"${screenText(it)}\"" } }
            l = email.replace(l, "[email]")
            l = ipv4.replace(l, "[address]")
            l = ipv6.replace(l, "[address]")
            l = uuid.replace(l, "[id]")
            shortId.replace(l, "[id]")
        }
    }
}
