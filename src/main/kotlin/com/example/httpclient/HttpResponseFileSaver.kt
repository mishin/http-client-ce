package com.example.httpclient

import com.intellij.openapi.project.Project
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.vfs.VfsUtil
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

object HttpResponseFileSaver {

    fun saveResponseBody(
        project: Project,
        baseDirPath: String?,
        directive: ResponseRedirectDirective,
        rawBody: String
    ): Result<Path> {
        return try {
            val baseDir = when {
                baseDirPath != null -> Paths.get(baseDirPath)
                project.guessProjectDir() != null -> Paths.get(project.guessProjectDir()!!.path)
                else -> Paths.get(System.getProperty("user.home"))
            }

            val rawTarget = Paths.get(directive.path)
            val resolvedPath = if (rawTarget.isAbsolute) {
                rawTarget.normalize()
            } else {
                baseDir.resolve(rawTarget).normalize()
            }

            resolvedPath.parent?.let { Files.createDirectories(it) }

            val finalPath = if (directive.forceOverwrite) {
                resolvedPath
            } else {
                resolveNonConflictingPath(resolvedPath)
            }

            Files.writeString(finalPath, rawBody, StandardCharsets.UTF_8)

            // Обновляем VFS, чтобы файл сразу отобразился в Project View
            VfsUtil.markDirtyAndRefresh(true, false, false, finalPath.toFile())

            Result.success(finalPath)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun resolveNonConflictingPath(target: Path): Path {
        if (!Files.exists(target)) return target

        val fileName = target.fileName.toString()
        val dotIndex = fileName.lastIndexOf('.')
        val baseName = if (dotIndex > 0) fileName.substring(0, dotIndex) else fileName
        val extension = if (dotIndex > 0) fileName.substring(dotIndex) else ""
        val parent = target.parent

        var counter = 1
        while (true) {
            val candidateName = "$baseName-$counter$extension"
            val candidate = if (parent != null) parent.resolve(candidateName) else Paths.get(candidateName)
            if (!Files.exists(candidate)) {
                return candidate
            }
            counter++
        }
    }
}
