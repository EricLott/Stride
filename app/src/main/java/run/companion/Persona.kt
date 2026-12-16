package run.companion

import java.util.UUID

enum class PersonaStyle(val label: String, val example: String, val guidance: String) {
    Relaxed("Laid-back", "No rush. What feels doable today?",
        "Use an easy conversational tone. Leave room for silence. Offer one low-pressure option and celebrate consistency."),
    Steady("Steady", "Start easy. We'll check the pace in a minute.",
        "Be calm and precise. Set a realistic pace, explain one useful observation and offer a concrete next step."),
    Upbeat("Upbeat", "Nice work. Ready for one more small win?",
        "Be warm and lively. Celebrate a specific effort, keep encouragement fresh and suggest a small next win."),
    Intense("Intense", "Pick a target. Commit to the next step.",
        "Be direct, energetic and concise. Challenge the runner with an agreed, measurable next action. Respect rest, pain, limits and requests to ease off. Never shame or push through distress."),
    Quiet("Quiet", "On pace.",
        "Keep each cue short. Speak sparingly and let the runner lead. Respond clearly when asked.")
}

private const val PERSONA_KEY = "Persona"
private val builtInStyles = mapOf("River" to PersonaStyle.Steady, "Scout" to PersonaStyle.Upbeat,
    RD_PROFILE to PersonaStyle.Quiet, "Cedar" to PersonaStyle.Relaxed, "Blaze" to PersonaStyle.Intense)
private val customId = Regex("""custom:[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}""")
internal fun isPersonaId(id: String) = id in builtInStyles || customId.matches(id)

internal fun validPersonaName(name: String): Boolean = name.length in 1..24 && name == name.trim() &&
    name.first().isLetterOrDigit() && name.all { it.isLetterOrDigit() || it in " -'’" } &&
    (builtInStyles.keys + listOf("All", "App")).none { name.equals(it, ignoreCase = true) }

data class Persona(val id: String, val name: String, val style: PersonaStyle) {
    val custom get() = customId.matches(id)
    val instructions get() = "Your companion name is '$name'. ${style.guidance}"

    init {
        require(if (custom) validPersonaName(name) else id == name && id in builtInStyles)
    }

    companion object {
        fun create(name: String, style: PersonaStyle) = Persona("custom:${UUID.randomUUID()}", name.trim(), style)
    }
}

private fun Setting.asPersona(): Persona? {
    if (name != PERSONA_KEY || !isPersonaId(owner)) return null
    val style = PersonaStyle.entries.find { it.name == value.substringBefore('|') } ?: return null
    val label = value.substringAfter('|', "")
    return try { Persona(owner, label, style) } catch (_: IllegalArgumentException) { null }
}

internal fun List<Setting>.customPersonas() = mapNotNull { it.asPersona() }.filter { it.custom }.sortedBy { it.name.lowercase() }
internal fun List<Setting>.persona(profile: String): Persona =
    firstOrNull { it.owner == profile && it.name == PERSONA_KEY }?.asPersona()
        ?: builtInStyles[profile]?.let { Persona(profile, profile, it) }
        ?: Persona("River", "River", PersonaStyle.Steady)

// The Store transaction also protects name uniqueness and rejects stale edits.
internal suspend fun Store.writePersona(profile: String, old: Persona?, next: Persona): Boolean {
    if (!isPersonaId(profile) || !isActiveProfile(profile)) return false
    val rows = personaRows()
    if (old == null) {
        if (!next.custom || rows.any { it.owner == next.id }) return false
    } else if (profile != next.id || old.id != next.id || rows.persona(profile) != old) return false
    if (rows.customPersonas().any { it.id != next.id && it.name.equals(next.name, true) }) return false
    save(Setting(next.id, PERSONA_KEY, "${next.style.name}|${next.name}"))
    return true
}
