package com.example.httpclient

import com.intellij.openapi.project.Project
import com.intellij.openapi.project.guessProjectDir
import java.io.FileNotFoundException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

object HttpRequestFileLoader {

    fun loadRequestBody(
        project: Project,
        baseDirPath: String?,
        directive: BodyFileDirective,
        variables: Map<String, String>
    ): ByteArray {
        val baseDir = when {
            baseDirPath != null -> Paths.get(baseDirPath)
            project.guessProjectDir() != null -> Paths.get(project.guessProjectDir()!!.path)
            else -> Paths.get(System.getProperty("user.home"))
        }

        val rawTarget = Paths.get(directive.path)
        val resolvedPath: Path = if (rawTarget.isAbsolute) {
            rawTarget.normalize()
        } else {
            baseDir.resolve(rawTarget).normalize()
        }

        if (!Files.exists(resolvedPath) || !Files.isRegularFile(resolvedPath)) {
            throw FileNotFoundException("Request body file not found: $resolvedPath")
        }

        if (!directive.substituteVariables) {
            // <@ ./file.bin — отправляем байты как есть без модификации
            return Files.readAllBytes(resolvedPath)
        }

        // < ./payload.json — читаем как UTF-8 и разворачиваем {{...}}
        val rawContent = Files.readString(resolvedPath, StandardCharsets.UTF_8)
        val processedContent = HttpParser.substituteVariables(rawContent, variables)
        return processedContent.toByteArray(StandardCharsets.UTF_8)
    }
}
