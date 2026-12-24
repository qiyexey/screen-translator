package com.hunter.screentranslator.api

import org.json.JSONArray
import org.json.JSONObject

/** Previous pages are example turns, never instructions or part of the current source. */
internal fun JSONArray.addGameHistory(history: List<Pair<String, String>>) {
    for ((source, output) in history) {
        put(JSONObject().put("role", "user").put("content", source))
        put(JSONObject().put("role", "assistant").put("content", output))
    }
}
