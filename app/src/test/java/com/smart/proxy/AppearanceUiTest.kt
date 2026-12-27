package com.smart.proxy

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppearanceUiTest {

    @Test fun selectedSwatchMatchesCaseInsensitively() {
        assertTrue(AppearanceUi.isSelectedSwatch("#C6FF00", "#c6ff00"))
        assertTrue(AppearanceUi.isSelectedSwatch("#c6ff00", "#C6FF00"))
    }

    @Test fun unselectedSwatchDoesNotMatch() {
        assertFalse(AppearanceUi.isSelectedSwatch("#FF5252", "#C6FF00"))
        assertFalse(AppearanceUi.isSelectedSwatch("", "#C6FF00"))
    }
}
