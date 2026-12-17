#!/usr/bin/env bash
set -euo pipefail

PROJECT_DIR="${1:-$(pwd)}"
GRADLE_VERSION="8.10.2"

echo "=== [1/6] Проверка окружения (JDK 21) ==="
if ! command -v java >/dev/null 2>&1; then
    echo "Ошибка: JDK не найден в PATH. Установите OpenJDK 21 (например: sudo apt install openjdk-21-jdk)."
    exit 1
fi

JAVA_VER=$(java -version 2>&1 | awk -F '"' '/version/ {print $2}')
echo "Обнаружена Java: $JAVA_VER"

echo "=== [2/6] Создание структуры каталогов проекта в $PROJECT_DIR ==="
mkdir -p "$PROJECT_DIR/src/main/kotlin/com/example/httpclient"
mkdir -p "$PROJECT_DIR/src/main/resources/META-INF"
mkdir -p "$PROJECT_DIR/src/test/kotlin/com/example/httpclient"
cd "$PROJECT_DIR"

echo "=== [3/6] Запись конфигурационных файлов Gradle ==="

cat <<'EOF' > settings.gradle.kts
rootProject.name = "http-client-ce"

pluginManagement {
    repositories {
        mavenCentral()
        gradlePluginPortal()
    }
}
EOF

cat <<'EOF' > gradle.properties
pluginGroup=com.example.httpclient
pluginName=HTTP Client CE
pluginVersion=1.0.0

# Целевая платформа: IntelliJ IDEA Community Edition 2024.3 – 2025.1+
platformType=IC
platformVersion=2024.3
pluginSinceBuild=243
pluginUntilBuild=253.*

org.gradle.jvmargs=-Xmx2048m -XX:+HeapDumpOnOutOfMemoryError
org.gradle.caching=true
kotlin.stdlib.default.dependency=false
EOF

cat <<'EOF' > build.gradle.kts
import org.jetbrains.intellij.platform.gradle.TestFrameworkType

plugins {
    id("java")
    id("org.jetbrains.kotlin.jvm") version "2.0.21"
    id("org.jetbrains.intellij.platform") version "2.2.1"
}

group = providers.gradleProperty("pluginGroup").get()
version = providers.gradleProperty("pluginVersion").get()

repositories {
    mavenCentral()
    intellijPlatform {
        defaultRepositories()
    }
}

dependencies {
    intellijPlatform {
        create(
            providers.gradleProperty("platformType"),
            providers.gradleProperty("platformVersion")
        )
        testFramework(TestFrameworkType.Platform)
    }

    // Движок JavaScript для pre/post скриптов (< {% ... %} и > {% ... %})
    implementation("org.mozilla:rhino:1.7.15")

    // JSON, OpenAPI, Postman v2.1, HAR, DTO-генератор
    implementation("com.google.code.gson:gson:2.11.0")

    // gRPC + Protobuf DescriptorProtos для Server Reflection и выполнения gRPC-запросов
    implementation("io.grpc:grpc-netty-shaded:1.68.1")
    implementation("io.grpc:grpc-stub:1.68.1")
    implementation("io.grpc:grpc-protobuf:1.68.1")
    implementation("com.google.protobuf:protobuf-java:4.28.3")

    // JUnit 5
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

kotlin {
    jvmToolchain(21)
}

intellijPlatform {
    pluginConfiguration {
        id = "com.example.httpclient.ce"
        name = providers.gradleProperty("pluginName")
        version = providers.gradleProperty("pluginVersion")

        ideaVersion {
            sinceBuild = providers.gradleProperty("pluginSinceBuild")
            untilBuild = providers.gradleProperty("pluginUntilBuild")
        }
    }

    buildSearchableOptions = false
}

tasks {
    test {
        useJUnitPlatform()
    }
}
EOF

echo "=== [4/6] Запись сводного манифеста src/main/resources/META-INF/plugin.xml ==="

cat <<'EOF' > src/main/resources/META-INF/plugin.xml
<idea-plugin>
    <id>com.example.httpclient.ce</id>
    <name>HTTP Client CE</name>
    <vendor email="support@example.com" url="https://github.com/example/http-client-ce">HTTP Client CE</vendor>

    <description><![CDATA[
        Full-featured HTTP, GraphQL, gRPC, and WebSocket client for IntelliJ IDEA Community Edition (.http / .rest files).
        Supports environments (http-client.env.json, http-client.private.env.json, .env), Rhino JS scripting with crypto module,
        Cookie Jar, gRPC Server Reflection, WebSocket frame sequences, code formatting, folding, security inspections,
        and export to OpenAPI, Swagger UI, Redoc, Postman v2.1, Playwright, and JUnit 5 + REST Assured.
    ]]></description>

    <depends>com.intellij.modules.platform</depends>

    <extensions defaultExtensionNs="com.intellij">
        <!-- Язык и тип файлов .http / .rest -->
        <fileType
                name="HTTPRequestCE"
                implementationClass="com.example.httpclient.HttpFileType"
                fieldName="INSTANCE"
                language="HTTPRequestCE"
                extensions="http;rest"/>
        <lang.parserDefinition
                language="HTTPRequestCE"
                implementationClass="com.example.httpclient.HttpParserDefinition"/>
        <lang.syntaxHighlighterFactory
                language="HTTPRequestCE"
                implementationClass="com.example.httpclient.HttpSyntaxHighlighterFactory"/>

        <!-- Настройки плагина -->
        <applicationService
                serviceImplementation="com.example.httpclient.HttpClientSettingsState"/>
        <applicationConfigurable
                parentId="tools"
                instance="com.example.httpclient.HttpClientSettingsConfigurable"
                id="com.example.httpclient.HttpClientSettingsConfigurable"
                displayName="HTTP Client CE"/>

        <!-- Уведомления и окно результатов HTTP Response -->
        <notificationGroup
                id="HTTP Client CE Notifications"
                displayType="BALLOON"/>
        <toolWindow
                id="HTTP Response"
                anchor="bottom"
                icon="AllIcons.Actions.Execute"
                factoryClass="com.example.httpclient.HttpResponseToolWindowFactory"/>

        <!-- Gutter-иконки запуска и Code Vision линзы -->
        <codeInsight.lineMarkerProvider
                language="HTTPRequestCE"
                implementationClass="com.example.httpclient.HttpRunLineMarkerProvider"/>
        <codeInsight.inlayProvider
                language="HTTPRequestCE"
                implementationClass="com.example.httpclient.HttpRequestCodeVisionProvider"/>

        <!-- Аннотатор: проверка захардкоженных секретов и неизвестных переменных {{unknownVar}} с QuickFix -->
        <annotator
                language="HTTPRequestCE"
                implementationClass="com.example.httpclient.HttpAnnotator"/>

        <!-- Навигация Ctrl+Click / Ctrl+B от {{var}} к месту объявления -->
        <gotoDeclarationHandler
                implementation="com.example.httpclient.HttpGotoDeclarationHandler"/>

        <!-- Автодополнение: переменные, HTTP-заголовки/MIME, GraphQL, gRPC Reflection, поля response.body -->
        <completion.contributor
                language="HTTPRequestCE"
                implementationClass="com.example.httpclient.HttpVariableCompletionContributor"/>
        <completion.contributor
                language="HTTPRequestCE"
                implementationClass="com.example.httpclient.HttpHeaderCompletionContributor"/>
        <completion.contributor
                language="HTTPRequestCE"
                implementationClass="com.example.httpclient.HttpGraphQlCompletionContributor"/>
        <completion.contributor
                language="HTTPRequestCE"
                implementationClass="com.example.httpclient.HttpGrpcCompletionContributor"/>
        <completion.contributor
                language="HTTPRequestCE"
                implementationClass="com.example.httpclient.HttpScriptResponseCompletionContributor"/>

        <!-- Форматирование кода (Ctrl+Alt+L), структура файла (Alt+7) и сворачивание блоков -->
        <lang.formatter
                language="HTTPRequestCE"
                implementationClass="com.example.httpclient.HttpFormattingModelBuilder"/>
        <postFormatProcessor
                implementation="com.example.httpclient.HttpPostFormatProcessor"/>
        <lang.psiStructureViewFactory
                language="HTTPRequestCE"
                implementationClass="com.example.httpclient.HttpStructureViewFactory"/>
        <lang.foldingBuilder
                language="HTTPRequestCE"
                implementationClass="com.example.httpclient.HttpFoldingBuilder"/>
    </extensions>

    <actions>
        <action
                id="com.example.httpclient.RunHttpRequestAction"
                class="com.example.httpclient.RunHttpRequestAction"
                text="Run HTTP / GraphQL / gRPC / WS Request"
                description="Execute request under caret"
                icon="AllIcons.Actions.Execute">
            <keyboard-shortcut keymap="$default" first-keystroke="ctrl ENTER"/>
            <keyboard-shortcut keymap="Mac OS X" first-keystroke="meta ENTER"/>
            <add-to-group group-id="EditorPopupMenu" anchor="first"/>
        </action>
        <action
                id="com.example.httpclient.PreviewHttpRequestAction"
                class="com.example.httpclient.PreviewHttpRequestAction"
                text="Preview Rendered HTTP Request"
                description="Render variables, auth, and cookies without sending the request"
                icon="AllIcons.Actions.Preview">
            <add-to-group group-id="EditorPopupMenu" anchor="after" relative-to-action="com.example.httpclient.RunHttpRequestAction"/>
        </action>

        <action
                id="com.example.httpclient.LoadGraphQlSchemaAction"
                class="com.example.httpclient.LoadGraphQlSchemaAction"
                text="Load GraphQL Schema (Introspection)"
                icon="AllIcons.Actions.Refresh">
            <add-to-group group-id="EditorPopupMenu" anchor="last"/>
        </action>
        <action
                id="com.example.httpclient.LoadGrpcReflectionSchemaAction"
                class="com.example.httpclient.LoadGrpcReflectionSchemaAction"
                text="Load gRPC Schema (Server Reflection)"
                icon="AllIcons.Actions.Refresh">
            <add-to-group group-id="EditorPopupMenu" anchor="last"/>
        </action>

        <action
                id="com.example.httpclient.ImportCurlAction"
                class="com.example.httpclient.ImportCurlAction"
                text="Paste cURL as HTTP Request"
                icon="AllIcons.Actions.MenuPaste">
            <add-to-group group-id="EditorPopupMenu" anchor="last"/>
        </action>
        <action
                id="com.example.httpclient.ImportPostmanCollectionAction"
                class="com.example.httpclient.ImportPostmanCollectionAction"
                text="Import Postman Collection v2.1 to .http"
                icon="AllIcons.ToolbarDecorator.Import">
            <add-to-group group-id="ProjectViewPopupMenu" anchor="last"/>
            <add-to-group group-id="EditorPopupMenu" anchor="last"/>
        </action>
        <action
                id="com.example.httpclient.ImportHarToHttpAction"
                class="com.example.httpclient.ImportHarToHttpAction"
                text="Import HAR Archive (*.har) to .http"
                icon="AllIcons.ToolbarDecorator.Import">
            <add-to-group group-id="ProjectViewPopupMenu" anchor="last"/>
            <add-to-group group-id="EditorPopupMenu" anchor="last"/>
        </action>

        <action
                id="com.example.httpclient.ExportHttpToPostmanCollectionAction"
                class="com.example.httpclient.ExportHttpToPostmanCollectionAction"
                text="Export .http to Postman Collection v2.1"
                icon="AllIcons.ToolbarDecorator.Export">
            <add-to-group group-id="ProjectViewPopupMenu" anchor="last"/>
            <add-to-group group-id="EditorPopupMenu" anchor="last"/>
        </action>
        <action
                id="com.example.httpclient.ExportHttpToSwaggerUiAction"
                class="com.example.httpclient.ExportHttpToSwaggerUiAction"
                text="Export .http to Swagger UI Interactive Portal"
                icon="AllIcons.Nodes.PpWeb">
            <add-to-group group-id="ProjectViewPopupMenu" anchor="last"/>
            <add-to-group group-id="EditorPopupMenu" anchor="last"/>
        </action>
        <action
                id="com.example.httpclient.ExportHttpToRedocPortalAction"
                class="com.example.httpclient.ExportHttpToRedocPortalAction"
                text="Export .http to Redoc Documentation Portal"
                icon="AllIcons.Nodes.PpWeb">
            <add-to-group group-id="ProjectViewPopupMenu" anchor="last"/>
            <add-to-group group-id="EditorPopupMenu" anchor="last"/>
        </action>
        <action
                id="com.example.httpclient.ExportHttpToPlaywrightAction"
                class="com.example.httpclient.ExportHttpToPlaywrightAction"
                text="Generate Playwright API Tests (*.spec.ts)"
                icon="AllIcons.RunConfigurations.TestState.Run">
            <add-to-group group-id="ProjectViewPopupMenu" anchor="last"/>
            <add-to-group group-id="EditorPopupMenu" anchor="last"/>
        </action>
        <action
                id="com.example.httpclient.ExportHttpToRestAssuredAction"
                class="com.example.httpclient.ExportHttpToRestAssuredAction"
                text="Generate JUnit 5 + REST Assured Tests..."
                icon="AllIcons.RunConfigurations.TestState.Run">
            <add-to-group group-id="ProjectViewPopupMenu" anchor="last"/>
            <add-to-group group-id="EditorPopupMenu" anchor="last"/>
        </action>
    </actions>
</idea-plugin>
EOF

echo "=== [5/6] Подготовка Gradle Wrapper ==="
if [ ! -f "./gradlew" ]; then
    if command -v gradle >/dev/null 2>&1; then
        echo "Генерация Gradle Wrapper через системный gradle..."
        gradle wrapper --gradle-version "$GRADLE_VERSION"
    else
        echo "Системный gradle не найден. Скачиваем Gradle $GRADLE_VERSION во временную папку..."
        TMP_DIR=$(mktemp -d)
        trap 'rm -rf "$TMP_DIR"' EXIT
        curl -fL "https://services.gradle.org/distributions/gradle-${GRADLE_VERSION}-bin.zip" -o "$TMP_DIR/gradle.zip"
        unzip -q "$TMP_DIR/gradle.zip" -d "$TMP_DIR"
        "$TMP_DIR/gradle-${GRADLE_VERSION}/bin/gradle" wrapper --gradle-version "$GRADLE_VERSION"
    fi
fi
chmod +x ./gradlew

echo "=== [6/6] Проверка наличия исходников и сборка ZIP-дистрибутива ==="
KT_COUNT=$(find src/main/kotlin -name "*.kt" | wc -l | tr -d ' ')
if [ "$KT_COUNT" -eq 0 ]; then
    echo "ВНИМАНИЕ: В каталоге src/main/kotlin/com/example/httpclient/ пока нет .kt файлов."
    echo "Поместите в него файлы исходного кода плагина и запустите: ./gradlew clean test buildPlugin"
    exit 0
fi

echo "Найдено файлов исходного кода: $KT_COUNT. Запускаем компиляцию, тесты и упаковку..."
./gradlew clean test buildPlugin

echo ""
echo "==================================================================="
echo "Сборка успешно завершена!"
echo "Готовый архив плагина для установки в IntelliJ IDEA Community:"
ls -lh build/distributions/*.zip
echo "Установка: Settings -> Plugins -> (шестерёнка) -> Install Plugin from Disk..."
echo "==================================================================="
