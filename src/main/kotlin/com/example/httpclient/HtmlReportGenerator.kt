package com.example.httpclient

import java.time.ZoneId
import java.time.format.DateTimeFormatter

object HtmlReportGenerator {

    private val TIMESTAMP_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss z")
        .withZone(ZoneId.systemDefault())

    /**
     * Генерирует автономный (self-contained) стилизованный HTML-отчёт по списку записей выполнения.
     */
    fun generateReport(
        entries: List<HttpHistoryEntry>,
        reportTitle: String = "HTTP Client CE — Execution Report",
        environmentName: String? = null
    ): String {
        // Исключаем служебную сводную запись SUMMARY, если она присутствует в истории
        val requestEntries = entries.filterNot { it.request.method.equals("SUMMARY", ignoreCase = true) }

        val totalCount = requestEntries.size
        val passedCount = requestEntries.count { (it.statusCode ?: 0) in 200..299 || it.statusCode == 101 }
        val clientErrorCount = requestEntries.count { (it.statusCode ?: 0) in 400..499 }
        val serverOrNetErrorCount = requestEntries.count { (it.statusCode ?: 500) >= 500 }
        val totalDurationMs = requestEntries.sumOf { it.elapsedMs }
        val avgDurationMs = if (totalCount > 0) totalDurationMs / totalCount else 0L
        val totalBytes = requestEntries.sumOf { it.responseSizeBytes ?: 0L }
        val passRatePercent = if (totalCount > 0) (passedCount * 100) / totalCount else 0

        val generatedAt = TIMESTAMP_FORMATTER.format(java.time.Instant.now())
        val envBadge = environmentName?.takeIf { it.isNotBlank() }?.let { escapeHtml(it) } ?: "No Environment"

        return buildString {
            appendLine("<!DOCTYPE html>")
            appendLine("<html lang=\"en\">")
            appendLine("<head>")
            appendLine("  <meta charset=\"UTF-8\">")
            appendLine("  <meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\">")
            appendLine("  <title>${escapeHtml(reportTitle)}</title>")
            appendLine("  <style>")
            appendLine(EMBEDDED_CSS)
            appendLine("  </style>")
            appendLine("</head>")
            appendLine("<body>")
            appendLine("  <div class=\"container\">")

            // Шапка отчёта
            appendLine("    <header class=\"report-header\">")
            appendLine("      <div>")
            appendLine("        <h1>${escapeHtml(reportTitle)}</h1>")
            appendLine("        <p class=\"subtitle\">Generated at $generatedAt &bull; Environment: <span class=\"env-pill\">$envBadge</span></p>")
            appendLine("      </div>")
            appendLine("      <div class=\"pass-rate-box\">")
            appendLine("        <span class=\"pass-rate-value\">$passRatePercent%</span>")
            appendLine("        <span class=\"pass-rate-label\">Pass Rate</span>")
            appendLine("      </div>")
            appendLine("    </header>")

            // KPI карточки
            appendLine("    <section class=\"kpi-grid\">")
            appendLine(renderKpiCard("Total Requests", totalCount.toString(), "kpi-neutral"))
            appendLine(renderKpiCard("Passed (2xx)", passedCount.toString(), "kpi-success"))
            appendLine(renderKpiCard("Client Errors (4xx)", clientErrorCount.toString(), "kpi-warn"))
            appendLine(renderKpiCard("Server / Net Errors", serverOrNetErrorCount.toString(), "kpi-danger"))
            appendLine(renderKpiCard("Total / Avg Time", "${totalDurationMs} ms / ${avgDurationMs} ms", "kpi-neutral"))
            appendLine(renderKpiCard("Total Payload", HttpSizeFormatter.formatBytes(totalBytes), "kpi-neutral"))
            appendLine("    </section>")

            // Панель фильтров и поиска
            appendLine("    <section class=\"toolbar\">")
            appendLine("      <div class=\"filter-buttons\" role=\"group\" aria-label=\"Filter by status\">")
            appendLine("        <button class=\"filter-btn active\" data-filter=\"all\">All ($totalCount)</button>")
            appendLine("        <button class=\"filter-btn\" data-filter=\"passed\">Passed ($passedCount)</button>")
            appendLine("        <button class=\"filter-btn\" data-filter=\"client-err\">4xx ($clientErrorCount)</button>")
            appendLine("        <button class=\"filter-btn\" data-filter=\"server-err\">5xx / Error ($serverOrNetErrorCount)</button>")
            appendLine("        <button class=\"filter-btn\" data-filter=\"slow\">Slow (&gt; 500 ms)</button>")
            appendLine("      </div>")
            appendLine("      <div class=\"search-box\">")
            appendLine("        <input type=\"search\" id=\"searchInput\" placeholder=\"Filter by URL, method, or body...\" />")
            appendLine("        <button type=\"button\" id=\"toggleAllBtn\" class=\"secondary-btn\">Expand All</button>")
            appendLine("      </div>")
            appendLine("    </section>")

            // Список карточек запросов
            appendLine("    <main id=\"entriesList\" class=\"entries-list\">")
            if (requestEntries.isEmpty()) {
                appendLine("      <div class=\"empty-state\">No HTTP requests recorded in this execution session.</div>")
            } else {
                for ((idx, entry) in requestEntries.withIndex()) {
                    appendLine(renderEntryCard(idx + 1, entry))
                }
            }
            appendLine("    </main>")
            appendLine("  </div>")

            appendLine("  <script>")
            appendLine(EMBEDDED_JS)
            appendLine("  </script>")
            appendLine("</body>")
            appendLine("</html>")
        }
    }

    private fun renderKpiCard(label: String, value: String, toneClass: String): String {
        return """
            <div class="kpi-card $toneClass">
              <div class="kpi-value">${escapeHtml(value)}</div>
              <div class="kpi-label">${escapeHtml(label)}</div>
            </div>
        """.trimIndent()
    }

    private fun renderEntryCard(index: Int, entry: HttpHistoryEntry): String {
        val code = entry.statusCode
        val category = when {
            code != null && (code in 200..299 || code == 101) -> "passed"
            code != null && code in 400..499 -> "client-err"
            else -> "server-err"
        }
        val isSlow = entry.elapsedMs > 500L
        val statusBadgeClass = when (category) {
            "passed" -> "badge-success"
            "client-err" -> "badge-warn"
            else -> "badge-danger"
        }
        val statusLabel = code?.toString() ?: "ERR"
        val methodUpper = entry.request.method.uppercase()
        val durationClass = when {
            entry.elapsedMs > 1000L -> "time-slow"
            entry.elapsedMs > 300L -> "time-med"
            else -> "time-fast"
        }
        val sizeStr = entry.responseSizeBytes?.let { HttpSizeFormatter.formatBytes(it) } ?: "0 B"
        val titleSuffix = entry.request.name?.takeIf { it.isNotBlank() }?.let { " — ${escapeHtml(it)}" }.orEmpty()

        val requestDump = buildString {
            appendLine("${entry.request.method} ${entry.request.url}")
            for ((k, v) in entry.request.headers) {
                appendLine("$k: $v")
            }
            if (!entry.request.body.isNullOrBlank()) {
                appendLine()
                appendLine(entry.request.body)
            }
        }.trimEnd()

        val openAttr = if (category != "passed") " open" else ""

        return buildString {
            appendLine(
                "      <details class=\"entry-card\" data-status=\"$category\" data-slow=\"$isSlow\" data-duration=\"${entry.elapsedMs}\"$openAttr>"
            )
            appendLine("        <summary class=\"entry-summary\">")
            appendLine("          <span class=\"entry-index\">#$index</span>")
            appendLine("          <span class=\"method-badge method-${methodUpper.lowercase()}\">${escapeHtml(methodUpper)}</span>")
            appendLine("          <span class=\"entry-url\">${escapeHtml(entry.request.url)}<span class=\"entry-name\">$titleSuffix</span></span>")
            appendLine("          <span class=\"entry-metrics\">")
            appendLine("            <span class=\"metric-pill $durationClass\">${entry.elapsedMs} ms</span>")
            appendLine("            <span class=\"metric-pill size-pill\">${escapeHtml(sizeStr)}</span>")
            appendLine("            <span class=\"status-badge $statusBadgeClass\">$statusLabel</span>")
            appendLine("          </span>")
            appendLine("        </summary>")
            appendLine("        <div class=\"entry-body\">")
            appendLine("          <div class=\"split-panes\">")
            appendLine("            <div class=\"pane\">")
            appendLine("              <div class=\"pane-title\">Request</div>")
            appendLine("              <pre class=\"code-block\">${escapeHtml(requestDump)}</pre>")
            appendLine("            </div>")
            appendLine("            <div class=\"pane\">")
            appendLine("              <div class=\"pane-title\">Response &amp; Assertions</div>")
            appendLine("              <pre class=\"code-block\">${escapeHtml(entry.formattedOutput.trimEnd())}</pre>")
            appendLine("            </div>")
            appendLine("          </div>")
            appendLine("        </div>")
            appendLine("      </details>")
        }.trimEnd()
    }

    internal fun escapeHtml(text: String): String {
        val sb = StringBuilder(text.length + 16)
        for (ch in text) {
            when (ch) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&quot;")
                '\'' -> sb.append("&#39;")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private val EMBEDDED_CSS = """
        :root {
          --bg: #0f172a;
          --surface: #1e293b;
          --surface-alt: #0b1220;
          --border: #334155;
          --text: #f1f5f9;
          --muted: #94a3b8;
          --accent: #38bdf8;
          --success: #22c55e;
          --warn: #f59e0b;
          --danger: #ef4444;
        }
        * { box-sizing: border-box; }
        body {
          margin: 0;
          font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, Inter, sans-serif;
          background: var(--bg);
          color: var(--text);
          line-height: 1.5;
        }
        .container { max-width: 1280px; margin: 0 auto; padding: 24px; }
        .report-header {
          display: flex; justify-content: space-between; align-items: center;
          padding: 20px 24px; background: var(--surface);
          border: 1px solid var(--border); border-radius: 12px; margin-bottom: 20px;
        }
        .report-header h1 { margin: 0 0 6px 0; font-size: 1.4rem; }
        .subtitle { margin: 0; color: var(--muted); font-size: 0.9rem; }
        .env-pill {
          background: rgba(56, 189, 248, 0.15); color: var(--accent);
          padding: 2px 8px; border-radius: 6px; font-weight: 600;
        }
        .pass-rate-box { text-align: right; }
        .pass-rate-value { display: block; font-size: 1.8rem; font-weight: 700; color: var(--success); }
        .pass-rate-label { font-size: 0.8rem; color: var(--muted); text-transform: uppercase; letter-spacing: 0.05em; }
        .kpi-grid {
          display: grid; grid-template-columns: repeat(auto-fit, minmax(175px, 1fr));
          gap: 12px; margin-bottom: 20px;
        }
        .kpi-card {
          background: var(--surface); border: 1px solid var(--border);
          border-radius: 10px; padding: 14px 16px;
        }
        .kpi-value { font-size: 1.25rem; font-weight: 700; }
        .kpi-label { font-size: 0.8rem; color: var(--muted); margin-top: 4px; }
        .kpi-success .kpi-value { color: var(--success); }
        .kpi-warn .kpi-value { color: var(--warn); }
        .kpi-danger .kpi-value { color: var(--danger); }
        .toolbar {
          display: flex; flex-wrap: wrap; gap: 12px; justify-content: space-between;
          align-items: center; margin-bottom: 16px;
        }
        .filter-buttons { display: flex; flex-wrap: wrap; gap: 8px; }
        .filter-btn, .secondary-btn {
          background: var(--surface); color: var(--text); border: 1px solid var(--border);
          padding: 7px 14px; border-radius: 8px; cursor: pointer; font-size: 0.85rem; font-weight: 500;
        }
        .filter-btn:hover, .secondary-btn:hover { border-color: var(--accent); }
        .filter-btn.active { background: var(--accent); color: #0f172a; border-color: var(--accent); font-weight: 600; }
        .search-box { display: flex; gap: 8px; flex: 1; max-width: 420px; }
        #searchInput {
          width: 100%; background: var(--surface); color: var(--text);
          border: 1px solid var(--border); border-radius: 8px; padding: 7px 12px; font-size: 0.85rem;
        }
        .entries-list { display: flex; flex-direction: column; gap: 10px; }
        .entry-card {
          background: var(--surface); border: 1px solid var(--border);
          border-radius: 10px; overflow: hidden;
        }
        .entry-summary {
          display: flex; align-items: center; gap: 10px; padding: 12px 16px;
          cursor: pointer; list-style: none; user-select: none;
        }
        .entry-summary::-webkit-details-marker { display: none; }
        .entry-index { color: var(--muted); font-size: 0.8rem; min-width: 28px; }
        .method-badge {
          font-size: 0.75rem; font-weight: 700; padding: 3px 8px; border-radius: 6px;
          background: rgba(148, 163, 184, 0.2); min-width: 64px; text-align: center;
        }
        .method-get { background: rgba(34, 197, 94, 0.18); color: #4ade80; }
        .method-post { background: rgba(56, 189, 248, 0.18); color: #38bdf8; }
        .method-put, .method-patch { background: rgba(245, 158, 11, 0.18); color: #fbbf24; }
        .method-delete { background: rgba(239, 68, 68, 0.18); color: #f87171; }
        .entry-url { flex: 1; font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; font-size: 0.88rem; word-break: break-all; }
        .entry-name { color: var(--muted); font-family: inherit; }
        .entry-metrics { display: flex; align-items: center; gap: 8px; }
        .metric-pill {
          font-size: 0.78rem; padding: 2px 8px; border-radius: 6px;
          background: var(--surface-alt); color: var(--muted);
        }
        .time-fast { color: #4ade80; }
        .time-med { color: #fbbf24; }
        .time-slow { color: #f87171; font-weight: 600; }
        .status-badge { font-size: 0.78rem; font-weight: 700; padding: 3px 9px; border-radius: 6px; }
        .badge-success { background: rgba(34, 197, 94, 0.2); color: #4ade80; }
        .badge-warn { background: rgba(245, 158, 11, 0.2); color: #fbbf24; }
        .badge-danger { background: rgba(239, 68, 68, 0.2); color: #f87171; }
        .entry-body { border-top: 1px solid var(--border); padding: 14px 16px; background: var(--surface-alt); }
        .split-panes { display: grid; grid-template-columns: 1fr 1fr; gap: 14px; }
        @media (max-width: 900px) { .split-panes { grid-template-columns: 1fr; } }
        .pane-title { font-size: 0.78rem; font-weight: 600; color: var(--muted); text-transform: uppercase; margin-bottom: 6px; }
        .code-block {
          margin: 0; padding: 12px; background: #060b14; border: 1px solid #1e293b;
          border-radius: 8px; font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
          font-size: 0.8rem; overflow-x: auto; max-height: 380px; white-space: pre-wrap; word-break: break-word;
        }
        .empty-state { text-align: center; padding: 40px; color: var(--muted); background: var(--surface); border-radius: 10px; }
    """.trimIndent()

    private val EMBEDDED_JS = """
        (function() {
          let currentFilter = 'all';
          const filterButtons = document.querySelectorAll('.filter-btn');
          const searchInput = document.getElementById('searchInput');
          const cards = document.querySelectorAll('.entry-card');
          const toggleAllBtn = document.getElementById('toggleAllBtn');
          let allExpanded = false;

          function applyFilters() {
            const query = (searchInput.value || '').trim().toLowerCase();
            cards.forEach(card => {
              const status = card.getAttribute('data-status');
              const isSlow = card.getAttribute('data-slow') === 'true';
              const matchesStatus =
                currentFilter === 'all' ||
                (currentFilter === 'slow' && isSlow) ||
                status === currentFilter;
              const matchesText = !query || card.textContent.toLowerCase().includes(query);
              card.style.display = (matchesStatus && matchesText) ? '' : 'none';
            });
          }

          filterButtons.forEach(btn => {
            btn.addEventListener('click', () => {
              filterButtons.forEach(b => b.classList.remove('active'));
              btn.classList.add('active');
              currentFilter = btn.getAttribute('data-filter');
              applyFilters();
            });
          });

          if (searchInput) {
            searchInput.addEventListener('input', applyFilters);
          }

          if (toggleAllBtn) {
            toggleAllBtn.addEventListener('click', () => {
              allExpanded = !allExpanded;
              cards.forEach(c => { c.open = allExpanded; });
              toggleAllBtn.textContent = allExpanded ? 'Collapse All' : 'Expand All';
            });
          }
        })();
    """.trimIndent()
}





