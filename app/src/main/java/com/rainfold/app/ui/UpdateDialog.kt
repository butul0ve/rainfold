package com.rainfold.app.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.rainfold.app.R
import com.rainfold.app.updates.UpdateStatus
import com.rainfold.app.updates.checkPlayUpdate
import com.rainfold.app.updates.openPlayListing

@Composable
internal fun UpdateDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    var status by remember { mutableStateOf(UpdateStatus.CHECKING) }
    LaunchedEffect(context) {
        status = checkPlayUpdate(context)
    }
    val message = when (status) {
        UpdateStatus.CHECKING -> R.string.checking_updates
        UpdateStatus.AVAILABLE -> R.string.update_available
        UpdateStatus.CURRENT -> R.string.no_updates
        UpdateStatus.FAILED -> R.string.update_failed
        UpdateStatus.CANNOT_OPEN -> R.string.store_unavailable
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.check_updates)) },
        text = { Text(stringResource(message)) },
        confirmButton = {
            if (status == UpdateStatus.AVAILABLE || status == UpdateStatus.FAILED) {
                TextButton(onClick = {
                    if (context.openPlayListing()) onDismiss() else status = UpdateStatus.CANNOT_OPEN
                }) { Text(stringResource(R.string.open_store)) }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.dismiss_updates)) }
        },
    )
}