package com.dev.nagi.data.json

import kotlinx.serialization.json.Json

object NagiJson {
    val Lenient: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
        coerceInputValues = true
    }

    val Pretty: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
        prettyPrint = true
    }
}
