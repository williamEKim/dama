package dev.wkim.dama.core

import org.json.JSONArray
import org.json.JSONObject

// 안드로이드의 optString은 JSON null을 "null" 글자로 돌려준다.
internal fun JSONObject.text(key: String): String? =
    if (isNull(key)) null else optString(key).trim().ifEmpty { null }

internal fun JSONObject.number(key: String): Double? =
    if (isNull(key)) null else optDouble(key).takeIf { !it.isNaN() && it > 0 }

internal fun JSONObject.names(key: String): String? =
    optJSONArray(key)?.let { a -> (0 until a.length()).joinToString(", ") { a.optString(it) } }?.ifEmpty { null }

internal fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
