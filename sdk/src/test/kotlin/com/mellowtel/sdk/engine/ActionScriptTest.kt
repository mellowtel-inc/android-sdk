package com.mellowtel.sdk.engine

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ActionScriptTest {

    @Test
    fun `clicks and key presses may navigate, others do not`() {
        assertTrue(ContentExtractor.mayNavigate(mapOf("type" to "click")))
        assertTrue(ContentExtractor.mayNavigate(mapOf("type" to "SUBMIT")))
        assertTrue(ContentExtractor.mayNavigate(mapOf("type" to "press")))
        assertFalse(ContentExtractor.mayNavigate(mapOf("type" to "fill")))
        assertFalse(ContentExtractor.mayNavigate(mapOf("type" to "scroll")))
        assertFalse(ContentExtractor.mayNavigate(mapOf()))
    }

    @Test
    fun `fill uses the native value setter so React sees it`() {
        val js = ContentExtractor.setValueScript("document.querySelector(\"#a\")", "\"hi\"", append = false)
        assertTrue(js.contains("Object.getOwnPropertyDescriptor(p,'value')"))
        assertTrue(js.contains("d.set.call(e,next)"))
        assertTrue(js.contains("var next=v;"))
        assertTrue(js.contains("new Event('input',{bubbles:true})"))
    }

    @Test
    fun `type appends to the existing value`() {
        val js = ContentExtractor.setValueScript("document.activeElement", "\"hi\"", append = true)
        assertTrue(js.contains("var next=(e.value||'')+v;"))
        assertFalse(js.contains("e.textContent=''"))
    }
}
