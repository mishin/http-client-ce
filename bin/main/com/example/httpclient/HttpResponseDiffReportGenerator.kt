package com.example.httpclient

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

object HttpResponseDiffReportGenerator {

    private val GENERATED_AT_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss z")
        .withZone(ZoneId.systemDefault())

    /**
     * Генерирует структурированный Markdown-отчёт сравнения двух ответов
     * с таблицами метрик, изменённых/добавленных/удалённых JSON-полей и заголовков.
     */
    fun generateMarkdownReport(
        diff: HttpResponseDiffSummary,
        reportTitle: String = "HTTP Response Diff Report"
    ): String {
        val base = diff.baseline
        val cand = diff.candidate
        val latencyDeltaMs = cand.elapsedMs - base.elapsedMs
        val latencyDeltaStr = if (latencyDeltaMs >= 0) "+${latencyDeltaMs} ms" else "${latencyDeltaMs} ms"

        return buildString {
            appendLine("# $reportTitle")
            appendLine()
            appendLine("- **Generated:** ${GENERATED_AT_FMT.format(Instant.now())}")
            appendLine("- **Verdict:** ${if (diff.hasAnyDifference) "Differences Detected" else "Identical Responses"}")
            appendLine("- **JSON Field Changes:** `${diff.jsonFieldDiffs.size}` total (`+${diff.addedCount}` added, `-${diff.removedCount}` removed, `~${diff.modifiedCount}` modified)")
            appendLine()

            appendLine("## 1. Execution & Endpoint Comparison")
            appendLine()
            appendLine("| Metric | ${escapeMdCell(base.label)} | ${escapeMdCell(cand.label)} | Delta |")
            appendLine("| :--- | :--- | :--- | :--- |")
            appendLine("| **Request** | `${base.method} ${escapeMdCell(base.url)}` | `${cand.method} ${escapeMdCell(cand.url)}` | — |")
            appendLine("| **HTTP Status** | `${base.statusCode ?: "ERR"}` | `${cand.statusCode ?: "ERR"}` | ${if (base.statusCode == cand.statusCode) "Same" else "Changed"} |")
            appendLine("| **Latency** | `${base.elapsedMs} ms` | `${cand.elapsedMs} ms` | `$latencyDeltaStr` |")
            appendLine("| **Payload Size** | `${base.sizeBytes} B` | `${cand.sizeBytes} B` | `${cand.sizeBytes - base.sizeBytes} B` |")
            appendLine()

            appendLine("## 2. JSON Payload Field Diff")
            appendLine()
            if (diff.jsonFieldDiffs.isEmpty()) {
                appendLine("_No JSON field differences found between the two responses._")
            } else {
                appendLine("| Change | JSON Path | Type | ${escapeMdCell(base.label)} | ${escapeMdCell(cand.label)} |")
                appendLine("| :--- | :--- | :--- | :--- | :--- |")
                for (entry in diff.jsonFieldDiffs) {
                    val typeTransition = when (entry.changeType) {
                        JsonDiffChangeType.ADDED -> "`${entry.newType ?: "any"}`"
                        JsonDiffChangeType.REMOVED -> "`${entry.oldType ?: "any"}`"
                        JsonDiffChangeType.MODIFIED -> if (entry.oldType == entry.newType) {
                            "`${entry.newType ?: "any"}`"
                        } else {
                            "`${entry.oldType}` -> `${entry.newType}`"
                        }
                    }
                    val oldCell = entry.oldValue?.let { "`${escapeMdCell(it)}`" } ?: "—"
                    val newCell = entry.newValue?.let { "`${escapeMdCell(it)}`" } ?: "—"
                    appendLine("| **${entry.changeType.badgeText}** | `${escapeMdCell(entry.jsonPath)}` | $typeTransition | $oldCell | $newCell |")
                }
            }
            appendLine()

            appendLine("## 3. Response Headers Diff")
            appendLine()
            if (diff.headerDiffs.isEmpty()) {
                appendLine("_All response headers are identical._")
            } else {
                appendLine("| Change | Header | ${escapeMdCell(base.label)} | ${escapeMdCell(cand.label)} |")
                appendLine("| :--- | :--- | :--- | :--- |")
                for (h in diff.headerDiffs) {
                    val oldCell = h.oldValue?.let { "`${escapeMdCell(it)}`" } ?: "—"
                    val newCell = h.newValue?.let { "`${escapeMdCell(it)}`" } ?: "—"
                    appendLine("| **${h.changeType.badgeText}** | `${escapeMdCell(h.headerName)}` | $oldCell | $newCell |")
                }
            }
        }.trimEnd() + "\n"
    }

    /**
     * Генерирует автономный интерактивный HTML-отчёт сравнения двух ответов
     * с фильтрами (All / Added / Removed / Modified), поиском по JSON Path и копированием Markdown.
     */
    fun generateHtmlReport(
        diff: HttpResponseDiffSummary,
        reportTitle: String = "HTTP Response Diff Report"
    ): String {
        val escapedTitle = HtmlReportGenerator.escapeHtml(reportTitle)
        val markdownPayload = generateMarkdownReport(diff, reportTitle)
        val safeMdScriptJson = HttpToRedocPortalGenerator.escapeJsonForInlineScript(
            com.google.gson.Gson().toJson(markdownPayload)
        )

        val base = diff.baseline
        val cand = diff.candidate
        val latencyDeltaMs = cand.elapsedMs - base.elapsedMs
        val latencyDeltaLabel = if (latencyDeltaMs >= 0) "+${latencyDeltaMs} ms" else "${latencyDeltaMs} ms"

        val jsonRowsHtml = if (diff.jsonFieldDiffs.isEmpty()) {
            """<tr><td colspan="5" class="empty-cell">No JSON field differences detected.</td></tr>"""
        } else {
            diff.jsonFieldDiffs.joinToString("\n") { entry ->
                val filterKey = entry.changeType.name.lowercase()
                val badgeClass = when (entry.changeType) {
                    JsonDiffChangeType.ADDED -> "badge-added"
                    JsonDiffChangeType.REMOVED -> "badge-removed"
                    JsonDiffChangeType.MODIFIED -> "badge-modified"
                }
                val typeStr = when (entry.changeType) {
                    JsonDiffChangeType.ADDED -> entry.newType.orEmpty()
                    JsonDiffChangeType.REMOVED -> entry.oldType.orEmpty()
                    JsonDiffChangeType.MODIFIED -> if (entry.oldType == entry.newType) {
                        entry.newType.orEmpty()
                    } else {
                        "${entry.oldType} -> ${entry.newType}"
                    }
                }
                """
                <tr class="diff-row" data-change-type="$filterKey" data-json-path="${HtmlReportGenerator.escapeHtml(entry.jsonPath.lowercase())}">
                  <td><span class="badge $badgeClass">${HtmlReportGenerator.escapeHtml(entry.changeType.badgeText)}</span></td>
                  <td class="mono">${HtmlReportGenerator.escapeHtml(entry.jsonPath)}</td>
                  <td class="mono muted">${HtmlReportGenerator.escapeHtml(typeStr)}</td>
                  <td class="mono val-old">${HtmlReportGenerator.escapeHtml(entry.oldValue ?: "—")}</td>
                  <td class="mono val-new">${HtmlReportGenerator.escapeHtml(entry.newValue ?: "—")}</td>
                </tr>
                """.trimIndent()
            }
        }

        val headerRowsHtml = if (diff.headerDiffs.isEmpty()) {
            """<tr><td colspan="4" class="empty-cell">All response headers are identical.</td></tr>"""
        } else {
            diff.headerDiffs.joinToString("\n") { h ->
                val badgeClass = when (h.changeType) {
                    JsonDiffChangeType.ADDED -> "badge-added"
                    JsonDiffChangeType.REMOVED -> "badge-removed"
                    JsonDiffChangeType.MODIFIED -> "badge-modified"
                }
                """
                <tr>
                  <td><span class="badge $badgeClass">${HtmlReportGenerator.escapeHtml(h.changeType.badgeText)}</span></td>
                  <td class="mono">${HtmlReportGenerator.escapeHtml(h.headerName)}</td>
                  <td class="mono val-old">${HtmlReportGenerator.escapeHtml(h.oldValue ?: "—")}</td>
                  <td class="mono val-new">${HtmlReportGenerator.escapeHtml(h.newValue ?: "—")}</td>
                </tr>
                """.trimIndent()
            }
        }

        return """
            <!DOCTYPE html>
            <html lang="en">
            <head>
              <meta charset="UTF-8" />
              <meta name="viewport" content="width=device-width, initial-scale=1.0" />
              <title>$escapedTitle</title>
              <style>
                * { box-sizing: border-box; }
                body {
                  margin: 0;
                  padding: 24px;
                  font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, Inter, sans-serif;
                  background: #0f172a;
                  color: #e2e8f0;
                }
                .container { max-width: 1200px; margin: 0 auto; }
                .header-bar {
                  display: flex;
                  flex-wrap: wrap;
                  justify-content: space-between;
                  align-items: center;
                  gap: 12px;
                  margin-bottom: 20px;
                }
                h1 { margin: 0; font-size: 1.4rem; color: #f8fafc; }
                .btn {
                  background: #2563eb;
                  color: #fff;
                  border: none;
                  border-radius: 6px;
                  padding: 8px 14px;
                  font-size: 0.85rem;
                  font-weight: 600;
                  cursor: pointer;
                }
                .btn:hover { background: #1d4ed8; }
                .summary-grid {
                  display: grid;
                  grid-template-columns: repeat(auto-fit, minmax(210px, 1fr));
                  gap: 12px;
                  margin-bottom: 24px;
                }
                .stat-card {
                  background: #1e293b;
                  border: 1px solid #334155;
                  border-radius: 8px;
                  padding: 14px;
                }
                .stat-label { font-size: 0.78rem; color: #94a3b8; text-transform: uppercase; }
                .stat-val { font-size: 1.25rem; font-weight: 700; margin-top: 4px; }
                .c-added { color: #4ade80; }
                .c-removed { color: #f87171; }
                .c-modified { color: #fbbf24; }
                .toolbar {
                  display: flex;
                  flex-wrap: wrap;
                  gap: 8px;
                  align-items: center;
                  margin-bottom: 12px;
                }
                .filter-btn {
                  background: #1e293b;
                  color: #cbd5e1;
                  border: 1px solid #334155;
                  border-radius: 6px;
                  padding: 6px 12px;
                  font-size: 0.82rem;
                  cursor: pointer;
                }
                .filter-btn.active { border-color: #38bdf8; color: #38bdf8; font-weight: 600; }
                .search-input {
                  background: #1e293b;
                  color: #f8fafc;
                  border: 1px solid #334155;
                  border-radius: 6px;
                  padding: 6px 10px;
                  font-size: 0.85rem;
                  min-width: 240px;
                  margin-left: auto;
                }
                table {
                  width: 100%;
                  border-collapse: collapse;
                  background: #1e293b;
                  border: 1px solid #334155;
                  border-radius: 8px;
                  overflow: hidden;
                  margin-bottom: 24px;
                }
                th, td {
                  text-align: left;
                  padding: 10px 12px;
                  border-bottom: 1px solid #334155;
                  font-size: 0.85rem;
                  vertical-align: top;
                }
                th { background: #0f172a; color: #94a3b8; font-weight: 600; }
                .mono { font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; word-break: break-word; }
                .muted { color: #94a3b8; }
                .val-old { color: #fca5a5; }
                .val-new { color: #86efac; }
                .empty-cell { text-align: center; color: #94a3b8; padding: 18px; }
                .badge {
                  display: inline-block;
                  padding: 2px 8px;
                  border-radius: 5px;
                  font-size: 0.75rem;
                  font-weight: 700;
                }
                .badge-added { background: rgba(74, 222, 128, 0.16); color: #4ade80; }
                .badge-removed { background: rgba(248, 113, 113, 0.16); color: #f87171; }
                .badge-modified { background: rgba(251, 191, 36, 0.16); color: #fbbf24; }
              </style>
            </head>
            <body>
              <div class="container">
                <div class="header-bar">
                  <h1>$escapedTitle</h1>
                  <button type="button" class="btn" id="copyMdBtn">Copy Markdown Report</button>
                </div>

                <div class="summary-grid">
                  <div class="stat-card">
                    <div class="stat-label">HTTP Status</div>
                    <div class="stat-val">${base.statusCode ?: "ERR"} &rarr; ${cand.statusCode ?: "ERR"}</div>
                  </div>
                  <div class="stat-card">
                    <div class="stat-label">Latency Delta</div>
                    <div class="stat-val">${base.elapsedMs} ms &rarr; ${cand.elapsedMs} ms ($latencyDeltaLabel)</div>
                  </div>
                  <div class="stat-card">
                    <div class="stat-label">Added Fields</div>
                    <div class="stat-val c-added">+${diff.addedCount}</div>
                  </div>
                  <div class="stat-card">
                    <div class="stat-label">Removed Fields</div>
                    <div class="stat-val c-removed">-${diff.removedCount}</div>
                  </div>
                  <div class="stat-card">
                    <div class="stat-label">Modified Fields</div>
                    <div class="stat-val c-modified">~${diff.modifiedCount}</div>
                  </div>
                </div>

                <h2>JSON Payload Differences</h2>
                <div class="toolbar">
                  <button type="button" class="filter-btn active" data-filter="all">All (${diff.jsonFieldDiffs.size})</button>
                  <button type="button" class="filter-btn" data-filter="added">Added (+${diff.addedCount})</button>
                  <button type="button" class="filter-btn" data-filter="removed">Removed (-${diff.removedCount})</button>
                  <button type="button" class="filter-btn" data-filter="modified">Modified (~${diff.modifiedCount})</button>
                  <input type="text" id="pathSearchInput" class="search-input" placeholder="Filter by JSON path (e.g. $.items[0])..." />
                </div>

                <table>
                  <thead>
                    <tr>
                      <th>Change</th>
                      <th>JSON Path</th>
                      <th>Type</th>
                      <th>${HtmlReportGenerator.escapeHtml(base.label)}</th>
                      <th>${HtmlReportGenerator.escapeHtml(cand.label)}</th>
                    </tr>
                  </thead>
                  <tbody id="jsonDiffTableBody">
                    $jsonRowsHtml
                  </tbody>
                </table>

                <h2>Response Headers Differences</h2>
                <table>
                  <thead>
                    <tr>
                      <th>Change</th>
                      <th>Header</th>
                      <th>${HtmlReportGenerator.escapeHtml(base.label)}</th>
                      <th>${HtmlReportGenerator.escapeHtml(cand.label)}</th>
                    </tr>
                  </thead>
                  <tbody>
                    $headerRowsHtml
                  </tbody>
                </table>
              </div>

              <script id="raw-markdown-data" type="application/json">$safeMdScriptJson</script>
              <script>
                (function () {
                  const mdText = JSON.parse(document.getElementById('raw-markdown-data').textContent);
                  document.getElementById('copyMdBtn').addEventListener('click', function () {
                    navigator.clipboard.writeText(mdText);
                  });

                  let activeType = 'all';
                  const searchInput = document.getElementById('pathSearchInput');
                  const rows = Array.from(document.querySelectorAll('#jsonDiffTableBody .diff-row'));

                  function applyFilters() {
                    const q = searchInput.value.trim().toLowerCase();
                    rows.forEach(function (row) {
                      const rowType = row.getAttribute('data-change-type');
                      const rowPath = row.getAttribute('data-json-path') || '';
                      const matchesType = activeType === 'all' || rowType === activeType;
                      const matchesSearch = !q || rowPath.includes(q);
                      row.style.display = (matchesType && matchesSearch) ? '' : 'none';
                    });
                  }

                  document.querySelectorAll('.filter-btn').forEach(function (btn) {
                    btn.addEventListener('click', function () {
                      document.querySelectorAll('.filter-btn').forEach(b => b.classList.remove('active'));
                      btn.classList.add('active');
                      activeType = btn.getAttribute('data-filter') || 'all';
                      applyFilters();
                    });
                  });
                  searchInput.addEventListener('input', applyFilters);
                })();
              </script>
            </body>
            </html>
        """.trimIndent() + "\n"
    }

    private fun escapeMdCell(raw: String): String =
        raw.replace("|", "\\|").replace("\r", "").replace("\n", " ")
}
