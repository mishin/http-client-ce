package com.example.httpclient

import com.intellij.lexer.LexerBase
import com.intellij.psi.tree.IElementType

class HttpLexer : LexerBase() {
    private var buffer: CharSequence = ""
    private var startOffset = 0
    private var endOffset = 0
    private var tokenStart = 0
    private var tokenEnd = 0
    private var currentToken: IElementType? = null

    // Состояния парсинга строки/блока:
    // 0 = начало новой строки (ожидание метода, заголовка, комментария или пустой строки)
    // 1 = после HTTP-метода (читаем URL)
    // 2 = после имени заголовка (читаем двоеточие)
    // 3 = значение заголовка или переменной
    // 4 = внутри тела запроса (после пустой строки до следующего ###)
    // 5 = внутри пост-скрипта > {% ... %}
    private var state = 0

    override fun start(buffer: CharSequence, startOffset: Int, endOffset: Int, initialState: Int) {
        this.buffer = buffer
        this.startOffset = startOffset
        this.endOffset = endOffset
        this.tokenStart = startOffset
        this.tokenEnd = startOffset
        this.state = initialState
        advance()
    }

    override fun getState(): Int = state
    override fun getTokenType(): IElementType? = currentToken
    override fun getTokenStart(): Int = tokenStart
    override fun getTokenEnd(): Int = tokenEnd
    override fun getBufferSequence(): CharSequence = buffer
    override fun getBufferEnd(): Int = endOffset

    override fun advance() {
        tokenStart = tokenEnd
        if (tokenStart >= endOffset) {
            currentToken = null
            return
        }

        val ch = buffer[tokenStart]

        // Перевод строки сбрасывает внутристрочные состояния (URL, значение заголовка)
        if (ch == '\n' || ch == '\r') {
            tokenEnd = tokenStart + 1
            if (ch == '\r' && tokenEnd < endOffset && buffer[tokenEnd] == '\n') {
                tokenEnd++
            }
            if (state != 4 && state != 5) {
                state = 0
            }
            currentToken = HttpTokenTypes.TEXT
            return
        }

        val lineEnd = findLineEnd(tokenStart)
        val lineText = buffer.subSequence(tokenStart, lineEnd).toString()
        val trimmed = lineText.trim()

        // Разделитель ### всегда сбрасывает состояние тела/скрипта
        if ((state == 0 || state == 4 || state == 5) && isAtLineStart(tokenStart) && trimmed.startsWith("###")) {
            tokenEnd = lineEnd
            state = 0
            currentToken = HttpTokenTypes.SEPARATOR
            return
        }

        // Внутри пост-скрипта > {% ... %}
        if (state == 5) {
            tokenEnd = lineEnd
            if (trimmed.endsWith("%}")) {
                state = 0
            }
            currentToken = HttpTokenTypes.SCRIPT_BLOCK
            return
        }

        // Начало пост-скрипта
        if (isAtLineStart(tokenStart) && trimmed.startsWith("> {%")) {
            tokenEnd = lineEnd
            state = if (trimmed.endsWith("%}")) 0 else 5
            currentToken = HttpTokenTypes.SCRIPT_BLOCK
            return
        }

        // Если мы в начале строки в секции заголовков
        if (state == 0 && isAtLineStart(tokenStart)) {
            if (trimmed.isEmpty()) {
                // Пустая строка переводит блок в режим тела запроса (если до этого был запрос)
                tokenEnd = lineEnd
                state = 4
                currentToken = HttpTokenTypes.TEXT
                return
            }

            if (trimmed.startsWith("#") || trimmed.startsWith("//")) {
                tokenEnd = lineEnd
                currentToken = HttpTokenTypes.COMMENT
                return
            }

            // Объявление переменной @var = value
            if (trimmed.startsWith("@")) {
                val eqIdx = lineText.indexOf('=')
                if (eqIdx > 0) {
                    tokenEnd = tokenStart + eqIdx
                    state = 2
                    currentToken = HttpTokenTypes.VAR_DECL
                    return
                }
            }

            // Проверка HTTP-метода в начале строки
            val firstWordMatch = Regex("^\\s*(${HttpParser.HTTP_METHODS.joinToString("|")})(?=\\s|$)").find(lineText)
            if (firstWordMatch != null) {
                val leadingSpaces = firstWordMatch.range.first + firstWordMatch.value.indexOfFirst { !it.isWhitespace() }
                if (leadingSpaces > 0) {
                    tokenEnd = tokenStart + leadingSpaces
                    currentToken = HttpTokenTypes.TEXT
                } else {
                    tokenEnd = tokenStart + firstWordMatch.value.length
                    state = 1
                    currentToken = HttpTokenTypes.METHOD
                }
                return
            }

            // Заголовок вида Key: Value
            val colonIdx = lineText.indexOf(':')
            if (colonIdx > 0 && !lineText.substring(0, colonIdx).contains(' ')) {
                tokenEnd = tokenStart + colonIdx
                state = 2
                currentToken = HttpTokenTypes.HEADER_KEY
                return
            }
        }

        // Разделители : или = после ключа заголовка / переменной
        if (state == 2) {
            if (ch == ':') {
                tokenEnd = tokenStart + 1
                state = 3
                currentToken = HttpTokenTypes.COLON
                return
            }
            if (ch == '=') {
                tokenEnd = tokenStart + 1
                state = 3
                currentToken = HttpTokenTypes.EQUALS
                return
            }
        }

        // Подсветка переменных {{...}} внутри URL (1), значений заголовков (3) и тела запроса (4)
        val braceStart = lineText.indexOf("{{")
        if (braceStart == 0) {
            val braceEnd = lineText.indexOf("}}", startIndex = 2)
            if (braceEnd != -1) {
                tokenEnd = tokenStart + braceEnd + 2
                currentToken = HttpTokenTypes.VARIABLE
                return
            }
        }

        // Читаем кусок текста до ближайшего "{{" или до конца строки
        val nextStop = if (braceStart > 0) tokenStart + braceStart else lineEnd
        tokenEnd = nextStop
        currentToken = when (state) {
            1 -> HttpTokenTypes.URL
            3 -> HttpTokenTypes.HEADER_VALUE
            else -> HttpTokenTypes.TEXT
        }
    }

    private fun findLineEnd(offset: Int): Int {
        var idx = offset
        while (idx < endOffset && buffer[idx] != '\n' && buffer[idx] != '\r') {
            idx++
        }
        return idx
    }

    private fun isAtLineStart(offset: Int): Boolean {
        return offset == 0 || buffer[offset - 1] == '\n' || buffer[offset - 1] == '\r'
    }
}
