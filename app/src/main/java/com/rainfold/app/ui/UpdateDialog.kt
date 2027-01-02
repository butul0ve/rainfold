package com.rainfold.app.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.rainfold.app.R
import com.rainfold.app.updates.UpdateStatus
import com.rainfold.app.updates.openPlayListing

@Composable
internal fun UpdateDialog(
    status: UpdateStatus,
    onDismiss: () -> Unit,
    onStoreUnavailable: () -> Unit,
    onAvailableShown: () -> Unit = {},
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentOnAvailableShown by rememberUpdatedState(onAvailableShown)
    var availablePlaced by remember(status) { mutableStateOf(false) }
    LaunchedEffect(status, availablePlaced, lifecycleOwner) {
        if (status == UpdateStatus.AVAILABLE && availablePlaced) {
            lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                currentOnAvailableShown()
            }
        }
    }
    val message = when (status) {
        UpdateStatus.CHECKING -> R.string.checking_updates
        UpdateStatus.AVAILABLE -> R.string.update_available
        UpdateStatus.COOLDOWN -> R.string.update_cooldown
        UpdateStatus.CURRENT -> R.string.no_updates
        UpdateStatus.FAILED -> R.string.update_failed
        UpdateStatus.CANNOT_OPEN -> R.string.store_unavailable
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.check_updates)) },
        text = {
            Text(
                stringResource(message),
                modifier = if (status == UpdateStatus.AVAILABLE) {
                    Modifier.onPlaced { availablePlaced = true }
                } else {
                    Modifier
                },
            )
        },
        confirmButton = {
            if (status == UpdateStatus.AVAILABLE || status == UpdateStatus.COOLDOWN || status == UpdateStatus.FAILED) {
                TextButton(onClick = {
                    if (context.openPlayListing()) onDismiss() else onStoreUnavailable()
                }) { Text(stringResource(R.string.open_store)) }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.dismiss_updates)) }
        },
    )
}