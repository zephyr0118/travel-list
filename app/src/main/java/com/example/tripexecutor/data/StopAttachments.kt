package com.example.tripexecutor.data

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Only user-selected, persistable content URIs. Never mixed with public search or map input. */
internal fun ItemEntity.attachments(): List<String> =
    notePhotos?.let { runCatching { decodePhotos(it) }.getOrNull() }.orEmpty()

internal fun decodePhotos(encoded: String): List<String> =
    Json.decodeFromString<List<String>>(encoded).also { photos ->
        require(photos.size <= 5 && photos.distinct().size == photos.size &&
            photos.all { it.startsWith("content://") && it.length <= 2048 && '\n' !in it }) { "请重新选择有效的本地照片" }
    }

internal fun List<String>.asPhotos(): String? =
    distinct().takeIf { it.isNotEmpty() }?.let { Json.encodeToString(it).also(::decodePhotos) }
