package com.past9.phoneaos

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.ui.rememberMediaTap
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MediaScrollStateTest {
    @get:Rule val rule = createComposeRule()

    @Test fun openedMediaSurvivesLazyRowDisposal() {
        rule.setContent {
            LazyColumn(Modifier.height(200.dp).testTag("chat")) {
                items((0..30).toList(), key = { it }) { id ->
                    var opened by rememberMediaTap(id.toLong(), "token-$id")
                    TextButton(onClick = { opened = true }, modifier = Modifier.height(100.dp)) {
                        Text(if (opened) "opened $id" else "load $id")
                    }
                }
            }
        }
        rule.onNodeWithText("load 0").performClick()
        rule.onNodeWithTag("chat").performScrollToIndex(30)
        rule.onNodeWithTag("chat").performScrollToIndex(0)
        rule.onNodeWithText("opened 0").assertExists()
        rule.onNodeWithText("load 1").assertExists()
    }
}
