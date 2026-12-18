#!/usr/bin/env python3
"""
Автоматический патчер для проекта http-client-ce.
Исправляет ошибки компиляции, повреждённые дженерики и несоответствия сигнатур.
Запуск из корня проекта:
    python fix_project.py
"""

import re
import shutil
from pathlib import Path

BASE_PKG_DIR = Path("src/main/kotlin/com/example/httpclient")
BACKUP_DIR = Path(".fix_backup")


def read_file(rel_path: Path) -> str | None:
    full_path = BASE_PKG_DIR / rel_path
    if not full_path.exists():
        print(f"[SKIP] Файл не найден: {full_path}")
        return None
    return full_path.read_text(encoding="utf-8")


def write_file(rel_path: Path, new_content: str, old_content: str) -> bool:
    if new_content == old_content:
        print(f"[OK]   Без изменений: {rel_path}")
        return False
    full_path = BASE_PKG_DIR / rel_path
    backup_path = BACKUP_DIR / rel_path
    backup_path.parent.mkdir(parents=True, exist_ok=True)
    if not backup_path.exists():
        shutil.copy2(full_path, backup_path)
    full_path.write_text(new_content, encoding="utf-8")
    print(f"[FIXED] Обновлён:     {rel_path}")
    return True


def fix_export_http_to_postman_action():
    p = Path("ExportHttpToPostmanAction.kt")
    src = read_file(p)
    if src is None:
        return
    updated = src.replace(
        "PostmanCollectionConverter.fromHttpToPostman(",
        "PostmanCollectionConverter.exportHttpToCollection(",
    )
    write_file(p, updated, src)


def fix_generate_http_from_openapi_action():
    p = Path("GenerateHttpFromOpenApiAction.kt")
    src = read_file(p)
    if src is None:
        return
    updated = src.replace(
        "OpenApiToHttpConverter.isOpenApiJson(",
        "OpenApiToHttpConverter.isOpenApiSpec(",
    )
    write_file(p, updated, src)


def fix_http_multipart_builder():
    p = Path("HttpMultipartBuilder.kt")
    src = read_file(p)
    if src is None:
        return
    updated = src.replace(
        "): Pair, ByteArray> {",
        "): Pair<Map<String, String>, ByteArray> {",
    )
    write_file(p, updated, src)


def fix_http_to_openapi_generator():
    p = Path("HttpToOpenApiGenerator.kt")
    src = read_file(p)
    if src is None:
        return
    updated = src.replace(
        "mutableListOf>()",
        "mutableListOf<Map<String, Any>>()",
    ).replace(
        "): List>> {",
        "): List<Map<String, Any>> {",
    )
    write_file(p, updated, src)


def fix_preview_rendered_request_action():
    p = Path("PreviewRenderedRequestAction.kt")
    src = read_file(p)
    if src is None:
        return
    if "fun showPreviewDialog(" in src:
        write_file(p, src, src)
        return
    companion_block = """
    companion object {
        fun showPreviewDialog(project: Project, preview: RenderedRequestPreview) {
            RenderedRequestPreviewDialog(project, preview).show()
        }
    }
"""
    idx = src.rfind("}")
    if idx != -1:
        updated = src[:idx] + companion_block + "}\n"
        write_file(p, updated, src)


def fix_http_environment_service():
    p = Path("HttpEnvironmentService.kt")
    src = read_file(p)
    if src is None:
        return

    updated = src

    # 1. Добавляем top-level sealed class EnvAuthConfig перед object HttpEnvironmentService
    if "sealed class EnvAuthConfig" not in updated:
        sealed_def = """sealed class EnvAuthConfig {
    abstract val id: String

    data class Bearer(
        override val id: String,
        val token: String
    ) : EnvAuthConfig()

    data class Basic(
        override val id: String,
        val username: String,
        val password: String
    ) : EnvAuthConfig() {
        fun toBase64Credentials(): String =
            java.util.Base64.getEncoder()
                .encodeToString("$username:$password".toByteArray(java.nio.charset.StandardCharsets.UTF_8))
    }
}

object HttpEnvironmentService {"""
        updated = updated.replace("object HttpEnvironmentService {", sealed_def, 1)

    # 2. Заменяем внутренний блок data class EnvAuthConfig + loadSecurityAuthConfigs + applyEnvironmentSecurityAuth
    pattern = re.compile(
        r"\s*data class EnvAuthConfig\([\s\S]*?fun applyEnvironmentSecurityAuth\([\s\S]*?\n    \}\s*\n\}",
        re.MULTILINE,
    )
    replacement = """

    fun loadSecurityAuthConfigs(project: Project, contextFile: VirtualFile?): Map<String, EnvAuthConfig> {
        val selectedEnv = getSelectedEnvironment(project)
        if (selectedEnv.isBlank() || selectedEnv == NO_ENV) return emptyMap()

        val (pubFile, privFile) = findEnvFilesPair(project, contextFile)
        val pubText = pubFile?.let { runCatching { VfsUtil.loadText(it) }.getOrNull() }
        val privText = privFile?.let { runCatching { VfsUtil.loadText(it) }.getOrNull() }
        return parseSecurityAuthFromJsonStrings(pubText, privText, selectedEnv)
    }

    internal fun parseSecurityAuthFromJsonStrings(
        publicEnvJson: String?,
        privateEnvJson: String?,
        envName: String
    ): Map<String, EnvAuthConfig> {
        data class RawEntry(var type: String = "", var token: String = "", var user: String = "", var pass: String = "")
        val rawMap = linkedMapOf<String, RawEntry>()

        for (raw in listOfNotNull(publicEnvJson, privateEnvJson)) {
            val root = runCatching { JsonParser.parseString(raw).asJsonObject }.getOrNull() ?: continue
            val envObj = root.getAsJsonObject(envName) ?: continue
            val secObj = envObj.getAsJsonObject("Security")?.getAsJsonObject("Auth") ?: continue

            for ((authId, authEl) in secObj.entrySet()) {
                if (!authEl.isJsonObject) continue
                val cfg = authEl.asJsonObject
                val entry = rawMap.getOrPut(authId) { RawEntry() }
                cfg.get("Type")?.takeIf { it.isJsonPrimitive }?.asString?.let { entry.type = it }
                cfg.get("type")?.takeIf { it.isJsonPrimitive }?.asString?.let { entry.type = it }
                cfg.get("Token")?.takeIf { it.isJsonPrimitive }?.asString?.let { entry.token = it }
                cfg.get("token")?.takeIf { it.isJsonPrimitive }?.asString?.let { entry.token = it }
                cfg.get("Username")?.takeIf { it.isJsonPrimitive }?.asString?.let { entry.user = it }
                cfg.get("username")?.takeIf { it.isJsonPrimitive }?.asString?.let { entry.user = it }
                cfg.get("Password")?.takeIf { it.isJsonPrimitive }?.asString?.let { entry.pass = it }
                cfg.get("password")?.takeIf { it.isJsonPrimitive }?.asString?.let { entry.pass = it }
            }
        }

        val result = linkedMapOf<String, EnvAuthConfig>()
        for ((id, raw) in rawMap) {
            when (raw.type.lowercase()) {
                "basic" -> if (raw.user.isNotEmpty() || raw.pass.isNotEmpty()) {
                    result[id] = EnvAuthConfig.Basic(id, raw.user, raw.pass)
                }
                else -> if (raw.token.isNotEmpty()) {
                    result[id] = EnvAuthConfig.Bearer(id, raw.token)
                }
            }
        }
        return result
    }

    internal fun resolveAuthorizationHeader(
        existingHeaders: Map<String, String>,
        authConfigs: Map<String, EnvAuthConfig>
    ): String? {
        if (authConfigs.isEmpty()) return null
        val authEntry = existingHeaders.entries.firstOrNull { it.key.equals("Authorization", ignoreCase = true) }
        if (authEntry != null) {
            val v = authEntry.value
            val bearerMatch = Regex(\"\"\"\\{\\{\\s*\\${'$'}auth\\.token\\(\\s*["']([^"']+)["']\\s*\\)\\s*}}\"\"\").find(v)
            if (bearerMatch != null) {
                val cfg = authConfigs[bearerMatch.groupValues[1]] as? EnvAuthConfig.Bearer ?: return null
                return v.replace(bearerMatch.value, cfg.token)
            }
            val basicMatch = Regex(\"\"\"\\{\\{\\s*\\${'$'}auth\\.basic\\(\\s*["']([^"']+)["']\\s*\\)\\s*}}\"\"\").find(v)
            if (basicMatch != null) {
                val cfg = authConfigs[basicMatch.groupValues[1]] as? EnvAuthConfig.Basic ?: return null
                return v.replace(basicMatch.value, cfg.toBase64Credentials())
            }
            return null
        }

        val chosen = authConfigs["default"] ?: authConfigs.values.singleOrNull() ?: return null
        return when (chosen) {
            is EnvAuthConfig.Bearer -> "Bearer ${chosen.token}"
            is EnvAuthConfig.Basic -> "Basic ${chosen.toBase64Credentials()}"
        }
    }

    fun applyEnvironmentSecurityAuth(
        project: Project,
        contextFile: VirtualFile?,
        request: ParsedHttpRequest
    ): ParsedHttpRequest {
        val configs = loadSecurityAuthConfigs(project, contextFile)
        val resolvedAuth = resolveAuthorizationHeader(request.headers, configs) ?: return request
        val updatedHeaders = LinkedHashMap(request.headers)
        val existingKey = updatedHeaders.keys.firstOrNull { it.equals("Authorization", ignoreCase = true) } ?: "Authorization"
        updatedHeaders[existingKey] = resolvedAuth
        return request.copy(headers = updatedHeaders)
    }
}
"""
    if "parseSecurityAuthFromJsonStrings" not in updated:
        updated, count = pattern.subn(lambda _: replacement, updated, count=1)
        if count == 0:
            print("[WARN] Не удалось автоматически заменить блок EnvAuthConfig в HttpEnvironmentService.kt")
    write_file(p, updated, src)


def fix_http_script_engine():
    p = Path("HttpScriptEngine.kt")
    src = read_file(p)
    if src is None:
        return
    if "object HttpScriptEngine" in src and "package com.example.httpclient" in src:
        write_file(p, src, src)
        return

    full_code = """package com.example.httpclient

import org.mozilla.javascript.BaseFunction
import org.mozilla.javascript.Context
import org.mozilla.javascript.Scriptable
import org.mozilla.javascript.ScriptableObject

object HttpScriptEngine {

    fun executePreRequestScript(
        script: String,
        requestVariables: MutableMap<String, String>,
        globalVariables: MutableMap<String, String>
    ) {
        val cx = Context.enter()
        try {
            cx.optimizationLevel = -1
            val scope = cx.initStandardObjects()

            val clientObj = cx.newObject(scope)
            val globalObj = cx.newObject(scope)
            ScriptableObject.putProperty(globalObj, "set", object : BaseFunction() {
                override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable, args: Array<out Any?>): Any {
                    val k = args.getOrNull(0)?.toString() ?: return Context.getUndefinedValue()
                    globalVariables[k] = args.getOrNull(1)?.toString().orEmpty()
                    return Context.getUndefinedValue()
                }
            })
            ScriptableObject.putProperty(globalObj, "get", object : BaseFunction() {
                override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable, args: Array<out Any?>): Any? {
                    val k = args.getOrNull(0)?.toString() ?: return null
                    return globalVariables[k]
                }
            })
            ScriptableObject.putProperty(clientObj, "global", globalObj)
            ScriptableObject.putProperty(clientObj, "log", object : BaseFunction() {
                override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable, args: Array<out Any?>): Any =
                    Context.getUndefinedValue()
            })

            val requestObj = cx.newObject(scope)
            val reqVarsObj = cx.newObject(scope)
            ScriptableObject.putProperty(reqVarsObj, "set", object : BaseFunction() {
                override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable, args: Array<out Any?>): Any {
                    val k = args.getOrNull(0)?.toString() ?: return Context.getUndefinedValue()
                    requestVariables[k] = args.getOrNull(1)?.toString().orEmpty()
                    return Context.getUndefinedValue()
                }
            })
            ScriptableObject.putProperty(reqVarsObj, "get", object : BaseFunction() {
                override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable, args: Array<out Any?>): Any? {
                    val k = args.getOrNull(0)?.toString() ?: return null
                    return requestVariables[k] ?: globalVariables[k]
                }
            })
            ScriptableObject.putProperty(requestObj, "variables", reqVarsObj)

            bindBuiltInGlobals(cx, scope, clientObj, requestObj, null)
            cx.evaluateString(scope, script, "pre-request-preview.js", 1, null)
        } finally {
            Context.exit()
        }
    }

    private fun bindBuiltInGlobals(
        cx: Context,
        scope: Scriptable,
        clientBridge: Any,
        requestBridge: Any?,
        responseBridge: Any?
    ) {
        ScriptableObject.putProperty(scope, "client", Context.javaToJS(clientBridge, scope))
        ScriptableObject.putProperty(scope, "crypto", Context.javaToJS(HttpScriptCryptoBridge(), scope))
        if (requestBridge != null) {
            ScriptableObject.putProperty(scope, "request", Context.javaToJS(requestBridge, scope))
        }
        if (responseBridge != null) {
            ScriptableObject.putProperty(scope, "response", Context.javaToJS(responseBridge, scope))
        }
    }
}
"""
    write_file(p, full_code, src)


def fix_http_request_runner():
    p = Path("HttpRequestRunner.kt")
    src = read_file(p)
    if src is None:
        return

    updated = src.replace(
        "fun execute(project: Project, request: ParsedHttpRequest) {",
        "fun execute(project: Project, request: ParsedHttpRequest, baseDirPath: String? = null) {",
    )

    if "fun executeAsync(" not in updated:
        helpers = """
    fun executeAsync(
        project: Project,
        request: ParsedHttpRequest,
        virtualFile: com.intellij.openapi.vfs.VirtualFile? = null
    ) {
        execute(project, request, virtualFile?.parent?.path)
    }

    fun applyEnvironmentSecurityAuth(
        project: Project,
        contextFile: com.intellij.openapi.vfs.VirtualFile?,
        request: ParsedHttpRequest
    ): ParsedHttpRequest {
        return HttpEnvironmentService.applyEnvironmentSecurityAuth(project, contextFile, request)
    }
"""
        idx = updated.rfind("}")
        if idx != -1:
            updated = updated[:idx] + helpers + "}\n"

    write_file(p, updated, src)


def fix_http_response_tool_window_factory():
    p = Path("HttpResponseToolWindowFactory.kt")
    src = read_file(p)
    if src is None:
        return

    updated = (
        src.replace(
            "FilteringListModel(state.listModel)",
            "FilteringListModel.create(state.listModel)",
        )
        .replace(
            "HttpCookieSessionService.getCookieCount(project)",
            "HttpCookieJarService.getAllActiveCookies(project).size",
        )
        .replace(
            "HttpCookieSessionService.clear(project)",
            "HttpCookieJarService.clearAll(project)",
        )
    )
    write_file(p, updated, src)


def fix_http_web_socket_session_manager():
    p = Path("HttpWebSocketSessionManager.kt")
    src = read_file(p)
    if src is None:
        return

    updated = src
    if "val isConnected: Boolean" not in updated:
        session_extras = """
    val isConnected: Boolean
        get() = isOpen

    fun sendTextFrame(text: String) {
        sendInteractiveFrame(text)
    }

    fun sendPing() {
        if (!isOpen) return
        runCatching {
            webSocket.sendPing(java.nio.ByteBuffer.wrap("ping".toByteArray())).get(5, TimeUnit.SECONDS)
            appendLine("[${HttpWebSocketSessionManager.nowTimestamp()}] >>> [PING]")
        }
    }

    fun closeSession() {
        closeByClient()
    }
"""
        updated = updated.replace(
            "    fun incrementSentCount() {",
            session_extras + "\n    fun incrementSentCount() {",
            1,
        )

    if "fun getSession(" not in updated:
        manager_extras = """
    private val sessionsById = java.util.concurrent.ConcurrentHashMap<String, ActiveWebSocketSession>()

    fun getSession(sessionId: String?): ActiveWebSocketSession? =
        if (sessionId == null) null else sessionsById[sessionId]
"""
        updated = updated.replace(
            "    fun getActiveSession(project: Project): ActiveWebSocketSession? =",
            manager_extras + "\n    fun getActiveSession(project: Project): ActiveWebSocketSession? =",
            1,
        )
        updated = updated.replace(
            "        holder.activeSession = session",
            "        sessionsById[session.id] = session\n        holder.activeSession = session",
            1,
        )

    write_file(p, updated, src)


def fix_http_to_test_generator():
    p = Path("HttpToTestGenerator.kt")
    src = read_file(p)
    if src is None:
        return
    if "headerEquals" in src:
        write_file(p, src, src)
        return

    updated = re.sub(
        r"(val\s+jsonPathExists\s*:\s*List<String>\s*=\s*emptyList\(\))",
        r"\1,\n    val headerEquals: Map<String, String> = emptyMap()",
        src,
        count=1,
    )
    if updated == src:
        updated = re.sub(
            r"(val\s+jsonPathExists\s*:\s*List<String>)",
            r"\1,\n    val headerEquals: Map<String, String> = emptyMap()",
            src,
            count=1,
        )
    write_file(p, updated, src)


def fix_postman_environment_converter():
    p = Path("PostmanEnvironmentConverter.kt")
    src = read_file(p)
    if src is None:
        return
    if "fun convertAndMerge(" in src:
        write_file(p, src, src)
        return

    updated = src
    merge_dto = """data class PostmanEnvMergeOutput(
    val envName: String,
    val publicEnvJson: String,
    val privateEnvJson: String?,
    val publicVarsCount: Int,
    val privateVarsCount: Int
)

object PostmanEnvironmentConverter {"""
    updated = updated.replace("object PostmanEnvironmentConverter {", merge_dto, 1)

    convert_fn = """
    fun convertAndMerge(
        rawPostmanEnvJson: String,
        existingPublicEnvJson: String? = null,
        existingPrivateEnvJson: String? = null,
        fallbackEnvName: String? = null
    ): PostmanEnvMergeOutput {
        val parsed = parsePostmanEnvironment(rawPostmanEnvJson)
        val effectiveName = if (parsed.environmentName == "imported-env" && !fallbackEnvName.isNullOrBlank()) {
            fallbackEnvName.trim()
        } else {
            parsed.environmentName
        }
        val (pubJson, privJson) = mergeIntoHttpClientEnvFiles(
            importResult = parsed,
            existingPublicEnvJson = existingPublicEnvJson,
            existingPrivateEnvJson = existingPrivateEnvJson,
            targetEnvNameOverride = effectiveName
        )
        return PostmanEnvMergeOutput(
            envName = effectiveName,
            publicEnvJson = pubJson,
            privateEnvJson = privJson,
            publicVarsCount = parsed.publicVariables.size,
            privateVarsCount = parsed.privateSecretVariables.size
        )
    }
"""
    idx = updated.rfind("}")
    if idx != -1:
        updated = updated[:idx] + convert_fn + "}\n"

    write_file(p, updated, src)


def fix_spring_controller_endpoint_extractor():
    p = Path("SpringControllerEndpointExtractor.kt")
    src = read_file(p)
    if src is None:
        return

    updated = src
    if "data class SpringEndpointSpec" not in updated:
        spec_cls = """data class SpringEndpointSpec(
    val httpMethod: String,
    val fullPathWithQuery: String,
    val summary: String,
    val headers: Map<String, String> = emptyMap(),
    val sampleJsonBody: String? = null
)

object SpringControllerEndpointExtractor {"""
        updated = updated.replace("object SpringControllerEndpointExtractor {", spec_cls, 1)

    todo_pattern = re.compile(
        r"fun extractEndpointFromMethod\(uMethod: UMethod\): SpringEndpointSpec\?\s*\{[\s\S]*?\n    \}\s*\n\}",
        re.MULTILINE,
    )
    impl = """fun extractEndpointFromMethod(uMethod: UMethod): SpringEndpointSpec? {
        val snippet = SpringEndpointHttpGenerator.generateHttpSnippet(uMethod) ?: return null
        val lines = snippet.trimEnd().lines()
        val requestLine = lines.firstOrNull { HttpParser.isRequestStartLine(it.trim()) } ?: return null
        val parts = requestLine.trim().split(Regex("\\\\s+"), limit = 2)
        val method = parts[0]
        val fullPath = parts.getOrElse(1) { "/" }.removePrefix("{{host}}")

        val headers = linkedMapOf<String, String>()
        var bodyStartIdx = -1
        for (i in 1 until lines.size) {
            val line = lines[i]
            if (HttpParser.isRequestStartLine(line.trim())) continue
            if (line.isBlank()) {
                bodyStartIdx = i + 1
                break
            }
            val colon = line.indexOf(':')
            if (colon > 0 && !line.trimStart().startsWith("#")) {
                headers[line.substring(0, colon).trim()] = line.substring(colon + 1).trim()
            }
        }
        val body = if (bodyStartIdx in 1 until lines.size) {
            lines.subList(bodyStartIdx, lines.size).joinToString("\\n").trim().ifEmpty { null }
        } else null

        val className = (uMethod.uastParent as? UClass)?.name ?: "Controller"
        return SpringEndpointSpec(
            httpMethod = method,
            fullPathWithQuery = fullPath,
            summary = "$className.${uMethod.name}",
            headers = headers,
            sampleJsonBody = body
        )
    }
}
"""
    if "TODO(" in updated:
        updated = todo_pattern.sub(impl, updated, count=1)

    write_file(p, updated, src)


def fix_spring_endpoint_http_generator():
    p = Path("SpringEndpointHttpGenerator.kt")
    src = read_file(p)
    if src is None:
        return

    updated = src
    old_find = """    fun findMappingMethod(element: PsiElement?): UMethod? {
        if (element == null) return null
        val uMethod = element.toUElementOfType<UMethod>()
            ?: element.getParentOfType<UMethod>()
            ?: return null
        return if (hasMappingAnnotation(uMethod)) uMethod else null
    }"""

    new_find = """    fun findMappingMethod(element: PsiElement?): UMethod? {
        if (element == null) return null
        val uElement = org.jetbrains.uast.toUElement(element) ?: return null
        val uMethod = (uElement as? UMethod) ?: uElement.getParentOfType<UMethod>(strict = false) ?: return null
        return if (hasMappingAnnotation(uMethod)) uMethod else null
    }

    fun findControllerClass(element: PsiElement?): UClass? {
        if (element == null) return null
        val uElement = org.jetbrains.uast.toUElement(element) ?: return null
        val uClass = (uElement as? UClass) ?: uElement.getParentOfType<UClass>(strict = false) ?: return null
        return if (SpringControllerEndpointExtractor.isSpringControllerClass(uClass)) uClass else null
    }

    fun getMappingMethods(uClass: UClass): List<UMethod> {
        return uClass.methods.filter { !it.isConstructor && hasMappingAnnotation(it) }
    }"""

    if old_find in updated:
        updated = updated.replace(old_find, new_find, 1)

    write_file(p, updated, src)


def fix_spring_endpoint_line_marker_provider():
    p = Path("SpringEndpointLineMarkerProvider.kt")
    src = read_file(p)
    if src is None:
        return
    if "object SpringHttpAppendHelper" in src:
        write_file(p, src, src)
        return

    helper_obj = """
object SpringHttpAppendHelper {

    fun generateForMethod(project: Project, method: UMethod) {
        val snippet = SpringEndpointHttpGenerator.generateHttpSnippet(method) ?: return
        appendSnippetToHttpFile(project, snippet, "Generated request for ${method.name}")
    }

    fun generateForController(project: Project, uClass: UClass) {
        val endpoints = SpringControllerEndpointExtractor.extractAllEndpointsFromClass(uClass)
        if (endpoints.isEmpty()) return
        val name = uClass.name ?: "Controller"
        val content = SpringControllerEndpointExtractor.renderControllerHttpFile(name, endpoints)
        appendSnippetToHttpFile(project, content, "Generated ${endpoints.size} request(s) for $name")
    }

    private fun appendSnippetToHttpFile(project: Project, snippet: String, notificationText: String) {
        val existingHttp = FilenameIndex.getAllFilesByExt(project, "http", GlobalSearchScope.projectScope(project))
            .firstOrNull()
        val projectDir = project.guessProjectDir()

        WriteCommandAction.runWriteCommandAction(project) {
            val targetFile = existingHttp ?: projectDir?.let { dir ->
                dir.findChild("generated-requests.http") ?: dir.createChildData(this, "generated-requests.http")
            } ?: return@runWriteCommandAction

            val current = VfsUtil.loadText(targetFile)
            val separator = if (current.isBlank()) "" else if (current.endsWith("\\n\\n")) "" else "\\n\\n"
            VfsUtil.saveText(targetFile, current + separator + snippet.trimEnd() + "\\n")
            FileEditorManager.getInstance(project).openFile(targetFile, true)
        }

        CopyPasteManager.getInstance().setContents(StringSelection(snippet))
        NotificationGroupManager.getInstance()
            .getNotificationGroup("HTTP Client CE Notifications")
            .createNotification("$notificationText (copied to clipboard)", NotificationType.INFORMATION)
            .notify(project)
    }
}
"""
    updated = src.rstrip() + "\n" + helper_obj
    write_file(p, updated, src)


def main():
    if not BASE_PKG_DIR.exists():
        raise SystemExit(
            f"Ошибка: директория {BASE_PKG_DIR} не найдена. Запустите скрипт из корня проекта http-client-ce."
        )

    fix_export_http_to_postman_action()
    fix_generate_http_from_openapi_action()
    fix_http_multipart_builder()
    fix_http_to_openapi_generator()
    fix_preview_rendered_request_action()
    fix_http_environment_service()
    fix_http_script_engine()
    fix_http_request_runner()
    fix_http_response_tool_window_factory()
    fix_http_web_socket_session_manager()
    fix_http_to_test_generator()
    fix_postman_environment_converter()
    fix_spring_controller_endpoint_extractor()
    fix_spring_endpoint_http_generator()
    fix_spring_endpoint_line_marker_provider()

    print("\nГотово! Резервные копии оригинальных файлов сохранены в .fix_backup/")
    print("Теперь выполните: .\\gradlew.bat compileKotlin")


if __name__ == "__main__":
    main()
