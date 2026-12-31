package io.github.gernalix.sveglia

import android.content.Context
import android.text.InputFilter
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.view.View
import android.view.autofill.AutofillManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.password
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.widget.doAfterTextChanged

internal fun passwordInput(context: Context, label: String, onChange: (String) -> Unit): EditText =
    EditText(context).apply {
        id = View.generateViewId()
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_YES
        setAutofillHints(View.AUTOFILL_HINT_PASSWORD)
        isSaveEnabled = false
        setSingleLine(true)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        transformationMethod = PasswordTransformationMethod.getInstance()
        imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        filters = arrayOf(InputFilter.LengthFilter(2048))
        contentDescription = label
        hint = "Compila con il gestore"
        background = null
        doAfterTextChanged { onChange(it?.toString().orEmpty()) }
    }

/**
 * Un segreto alla volta. Ospitare in una finestra FLAG_SECURE. Non usare rememberSaveable
 * per il valore. La chiave apre il selettore Android per il vero EditText.
 */
@Composable
fun SecureCredentialField(label: String, onValueChange: (String) -> Unit, modifier: Modifier = Modifier) {
    var field by remember { mutableStateOf<EditText?>(null) }
    var providerMissing by remember { mutableStateOf(false) }
    val textColor = MaterialTheme.colorScheme.onSurface.toArgb()
    val hint = MaterialTheme.colorScheme.onSurfaceVariant.toArgb()
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.labelLarge)
        Surface(Modifier.fillMaxWidth().padding(top = 8.dp), shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AndroidView(
                    modifier = Modifier.weight(1f).padding(start = 16.dp, top = 10.dp, bottom = 10.dp)
                        .testTag("secure-credential").semantics {
                            contentType = ContentType.Password
                            password()
                        },
                    factory = { context ->
                        passwordInput(context, label, onValueChange).apply {
                            field = this
                            setOnClickListener {
                                context.getSystemService(AutofillManager::class.java)?.takeIf { it.isEnabled }
                                    ?.requestAutofill(this)
                            }
                        }
                    },
                    update = { it.setTextColor(textColor); it.setHintTextColor(hint) },
                    onRelease = { input -> input.text?.clear(); field = null },
                )
                IconButton(onClick = {
                    field?.let { input ->
                        input.requestFocus()
                        val manager = input.context.getSystemService(AutofillManager::class.java)
                        providerMissing = manager?.isEnabled != true
                        if (!providerMissing) input.post { manager?.requestAutofill(input) }
                    }
                }) { Icon(Icons.Outlined.Key, "Apri compilazione automatica") }
            }
        }
        if (providerMissing) Text("Scegli un servizio di compilazione automatica nelle impostazioni Android.",
            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    }
}
