@file:Suppress("FunctionNaming")

package com.neochat.app.ui.chat

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.neochat.app.R
import com.neochat.app.ui.theme.Space

/** 脱敏后的原始响应：只在用户点 `view_raw` 时出现。 */
@Composable
public fun RawErrorDialog(raw: String, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.error_raw_title)) },
        text = {
            SelectionContainer {
                Text(text = raw, modifier = Modifier.padding(vertical = Space.sm))
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.error_close)) }
        },
    )
}
