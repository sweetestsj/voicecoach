package com.voicecoach.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreVersionTest {
    @Test
    fun coreVersionMetadataMatchesContract() {
        assertEquals("voicecoach-core", CoreVersion.MODULE_NAME)
        assertTrue(CoreVersion.SCHEMA_VERSION >= CoreVersion.MIN_SUPPORTED_SCHEMA_VERSION)
        assertEquals(1, CoreVersion.SCHEMA_VERSION)
    }

    @Test
    fun coreModuleHasZeroAndroidRuntimeDependencies() {
        assertThrows(ClassNotFoundException::class.java) {
            Class.forName("android.app.Activity")
        }
        assertThrows(ClassNotFoundException::class.java) {
            Class.forName("android.content.Context")
        }
    }
}
