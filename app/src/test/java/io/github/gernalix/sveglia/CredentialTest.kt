package io.github.gernalix.sveglia

import android.text.method.PasswordTransformationMethod
import android.view.View
import android.view.autofill.AutofillValue
import androidx.test.core.app.ApplicationProvider
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class CredentialTest {
    @Test fun maskedAutofill() {
        var received = ""
        var filled = 0
        val field = passwordInput(ApplicationProvider.getApplicationContext(), "Prova", onFilled = { filled++ }) { received = it }
        assertTrue(View.AUTOFILL_HINT_PASSWORD in field.autofillHints!!)
        assertFalse(View.AUTOFILL_HINT_USERNAME in field.autofillHints!!)
        assertEquals(View.IMPORTANT_FOR_AUTOFILL_YES, field.importantForAutofill)
        assertTrue(field.transformationMethod is PasswordTransformationMethod)
        assertFalse(field.isSaveEnabled)
        field.setText("typed")
        assertEquals(0, filled)
        field.autofill(AutofillValue.forText("synthetic-value"))
        assertEquals(1, filled)
        assertEquals("synthetic-value", received)
    }
}
