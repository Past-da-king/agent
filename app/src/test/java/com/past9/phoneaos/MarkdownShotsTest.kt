package com.past9.phoneaos

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import com.past9.phoneaos.ui.Markdown
import com.past9.phoneaos.ui.Verbatim
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * What an agent's reply looks like now, at 390 wide, light and dark: a fenced code block with its language and Copy,
 * inline code, headings, nested lists, a quote, a rule, a link with its domain, a table that scrolls, and a password
 * drawn verbatim. PNGs land in app/build/design/markdown-*.png.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class MarkdownShotsTest(private val dark: Boolean) {
    companion object {
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun params() = listOf(arrayOf<Any>(false), arrayOf<Any>(true))

        const val RICH = """## Release check

The build is **green** and `strat audit verify` passes. Read [the dashboard](https://pl.strategyedge.co.za/reports) before you ship.

- Two blockers closed
  - the quote stamp
  - the tender pack
- One left
  1. the signature line
  2. the CSD number

> Nothing goes out before he signs it.

---

```kotlin
fun main() {
    println("hello, Ayanda")   // two  spaces  kept
}
```

| Item | Cost | State |
|---|---|---|
| Domain | R 250 | paid |
| Host | R 1 200 | due |
| Mail | R 0 | free |

Your Cosmiprint password is Pa*ss_w0rd`1 and the token is ab_cd_ef."""
    }

    @get:Rule val rule = createComposeRule()

    @Test fun richMessage() {
        rule.setContent {
            AppTheme(dark = dark) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) { Markdown(RICH) }
                }
            }
        }
        rule.waitForIdle()
        rule.onRoot().captureRoboImage(File("build/design/markdown-${if (dark) "dark" else "light"}.png").path)
    }

    @Test fun aPasswordDrawnVerbatim() {
        rule.setContent {
            AppTheme(dark = dark) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    Column(Modifier.padding(16.dp)) {
                        Markdown("Pa*ss_w0rd`1")
                        androidx.compose.foundation.layout.Spacer(Modifier.padding(top = 8.dp))
                        Verbatim("token = A" + "x9*_`".repeat(12) + "Z", label = "Cosmiprint API token")
                    }
                }
            }
        }
        rule.waitForIdle()
        rule.onRoot().captureRoboImage(File("build/design/secret-${if (dark) "dark" else "light"}.png").path)
    }
}
