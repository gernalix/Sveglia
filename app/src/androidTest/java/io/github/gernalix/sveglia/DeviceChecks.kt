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
        val context = ApplicationProvider.getApplicationContext<Context>()
        if (context.packageName.endsWith(".qa") && !vault.has(Secret.BACKEND)) {
            try {
                vault.put(Secret.BACKEND, plaintext)
                assertEquals(plaintext, vault.read(Secret.BACKEND))
                val prefs = context.getSharedPreferences("private-values", Context.MODE_PRIVATE)
                assertFalse(prefs.all.values.any { it.toString().contains(plaintext) })
                val db = context.getDatabasePath("sveglia.db")
                for (suffix in listOf("", "-wal", "-shm")) {
                    val file = java.io.File(db.path + suffix)
                    if (file.isFile) assertFalse(file.readText(Charsets.ISO_8859_1).contains(plaintext))
                }
            } finally { vault.remove(Secret.BACKEND) }
        }
    }

    @Test fun composeSemantics() {
        compose.setContent { EverywhereTheme { SecureCredentialField("Valore di prova", {}) } }
        compose.onNodeWithTag("secure-credential", useUnmergedTree = true)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentType, ContentType.Password))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
    }
}
