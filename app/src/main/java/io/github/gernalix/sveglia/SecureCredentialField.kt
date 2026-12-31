package io.github.gernalix.sveglia

import android.content.Context
import android.os.Build
import android.text.InputFilter
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.view.View
import android.view.autofill.AutofillManager
import android.view.autofill.AutofillValue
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
import androidx.compose.material3.TextButton
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetPasswordOption
import androidx.credentials.PasswordCredential
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import kotlinx.coroutines.launch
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

internal fun passwordInput(
    context: Context, label: String, onFilled: () -> Unit = {}, onChange: (String) -> Unit,
): EditText = object : EditText(context) {
        override fun autofill(value: AutofillValue) {
            super.autofill(value)
            if (value.isText && !text.isNullOrEmpty() && android.text.TextUtils.equals(text, value.textValue)) onFilled()
        }
    }.apply {
        id = R.id.password
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_YES
        setAutofillHints(View.AUTOFILL_HINT_PASSWORD)
        isSaveEnabled = false
        setSingleLine(true)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        transformationMethod = PasswordTransformationMethod.getInstance()
        imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        filters = arrayOf(InputFilter.LengthFilter(2048))
        contentDescription = label
        hint = "Password o token"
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
    var noSuggestions by remember { mutableStateOf(false) }
    var noAssociatedLogin by remember { mutableStateOf(false) }
    var looking by remember { mutableStateOf(false) }
    var supplied by remember { mutableStateOf(false) }
    val deliver by androidx.compose.runtime.rememberUpdatedState(onValueChange)
    val scope = rememberCoroutineScope()
    DisposableEffect(field) {
        val target = field
        val provider = target?.context?.getSystemService(AutofillManager::class.java)
        val listener = object : AutofillManager.AutofillCallback() {
            override fun onAutofillEvent(view: View, event: Int) {
                if (view == target) noSuggestions = event == EVENT_INPUT_UNAVAILABLE
            }
        }
        provider?.registerCallback(listener)
        onDispose { provider?.unregisterCallback(listener) }
    }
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
                        passwordInput(context, label, onFilled = {
                            supplied = true
                            noSuggestions = false
                            noAssociatedLogin = false
                        }) { value ->
                            supplied = false
                            deliver(value)
                        }.apply {
                            field = this
                            // Il focus apre la sessione standard. Un secondo avvio nello stesso
                            // tocco può interrompere la risposta del provider sulla tastiera.
                            setOnClickListener {
                                providerMissing = context.getSystemService(AutofillManager::class.java)?.isEnabled != true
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
        if (Build.VERSION.SDK_INT >= 34) {
            TextButton(enabled = field != null && !looking, onClick = {
                val input = field ?: return@TextButton
                val host = input.context
                noAssociatedLogin = false
                looking = true
                scope.launch {
                    try {
                        val response = CredentialManager.create(host).getCredential(
                            host, GetCredentialRequest(listOf(GetPasswordOption()))
                        )
                        val credential = response.credential as? PasswordCredential
                        if (credential != null && input === field && input.isAttachedToWindow) {
                            input.setText(credential.password)
                            input.setSelection(input.length())
                            supplied = input.length() > 0
                            noSuggestions = false
                        }
                    } catch (_: GetCredentialCancellationException) {
                        // La chiusura del selettore lascia invariato il campo.
                    } catch (_: NoCredentialException) {
                        noAssociatedLogin = true
                    } catch (_: GetCredentialException) {
                        noSuggestions = true
                    } catch (_: RuntimeException) {
                        noSuggestions = true
                    } finally {
                        looking = false
                    }
                }
            }) { Text("Cerca negli accessi associati") }
        }
        if (supplied) Text("Compilato dal gestore. Conferma per salvare nell’app.",
            color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium)
        else if (noAssociatedLogin) Text("Nessuna password associata a questa app. Prova la chiave per cercare un’altra voce con Autofill.",
            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        else if (noSuggestions) Text("Nessun suggerimento disponibile. Verifica nel gestore i suggerimenti per la tastiera o il menu a discesa e l’associazione con questa app.",
            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        if (providerMissing) Text("Scegli un servizio di compilazione automatica nelle impostazioni Android.",
            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    }
}
