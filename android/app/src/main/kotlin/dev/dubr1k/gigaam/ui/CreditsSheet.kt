package dev.dubr1k.gigaam.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.dubr1k.gigaam.R

/** Адреса лицензий и исходников: их видно в интерфейсе и можно открыть. */
const val CREDITS_PROJECT_URL = "https://github.com/dubr1k/GigaAMGUI"
const val CREDITS_DISTRIBUTION_URL =
    "https://github.com/dubr1k/GigaAMGUI/blob/main/licenses/TinyASR-distribution.md"
const val CREDITS_LICENSES_URL = "https://github.com/dubr1k/GigaAMGUI/tree/main/licenses"
const val CREDITS_TINYASR_URL = "https://github.com/dkaraush/tinyasr"
const val CREDITS_TINYLID_URL = "https://github.com/dkaraush/tinylid"
const val CREDITS_GIGAAM_URL = "https://github.com/salute-developers/GigaAM"

private fun openUrl(context: Context, url: String) {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}

/**
 * Лицензии и источники: GigaAM GUI (MIT), сборка с TinyASR/TinyLID (GPLv3),
 * TinyASR, TinyLID и GigaAM. Каждая строка ведёт в браузер, адрес напечатан
 * рядом с подписью — его можно прочитать и без перехода.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreditsSheet(
    onDismiss: () -> Unit,
    onOpenUrl: ((String) -> Unit)? = null,
) {
    val context = LocalContext.current
    val open: (String) -> Unit = onOpenUrl ?: { url: String -> openUrl(context, url) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 20.dp),
        ) {
            Text(
                text = stringResource(R.string.credits_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier
                    .padding(horizontal = 20.dp, vertical = 4.dp)
                    .semantics { heading() },
            )
            Text(
                text = stringResource(R.string.credits_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
            HorizontalDivider(modifier = Modifier.padding(top = 8.dp))

            CreditsLink(R.string.credits_project_label, CREDITS_PROJECT_URL, open)
            CreditsLink(R.string.credits_build_label, CREDITS_DISTRIBUTION_URL, open)
            CreditsLink(R.string.credits_licenses_label, CREDITS_LICENSES_URL, open)
            CreditsLink(R.string.credits_tinyasr_label, CREDITS_TINYASR_URL, open)
            CreditsLink(R.string.credits_tinylid_label, CREDITS_TINYLID_URL, open)
            CreditsLink(R.string.credits_gigaam_label, CREDITS_GIGAAM_URL, open)

            HorizontalDivider(modifier = Modifier.padding(top = 4.dp))
            Text(
                text = stringResource(R.string.credits_gigaam_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
            )
        }
    }
}

@Composable
private fun CreditsLink(labelRes: Int, url: String, onOpen: (String) -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            // Весь блок — одна кнопка для диктора: подпись и адрес читаются вместе.
            .clickable(role = Role.Button) { onOpen(url) }
            .padding(horizontal = 20.dp, vertical = 10.dp),
    ) {
        Text(
            text = stringResource(labelRes),
            style = MaterialTheme.typography.bodyLarge,
        )
        Text(
            text = url,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}
