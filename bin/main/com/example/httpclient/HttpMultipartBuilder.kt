package com.example.httpclient

import com.intellij.openapi.project.Project
import com.intellij.openapi.project.guessProjectDir
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.UUID

object HttpMultipartBuilder {

    private val BOUNDARY_REGEX = Regex("boundary\\s*=\\s*\"?([^\";\\s]+)\"?", RegexOption.IGNORE_CASE)
    private val CRLF = "\r\n".toByteArray(StandardCharsets.UTF_8)

    fun isMultipartRequest(headers: Map<String, String>): Boolean {
        val contentType = headers.entries
            .firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }
            ?.value ?: return false
        return contentType.lowercase().contains("multipart/form-data")
    }

    /**
     * Возвращает пару: (обновлённая карта заголовков с актуальным boundary, готовый ByteArray тела запроса)
     */
    fun buildMultipartPayload(
        project: Project,
        baseDirPath: String?,
        request: ParsedHttpRequest
    ): Pair<String, ByteArray> {
        val updatedHeaders = LinkedHashMap(request.headers)
        val ctEntry = updatedHeaders.entries.firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }
        val existingCt = ctEntry?.value ?: "multipart/form-data"

        val extractedBoundary = BOUNDARY_REGEX.find(existingCt)?.groupValues?.get(1)
        val boundary = if (!extractedBoundary.isNullOrBlank()) {
            extractedBoundary
        } else {
            val generated = "Boundary-${UUID.randomUUID().toString().replace("-", "")}"
            val headerKey = ctEntry?.key ?: "Content-Type"
            updatedHeaders[headerKey] = "${existingCt.trimEnd(';', ' ')}; boundary=$generated"
            generated
        }

        val rawBody = request.body.orEmpty()
        val lines = rawBody.lines()

        val startDelimiter = "--$boundary"
        val endDelimiter = "--$boundary--"

        val out = ByteArrayOutputStream()
        val currentPartLines = mutableListOf<String>()
        var insidePart = false

        for (line in lines) {
            val trimmed = line.trim()
            when {
                trimmed == endDelimiter -> {
                    if (insidePart) {
                        writePart(out, boundary, currentPartLines, project, baseDirPath, request.resolvedVariables)
                        currentPartLines.clear()
                    }
                    insidePart = false
                    break
                }
                trimmed == startDelimiter -> {
                    if (insidePart) {
                        writePart(out, boundary, currentPartLines, project, baseDirPath, request.resolvedVariables)
                        currentPartLines.clear()
                    }
                    insidePart = true
                }
                insidePart -> {
                    currentPartLines.add(line)
                }
            }
        }

        // Если пользователь забыл закрывающий --boundary-- в конце блока, корректно закрываем последнюю часть
        if (insidePart && currentPartLines.isNotEmpty()) {
            writePart(out, boundary, currentPartLines, project, baseDirPath, request.resolvedVariables)
        }

        out.write(endDelimiter.toByteArray(StandardCharsets.UTF_8))
        out.write(CRLF)

        return updatedHeaders to out.toByteArray()
    }

    private fun writePart(
        out: ByteArrayOutputStream,
        boundary: String,
        partLines: List<String>,
        project: Project,
        baseDirPath: String?,
        variables: Map<String, String>
    ) {
        // Разделяем заголовки части (Content-Disposition, Content-Type) и её содержимое по первой пустой строке
        val partHeaders = mutableListOf<String>()
        val partBodyLines = mutableListOf<String>()
        var readingPartBody = false

        for (rawLine in partLines) {
            if (!readingPartBody) {
                if (rawLine.trim().isEmpty()) {
                    readingPartBody = true
                } else {
                    partHeaders.add(HttpParser.substituteVariables(rawLine.trim(), variables))
                }
            } else {
                partBodyLines.add(rawLine)
            }
        }

        // Убираем хвостовые пустые строки перед следующим --boundary
        while (partBodyLines.isNotEmpty() && partBodyLines.last().isBlank()) {
            partBodyLines.removeAt(partBodyLines.lastIndex)
        }

        val firstBodyLine = partBodyLines.firstOrNull()?.trim().orEmpty()
        val isFileDirective = partBodyLines.size == 1 &&
            (firstBodyLine.startsWith("<@ ") || firstBodyLine.startsWith("< "))

        if (isFileDirective) {
            val isRaw = firstBodyLine.startsWith("<@ ")
            val rawPath = if (isRaw) {
                firstBodyLine.removePrefix("<@").trim()
            } else {
                firstBodyLine.removePrefix("<").trim()
            }
            val resolvedFilePath = resolveFilePath(
                project = project,
                baseDirPath = baseDirPath,
                relativeOrAbsPath = HttpParser.substituteVariables(rawPath, variables)
            )

            if (!Files.exists(resolvedFilePath) || !Files.isRegularFile(resolvedFilePath)) {
                throw FileNotFoundException("Multipart file not found: $resolvedFilePath")
            }

            // Если в заголовках части не указан Content-Type, определяем его по расширению файла
            val hasPartContentType = partHeaders.any { it.startsWith("Content-Type:", ignoreCase = true) }
            if (!hasPartContentType) {
                val probedType = Files.probeContentType(resolvedFilePath) ?: "application/octet-stream"
                partHeaders.add("Content-Type: $probedType")
            }

            // Если в Content-Disposition не указан filename, подставляем имя файла автоматически
            val dispIdx = partHeaders.indexOfFirst { it.startsWith("Content-Disposition:", ignoreCase = true) }
            if (dispIdx != -1 && !partHeaders[dispIdx].contains("filename=", ignoreCase = true)) {
                partHeaders[dispIdx] = "${partHeaders[dispIdx]}; filename=\"${resolvedFilePath.fileName}\""
            }

            writePartHeaderBlock(out, boundary, partHeaders)

            val fileBytes = Files.readAllBytes(resolvedFilePath)
            out.write(fileBytes)
            out.write(CRLF)
        } else {
            writePartHeaderBlock(out, boundary, partHeaders)

            val textBody = partBodyLines.joinToString("\r\n") { line ->
                HttpParser.substituteVariables(line, variables)
            }
            out.write(textBody.toByteArray(StandardCharsets.UTF_8))
            out.write(CRLF)
        }
    }

    private fun writePartHeaderBlock(
        out: ByteArrayOutputStream,
        boundary: String,
        partHeaders: List<String>
    ) {
        out.write("--$boundary".toByteArray(StandardCharsets.UTF_8))
        out.write(CRLF)
        for (header in partHeaders) {
            out.write(header.toByteArray(StandardCharsets.UTF_8))
            out.write(CRLF)
        }
        out.write(CRLF)
    }

    private fun resolveFilePath(
        project: Project,
        baseDirPath: String?,
        relativeOrAbsPath: String
    ): Path {
        val baseDir = when {
            baseDirPath != null -> Paths.get(baseDirPath)
            project.guessProjectDir() != null -> Paths.get(project.guessProjectDir()!!.path)
            else -> Paths.get(System.getProperty("user.home"))
        }
        val target = Paths.get(relativeOrAbsPath)
        return if (target.isAbsolute) target.normalize() else baseDir.resolve(target).normalize()
    }
}






