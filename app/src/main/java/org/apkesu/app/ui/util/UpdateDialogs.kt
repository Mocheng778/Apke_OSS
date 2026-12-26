package org.apkesu.app.ui.util

import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import icu.nullptr.hidemyapplist.data.UpdateInfo
import org.apkesu.app.R

fun showUpdateInfoDialog(
    context: Context,
    updateInfo: UpdateInfo,
    onDismiss: (() -> Unit)? = null,
) {
    MaterialAlertDialogBuilder(context)
        .setCancelable(false)
        .setTitle(context.getString(R.string.home_new_update, updateInfo.versionName))
        .setMessage(updateInfo.content)
        .setPositiveButton(R.string.settings_check_update_download) { _, _ ->
            runCatching {
                context.startActivity(Intent(Intent.ACTION_VIEW, updateInfo.downloadUrl.toUri()))
            }
        }
        .setNegativeButton(android.R.string.cancel, null)
        .setOnDismissListener { onDismiss?.invoke() }
        .show()
}
