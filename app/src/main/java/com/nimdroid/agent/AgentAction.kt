package com.nimdroid.agent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/** One action from the vision model. Coordinates are 0..1000 relative to the screenshot. */
data class AgentAction(
    val type: String,
    val x: Int = -1,
    val y: Int = -1,
    val x2: Int = -1,
    val y2: Int = -1,
    val durationMs: Int = 300,
    val direction: String = "down",
    val amount: Int = 1,
    val text: String = "",
    val key: String = "",
    val ms: Int = 600,
    val say: String = ""
) {
    fun describe(): String = when (type) {
        "tap" -> "tap $x,$y"
        "swipe" -> "swipe $x,$y -> $x2,$y2"
        "scroll" -> "scroll $direction"
        "type" -> "type \"${text.take(40)}\""
        "key" -> "key $key"
        "wait" -> "wait $ms ms"
        "done" -> "done"
        else -> type
    }

    companion object {
        private val allowed = setOf("tap", "swipe", "scroll", "type", "key", "wait", "done")

        fun fromJson(obj: JsonObject): AgentAction? {
            val action = (obj["action"] as? JsonPrimitive)?.contentOrNull?.lowercase()?.trim() ?: return null
            if (action !in allowed) return null
            fun int(name: String, def: Int = -1) = (obj[name] as? JsonPrimitive)?.intOrNull ?: def
            fun str(name: String, def: String = "") = (obj[name] as? JsonPrimitive)?.contentOrNull ?: def

            val parsed = AgentAction(
                type = action,
                x = int("x"),
                y = int("y"),
                x2 = int("x2"),
                y2 = int("y2"),
                durationMs = int("durationMs", 300),
                direction = str("direction", "down"),
                amount = int("amount", 1),
                text = str("text"),
                key = str("key", str("name")),
                ms = int("ms", 600),
                say = str("say")
            )
            return when (parsed.type) {
                "tap" -> parsed.takeIf { it.x in 0..1000 && it.y in 0..1000 }
                "swipe" -> parsed.takeIf {
                    it.x in 0..1000 && it.y in 0..1000 && it.x2 in 0..1000 && it.y2 in 0..1000
                }
                "type" -> parsed.takeIf { it.text.isNotBlank() }
                "key" -> parsed.takeIf { it.key.lowercase() in setOf("back", "home", "recents") }
                "scroll" -> parsed.takeIf { it.direction.lowercase() in setOf("up", "down", "left", "right") }
                else -> parsed
            }
        }
    }
}
