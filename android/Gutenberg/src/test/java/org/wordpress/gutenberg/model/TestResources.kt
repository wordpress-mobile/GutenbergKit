package org.wordpress.gutenberg.model

import java.io.File

/**
 * Helper object to access the test fixtures shared with the iOS tests.
 */
object TestResources {
    private val resourcesDir: File by lazy {
        val possiblePaths = listOf(
            // When running from android directory
            File(System.getProperty("user.dir"), "../test-fixtures/editor"),
            // When running from project root
            File(System.getProperty("user.dir"), "test-fixtures/editor"),
            // When running from Gutenberg module directory
            File(System.getProperty("user.dir"), "../../test-fixtures/editor")
        )

        possiblePaths.firstOrNull { it.exists() && it.isDirectory }
            ?: throw IllegalStateException(
                "Could not find the shared test fixtures. Tried: ${possiblePaths.map { it.absolutePath }}"
            )
    }

    fun loadResource(name: String): String {
        val file = File(resourcesDir, name)
        require(file.exists()) { "Test resource not found: ${file.absolutePath}" }
        return file.readText()
    }

    fun resourceExists(name: String): Boolean {
        return File(resourcesDir, name).exists()
    }
}
