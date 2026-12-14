package com.past9.phoneaos

import com.past9.phoneaos.ui.Secrets
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fix 1, the vault password that came out altered: nothing that is a secret is put through the markdown pass.
 *
 * The phone has no Vault screen, so a password reaches Ayanda as chat text or card text, and every one of those is
 * drawn by the markdown renderer. A password carrying * or a backtick or _ used to lose those marks to styling, a
 * leading "- " lost its dash to a bullet, an "a@b" became a mail link, and the whole message was trimmed. This is the
 * test that a value like that is recognised as a secret and drawn verbatim instead.
 */
class SecretsTest {
    private val brace = "{" + "{"
    private val close = "}" + "}"

    /** The values he will copy: upper and lower case, digits, the ambiguous shapes, and symbols that markdown eats. */
    private val passwords = listOf(
        "Pa*ss_w0rd`1",
        "ab_cd_ef",
        "-Secret-",
        "user@host",
        "Il1O0rn" + "m",                    // the shapes a typeface can confuse, as one token
        "}" + "H7#k*]p1lO0Il1-{rn_" + "m",  // mixed, with brackets and braces
        "correct-horse-battery-staple-2O26!",
        "A" + "x9*_`".repeat(40) + "Z",     // very long, so nothing may truncate it
    )

    @Test fun everyPasswordIsRecognisedAsSecretText() {
        passwords.forEach { p ->
            assertTrue("not recognised as secret: " + p, Secrets.looks(p))
        }
    }

    @Test fun aLabelledValueIsSecretEvenWhenItIsAPlainWord() {
        assertTrue(Secrets.looks("Password: sunflower"))
        assertTrue(Secrets.looks("token = ab12cd34"))
        assertTrue(Secrets.looks("Your PIN is 4471"))
        assertTrue(Secrets.looks("API key: sk-live-9f2b"))
    }

    @Test fun aVaultPlaceholderIsAlwaysSecret() {
        assertTrue(Secrets.looks("[vault:vercel-recovery-past952.token]"))
        assertTrue(Secrets.looks("the value is " + brace + "vault:github.username" + close + " here"))
    }

    @Test fun ordinaryTalkIsNotSecret() {
        listOf(
            "Good morning, Ayanda",
            "The build is green and the release is ready",
            "0.15.115",
            "https://pl.strategyedge.co.za/reports",
            "Hina",
            "R2,850,000",
            "Tomorrow at 10:00",
        ).forEach { assertFalse("wrongly flagged as secret: " + it, Secrets.looks(it)) }
    }

    @Test fun aMessageIsOnlyWholeSecretWhenEveryLineIs() {
        assertTrue(Secrets.whole("Pa*ss_w0rd`1"))
        assertTrue(Secrets.whole("token = ab12cd34\nsecret: 99x*_y"))
        assertFalse(Secrets.whole("Here is the login\nPa*ss_w0rd`1"))
    }
}
