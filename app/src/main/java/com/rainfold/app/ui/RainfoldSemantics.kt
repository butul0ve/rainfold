package com.rainfold.app.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString

internal fun Modifier.labeledProgress(label: String, value: String): Modifier = semantics {
    // Compose can expose a content description on a separate node. Keep the name on the range control.
    text = AnnotatedString(label)
    stateDescription = value
}