package com.past9.phoneaos

import com.past9.phoneaos.ui.screens.stepLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The collapsed step row's one line (7 Dec 2026): his chat was a wall of "Ran wsl -d Ubuntu -- bash -lc \"ssh ...\""
 * where an answer belonged. A command is never the title of anything; the whole text is still inside the row.
 */
class StepLabelTest {
    @Test fun aLongShellCommandIsSaidPlainly() {
        assertEquals("Ran a command", stepLabel("Ran wsl -d Ubuntu -- bash -lc \"ssh -i ~/.ssh/strat-edge-01 stratedge@62.83.138.2\""))
        assertEquals("Ran a command", stepLabel("Ran cd C:\\Users\\past9\\AppData\\Roaming\\Agent\\cli\\claude\\helper_17c5d199"))
    }

    @Test fun anOrdinaryStepKeepsItsOwnWords() {
        assertEquals("helpers status", stepLabel("helpers status"))
        assertEquals("project list", stepLabel("project list"))
        assertEquals("Ran a script", stepLabel("Ran a script"))
        assertEquals("Searched", stepLabel("Searched earlier chats for \"GrowOS workflow B approval route stored rule\""))
    }

    @Test fun nothingEverEndsUpAsARawCommandTitle() {
        val long = "Ran wsl -d Ubuntu -- bash -lc \"ssh -i ~/.ssh/strat-edge-01 stratedge@62.83.138.2 'cd /home/stratedge/sei-pilot && docker compose ps'\""
        val label = stepLabel(long)
        assertFalse(label, label.contains("ssh"))
        assertFalse(label, label.contains("docker"))
        assertTrue(label, label.length <= 44)
    }
}
