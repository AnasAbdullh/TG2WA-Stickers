package com.tg2wa.stickers.ui.common

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.tg2wa.stickers.R
import com.tg2wa.stickers.domain.model.StickerPack
import com.tg2wa.stickers.reporting.CrashReportManager
import com.tg2wa.stickers.ui.detail.SequentialAddCoordinator
import com.tg2wa.stickers.util.AppLog
import com.tg2wa.stickers.whatsapp.StickerContentProvider
import com.tg2wa.stickers.whatsapp.WhatsAppExportResult
import com.tg2wa.stickers.whatsapp.WhatsAppExporter
import com.tg2wa.stickers.whatsapp.WhatsAppTarget
import com.tg2wa.stickers.whatsapp.WhitelistCheck
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class PendingWhatsAppExport(
    val pack: StickerPack,
    val targets: List<WhatsAppTarget>
)

@Stable
class WhatsAppExportController(
    private val launchInternal: (StickerPack, String?) -> Unit
) {
    fun launchExport(pack: StickerPack, preferredTargetPackage: String? = null) {
        launchInternal(pack, preferredTargetPackage)
    }
}

@Composable
fun rememberWhatsAppExportController(
    onAdded: (StickerPack, String?) -> Unit,
    onCancelled: () -> Unit,
    onWhatsAppNotInstalled: () -> Unit
): WhatsAppExportController {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pendingExport by remember { mutableStateOf<PendingWhatsAppExport?>(null) }
    var lastLaunchedPack by remember { mutableStateOf<StickerPack?>(null) }
    var lastTargetPackage by remember { mutableStateOf<String?>(null) }
    var wasAddedBeforeLaunch by remember { mutableStateOf(false) }
    var validationErrorDialog by remember { mutableStateOf<String?>(null) }

    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val launchedPack = lastLaunchedPack
        val chosenTarget = lastTargetPackage
        val wasAdded = wasAddedBeforeLaunch

        when (val parsed = WhatsAppExporter.parseResult(result.resultCode, result.data)) {
            is WhatsAppExportResult.ValidationError -> {
                AppLog.w(
                    StickerContentProvider.WA_LOG_TAG,
                    "Export result: ValidationError pack=${launchedPack?.identifier} msg=${parsed.message}"
                )
                CrashReportManager.recordDiagnostic("wa: validation_error (${parsed.message.take(80)})")
                validationErrorDialog = parsed.message
                onCancelled()
            }
            is WhatsAppExportResult.Added, is WhatsAppExportResult.Cancelled -> {
                if (launchedPack == null) {
                    onCancelled()
                    return@rememberLauncherForActivityResult
                }
                scope.launch {
                    val isNowWhitelisted = withContext(Dispatchers.IO) {
                        WhitelistCheck.isWhitelisted(context, launchedPack.identifier)
                    }
                    val verified = SequentialAddCoordinator.isVerifiedAdded(
                        resultCode = result.resultCode,
                        wasAlreadyAdded = wasAdded,
                        isNowWhitelisted = isNowWhitelisted
                    )
                    AppLog.d(
                        StickerContentProvider.WA_LOG_TAG,
                        "Export verification pack=${launchedPack.identifier} rc=${result.resultCode} " +
                            "wasAdded=$wasAdded nowWhitelisted=$isNowWhitelisted verified=$verified"
                    )
                    if (verified) {
                        CrashReportManager.recordDiagnostic(
                            "wa: ${if (wasAdded) "updated" else "added"} (target=${chosenTarget ?: "default"})"
                        )
                        onAdded(launchedPack, chosenTarget)
                    } else {
                        CrashReportManager.recordDiagnostic("wa: cancelled")
                        onCancelled()
                    }
                }
            }
        }
    }

    fun launchForPackage(pack: StickerPack, targetPackage: String?) {
        lastLaunchedPack = pack
        lastTargetPackage = targetPackage
        wasAddedBeforeLaunch = pack.isAddedToWhatsApp
        val intent = WhatsAppExporter.createExportIntent(context, pack, targetPackage)
        try {
            launcher.launch(intent)
        } catch (_: ActivityNotFoundException) {
            onCancelled()
            onWhatsAppNotInstalled()
        }
    }

    WhatsAppTargetChooserDialog(
        pending = pendingExport,
        onSelectTarget = { pack, target ->
            pendingExport = null
            launchForPackage(pack, target.packageName)
        },
        onDismiss = {
            pendingExport = null
            onCancelled()
        }
    )

    validationErrorDialog?.let { errorMsg ->
        AlertDialog(
            onDismissRequest = { validationErrorDialog = null },
            title = { Text(stringResource(R.string.whatsapp_validation_error_title)) },
            text = { Text(errorMsg) },
            confirmButton = {
                Button(onClick = { validationErrorDialog = null }) {
                    Text(stringResource(R.string.action_ok))
                }
            }
        )
    }

    return remember(context, scope) {
        WhatsAppExportController { pack, preferredTargetPackage ->
            scope.launch {
                val targets = withContext(Dispatchers.IO) {
                    WhitelistCheck.getAvailableTargets(context, pack.identifier)
                }
                val preferred = preferredTargetPackage?.let { pkg ->
                    targets.firstOrNull { it.packageName == pkg }
                }
                when {
                    targets.isEmpty() -> {
                        onCancelled()
                        onWhatsAppNotInstalled()
                    }
                    preferred != null -> launchForPackage(pack, preferred.packageName)
                    targets.size == 1 -> launchForPackage(pack, targets.first().packageName)
                    else -> pendingExport = PendingWhatsAppExport(pack = pack, targets = targets)
                }
            }
        }
    }
}

@Composable
fun WhatsAppTargetChooserDialog(
    pending: PendingWhatsAppExport?,
    onSelectTarget: (StickerPack, WhatsAppTarget) -> Unit,
    onDismiss: () -> Unit
) {
    if (pending == null) return

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.choose_whatsapp_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                pending.targets.forEach { target ->
                    val label = if (target.isBusiness) {
                        stringResource(R.string.whatsapp_business_name)
                    } else {
                        stringResource(R.string.whatsapp_consumer_name)
                    }
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelectTarget(pending.pack, target) },
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceContainer
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.bodyLarge
                            )
                            if (target.isWhitelisted) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.CheckCircle,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                    Text(
                                        text = stringResource(R.string.whatsapp_target_added_suffix),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}
