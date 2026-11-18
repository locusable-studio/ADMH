package com.locusable.admh.architecture

import com.locusable.admh.data.RecordStorage
import com.locusable.admh.data.RecordingDatabase
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

class ArchitectureBoundaryTest {
    private val sourceRoot = listOf(File("src/main/java"), File("app/src/main/java"))
        .first { it.isDirectory }
    private val root = File(sourceRoot, "com/locusable/admh")

    @Test fun domainAndAgentDoNotDependOnAndroidStorageOrPresentation() {
        val violations = mutableListOf<String>()
        for (layer in listOf("domain", "agent", "tools", "skill")) {
            File(root, layer).walkTopDown().filter { it.extension == "kt" }.forEach { file ->
                file.readLines().forEachIndexed { index, line ->
                    if (line.startsWith("import android.") || line.startsWith("import androidx.") ||
                        Regex("com\\.locusable\\.admh\\.(ui|data|application|ai)\\.").containsMatchIn(line) ||
                        line.startsWith("import com.locusable.admh.R") || line.startsWith("import com.locusable.admh.appText")) {
                        violations += "${file.relativeTo(root)}:${index + 1}: $line"
                    }
                }
            }
        }
        assertTrue(violations.joinToString("\n"), violations.isEmpty())
    }

    @Test fun dataDoesNotDependOnUiOrApplicationCoordinators() {
        val violations = File(root, "data").walkTopDown().filter { it.extension == "kt" }
            .filter { Regex("com\\.locusable\\.admh\\.(ui|application)\\.").containsMatchIn(it.readText()) }.toList()
        assertTrue(violations.joinToString(), violations.isEmpty())
    }

    @Test fun uiUsesRepositoriesAndTypedResultsInsteadOfStorageInternals() {
        val forbidden = Regex("org\\.json\\.|com\\.locusable\\.admh\\.data\\.(RecordStorage|RecordingDatabase)")
        val violations = File(root, "ui").walkTopDown().filter { it.extension == "kt" }
            .filter { forbidden.containsMatchIn(it.readText()) }.toList()
        assertTrue(violations.joinToString(), violations.isEmpty())
    }

    @Test fun packagesMatchDirectories() {
        val violations = sourceRoot.walkTopDown().filter { it.extension == "kt" }.filter { file ->
            val declared = file.readLines().first { it.startsWith("package ") }.removePrefix("package ").trim()
            declared != file.parentFile.relativeTo(sourceRoot).path.replace(File.separatorChar, '.')
        }.toList()
        assertTrue(violations.joinToString(), violations.isEmpty())
    }
}
