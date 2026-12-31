package io.github.gernalix.sveglia

import android.content.Context
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** Suite per un dispositivo autorizzato. Non legge né sostituisce credenziali esistenti. */
@RunWith(AndroidJUnit4::class)
class DeviceChecks {
    @get:Rule val compose = createComposeRule()

    @Test fun protectedRoundTrip() {
        val vault = Credentials(ApplicationProvider.getApplicationContext<Context>())
        val plaintext = UUID.randomUUID().toString()
        val encrypted = vault.seal("device-test", plaintext)
        assertFalse(encrypted.contains(plaintext))
        assertEquals(plaintext, vault.open("device-test", encrypted))
        assertFalse(runCatching { vault.open("unrelated", encrypted) }.isSuccess)
    }

    @Test fun composeSemantics() {
        compose.setContent { EverywhereTheme { SecureCredentialField("Valore di prova", {}) } }
        compose.onNodeWithTag("secure-credential", useUnmergedTree = true)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentType, ContentType.Password))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
    }
}
