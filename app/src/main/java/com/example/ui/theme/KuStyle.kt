package com.example.ui.theme

import androidx.compose.ui.graphics.Color

enum class KuStyle(
    val id: String,
    val label: String,
    val swatchStart: Color,
    val swatchEnd: Color
) {
    DEFAULT(
        id = "DEFAULT",
        label = "Black (Default)",
        swatchStart = Color(0xFF141A2A),
        swatchEnd = Color(0xFF6525F5)
    ),
    COLOURFUL(
        id = "COLOURFUL",
        label = "Colourful",
        swatchStart = Color(0xFF6525F5),
        swatchEnd = Color(0xFFFF4D9D)
    ),
    FRESH(
        id = "FRESH",
        label = "Fresh",
        swatchStart = Color(0xFF6A2FB4),
        swatchEnd = Color(0xFFF2127F)
    );

    companion object {
        fun fromString(raw: String?): KuStyle =
            entries.firstOrNull { it.id.equals(raw, ignoreCase = true) } ?: DEFAULT
    }
}
