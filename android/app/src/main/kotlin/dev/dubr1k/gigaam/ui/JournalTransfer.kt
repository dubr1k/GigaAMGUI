package dev.dubr1k.gigaam.ui

import android.app.Application
import android.content.ActivityNotFoundException
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewModelScope
import dev.dubr1k.gigaam.R

internal class JournalTransferViewModel(application: Application) : AndroidViewModel(application) {
    val controller = JournalTransferController(application, viewModelScope)
}

/**
 * The picker registration stays with Compose; pending data and work stay in a
 * ViewModel. Recomposition/rotation never loses the chosen rows while the
 * ACTION_CREATE_DOCUMENT picker is open.
 */
@Composable
internal fun rememberJournalTransfer(): (JournalAction, JournalSelection) -> Unit {
    val context = LocalContext.current
    val model: JournalTransferViewModel = viewModel()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        model.controller.onDestination(uri)
    }
    LaunchedEffect(model, picker, context) {
        model.controller.events.collect { event ->
            when (event) {
                is JournalTransferEvent.Share -> try {
                    context.startActivity(event.chooser)
                } catch (_: ActivityNotFoundException) {
                    Toast.makeText(context, R.string.journal_transfer_unavailable, Toast.LENGTH_LONG).show()
                }
                is JournalTransferEvent.CreateArchive -> try {
                    picker.launch(event.suggestedName)
                } catch (_: ActivityNotFoundException) {
                    model.controller.onDestination(null)
                    Toast.makeText(context, R.string.journal_transfer_unavailable, Toast.LENGTH_LONG).show()
                }
                is JournalTransferEvent.Notice ->
                    Toast.makeText(context, event.message, Toast.LENGTH_LONG).show()
            }
        }
    }
    return remember(model) { { action: JournalAction, selection: JournalSelection -> model.controller.onAction(action, selection) } }
}
