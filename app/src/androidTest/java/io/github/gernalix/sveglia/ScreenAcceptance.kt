package io.github.gernalix.sveglia

import android.text.method.PasswordTransformationMethod
import android.view.View
import android.view.WindowManager
import android.view.autofill.AutofillValue
import android.widget.EditText
import androidx.activity.ComponentActivity
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Visualizza esclusivamente dati costruiti nel test. Non legge lo storico né il gestore dell'utente. */
@RunWith(AndroidJUnit4::class)
class ScreenAcceptance {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun historyFilters() {
        assumeTrue(compose.activity.packageName == "io.github.gernalix.sveglia.qa")
        val today = LocalDate.now()
        fun record(id: String, date: LocalDate, device: String, outcome: String, rule: Boolean) = Past(
            id, id, date.atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(),
            id, if (rule) "rule" else "manual", null, if (rule) "qa" else null, device, outcome,
            ruleName = if (rule) "Regola prova" else null,
        )
        val data = Snapshot(devices = listOf(DeviceRow(PHONE, "Telefono"), DeviceRow(DESKTOP, "Fedora")),
            history = listOf(
                record("Prima", today, PHONE, "stopped", false),
                record("Seconda", today.minusDays(1), DESKTOP, "missed", false),
                record("Terza", today, DESKTOP, "stopped", true),
            ))
        val repo = Repository.get(compose.activity)
        compose.setContent {
            val scope = rememberCoroutineScope()
            val ui = remember { Ui(repo, scope) }
            EverywhereTheme { HistoryPage(ui, data) }
        }
        val list = compose.onNode(hasScrollToIndexAction())
        fun show(label: String) {
            val result = hasText(label) and !hasSetTextAction()
            list.performScrollToNode(result)
            compose.onNode(result).assertIsDisplayed()
        }
        fun tap(label: String) {
            list.performScrollToNode(hasText(label))
            compose.onNodeWithText(label).performClick()
        }
        fun search(text: String) {
            list.performScrollToIndex(0)
            compose.onNode(hasSetTextAction()).performTextReplacement(text)
        }
        show("Prima")
        search("seconda")
        show("Seconda")
        tap("Filtri")
        tap(today.format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ITALY)))
        onView(withId(android.R.id.button1)).perform(click())
        show("Nessun risultato")
        tap("Azzera filtri")
        tap("Fedora")
        tap("Mancata")
        show("Seconda")
        tap("Regola prova")
        show("Nessun risultato")
        tap("Mancata")
        show("Terza")
        tap("Telefono")
        show("Nessun risultato")
        tap("Azzera filtri")
        search("manuale")
        show("Prima")
        show("Seconda")
        search("Terza")
        show("Terza")
    }

    @Test fun syntheticAutofillForEveryField() {
        val activity = compose.activity
        assumeTrue(activity.packageName == "io.github.gernalix.sveglia.qa")
        val current = mutableStateOf(Secret.BACKEND)
        var delivered = ""
        compose.runOnIdle { activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) }
        compose.setContent {
            EverywhereTheme {
                key(current.value) { SecureCredentialField(current.value.label, { delivered = it }) }
            }
        }
        for (secret in Secret.entries) {
            compose.runOnIdle { current.value = secret }
            compose.waitForIdle()
            val marker = freshId()
            compose.runOnIdle {
                val input = checkNotNull(activity.findViewById<EditText>(R.id.password))
                check(input.contentDescription == secret.label && input.text.isEmpty())
                check(!input.isSaveEnabled && input.autofillHints?.contains(View.AUTOFILL_HINT_PASSWORD) == true)
                val mask = input.transformationMethod
                check(mask is PasswordTransformationMethod)
                input.autofill(AutofillValue.forText(marker))
                check(delivered == marker && input.text.toString() == marker)
                check(!checkNotNull(mask.getTransformation(input.text, input)).contains(marker))
            }
            compose.onNodeWithText("Compilato dal gestore", substring = true).assertIsDisplayed()
            compose.runOnIdle { checkNotNull(activity.findViewById<EditText>(R.id.password)).text.clear() }
            compose.onNodeWithText("Compilato dal gestore", substring = true).assertDoesNotExist()
        }
    }
}
