package com.example.httpclient

import com.google.gson.GsonBuilder

object HttpToRedocPortalGenerator {

    private val compactGson = GsonBuilder().disableHtmlEscaping().create()

    /**
     * Генерирует автономный HTML-портал документации на базе OpenAPI 3.0.3 и Redoc
     * из содержимого .http / .rest файла.
     */
    fun generatePortalFromHttpContent(
        rawHttpText: String,
        apiTitle: String = "API Documentation Portal",
        apiVersion: String = "1.0.0",
        redocCdnUrl: String = "https://cdn.redoc.ly/redoc/latest/bundles/redoc.standalone.js"
    ): String {
        val openApiJson = HttpToOpenApiGenerator.generateFromHttpContent(
            rawHttpText = rawHttpText,
            apiTitle = apiTitle,
            apiVersion = apiVersion,
            format = OpenApiOutputFormat.JSON
        )
        return renderRedocHtml(
            openApiJson = openApiJson,
            pageTitle = apiTitle,
            redocCdnUrl = redocCdnUrl
        )
    }

    /**
     * Оборачивает готовую спецификацию OpenAPI 3.0 JSON в автономную HTML-страницу с Redoc
     * и встроенным оффлайн-фоллбэком (на случай работы без доступа к интернету или по file://).
     */
    fun renderRedocHtml(
        openApiJson: String,
        pageTitle: String = "API Documentation Portal",
        redocCdnUrl: String = "https://cdn.redoc.ly/redoc/latest/bundles/redoc.standalone.js"
    ): String {
        val safeEmbeddedSpecJson = escapeJsonForInlineScript(openApiJson.trim())
        val escapedTitle = HtmlReportGenerator.escapeHtml(pageTitle)
        val escapedCdnUrl = HtmlReportGenerator.escapeHtml(redocCdnUrl)

        return """
            <!DOCTYPE html>
            <html lang="en">
            <head>
              <meta charset="UTF-8" />
              <meta name="viewport" content="width=device-width, initial-scale=1.0" />
              <title>$escapedTitle — Redoc API Portal</title>
              <style>
                :root {
                  --top-bar-bg: #0f172a;
                  --top-bar-text: #f8fafc;
                  --accent: #38bdf8;
                  --border: #e2e8f0;
                }
                * { box-sizing: border-box; }
                body {
                  margin: 0;
                  padding: 0;
                  font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, Inter, sans-serif;
                  background: #ffffff;
                  color: #1e293b;
                }
                .portal-topbar {
                  display: flex;
                  justify-content: space-between;
                  align-items: center;
                  padding: 10px 20px;
                  background: var(--top-bar-bg);
                  color: var(--top-bar-text);
                  border-bottom: 1px solid #1e293b;
                  position: sticky;
                  top: 0;
                  z-index: 100;
                }
                .portal-topbar-title {
                  font-weight: 600;
                  font-size: 0.95rem;
                  display: flex;
                  align-items: center;
                  gap: 10px;
                }
                .badge-openapi {
                  background: rgba(56, 189, 248, 0.18);
                  color: var(--accent);
                  padding: 2px 8px;
                  border-radius: 6px;
                  font-size: 0.75rem;
                  font-weight: 700;
                }
                .portal-actions {
                  display: flex;
                  gap: 8px;
                }
                .portal-btn {
                  background: #1e293b;
                  color: #f8fafc;
                  border: 1px solid #334155;
                  border-radius: 6px;
                  padding: 5px 12px;
                  font-size: 0.8rem;
                  cursor: pointer;
                }
                .portal-btn:hover {
                  border-color: var(--accent);
                  color: var(--accent);
                }
                #offline-fallback {
                  display: none;
                  max-width: 1100px;
                  margin: 24px auto;
                  padding: 0 20px;
                }
                .fallback-banner {
                  background: #fef3c7;
                  border: 1px solid #f59e0b;
                  color: #92400e;
                  padding: 12px 16px;
                  border-radius: 8px;
                  margin-bottom: 20px;
                  font-size: 0.9rem;
                }
                .op-card {
                  border: 1px solid var(--border);
                  border-radius: 8px;
                  margin-bottom: 14px;
                  overflow: hidden;
                }
                .op-header {
                  display: flex;
                  align-items: center;
                  gap: 10px;
                  padding: 10px 14px;
                  background: #f8fafc;
                  border-bottom: 1px solid var(--border);
                }
                .method-pill {
                  font-weight: 700;
                  font-size: 0.75rem;
                  padding: 3px 8px;
                  border-radius: 5px;
                  text-transform: uppercase;
                  background: #0284c7;
                  color: #fff;
                }
                .op-path {
                  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
                  font-weight: 600;
                  font-size: 0.9rem;
                }
                .op-summary {
                  color: #64748b;
                  font-size: 0.85rem;
                  margin-left: auto;
                }
                .op-details {
                  padding: 12px 14px;
                  font-size: 0.85rem;
                }
                pre.spec-json {
                  background: #0f172a;
                  color: #e2e8f0;
                  padding: 12px;
                  border-radius: 6px;
                  overflow-x: auto;
                  font-size: 0.8rem;
                }
              </style>
            </head>
            <body>
              <div class="portal-topbar">
                <div class="portal-topbar-title">
                  <span>$escapedTitle</span>
                  <span class="badge-openapi">OpenAPI 3.0.3 • Redoc</span>
                </div>
                <div class="portal-actions">
                  <button type="button" class="portal-btn" id="downloadOpenApiBtn">Download openapi.json</button>
                  <button type="button" class="portal-btn" id="toggleRawSpecBtn">View Raw OpenAPI JSON</button>
                </div>
              </div>

              <div id="redoc-container"></div>
              <div id="offline-fallback"></div>

              <script id="embedded-openapi-spec" type="application/json">
            $safeEmbeddedSpecJson
              </script>

              <script>
                (function () {
                  const specScriptEl = document.getElementById('embedded-openapi-spec');
                  const openApiSpec = JSON.parse(specScriptEl.textContent);

                  document.getElementById('downloadOpenApiBtn').addEventListener('click', function () {
                    const blob = new Blob([JSON.stringify(openApiSpec, null, 2)], { type: 'application/json' });
                    const url = URL.createObjectURL(blob);
                    const a = document.createElement('a');
                    a.href = url;
                    a.download = 'openapi.json';
                    a.click();
                    URL.revokeObjectURL(url);
                  });

                  document.getElementById('toggleRawSpecBtn').addEventListener('click', function () {
                    const fallbackEl = document.getElementById('offline-fallback');
                    const redocEl = document.getElementById('redoc-container');
                    const showingRaw = fallbackEl.getAttribute('data-raw-mode') === 'true';
                    if (showingRaw) {
                      fallbackEl.style.display = 'none';
                      fallbackEl.setAttribute('data-raw-mode', 'false');
                      redocEl.style.display = 'block';
                    } else {
                      redocEl.style.display = 'none';
                      fallbackEl.style.display = 'block';
                      fallbackEl.setAttribute('data-raw-mode', 'true');
                      fallbackEl.innerHTML = '<h3>OpenAPI 3.0.3 Specification JSON</h3><pre class="spec-json">' +
                        escapeHtmlJs(JSON.stringify(openApiSpec, null, 2)) + '</pre>';
                    }
                  });

                  function escapeHtmlJs(str) {
                    return str.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;');
                  }

                  function renderOfflineFallback(reason) {
                    const container = document.getElementById('offline-fallback');
                    container.style.display = 'block';
                    let html = '<div class="fallback-banner"><strong>Offline Built-in Renderer:</strong> ' +
                      escapeHtmlJs(reason) + '</div>';
                    html += '<h2>' + escapeHtmlJs(openApiSpec.info?.title || 'API Documentation') +
                      ' (v' + escapeHtmlJs(openApiSpec.info?.version || '1.0.0') + ')</h2>';

                    const paths = openApiSpec.paths || {};
                    Object.keys(paths).forEach(function (pathKey) {
                      const methods = paths[pathKey] || {};
                      Object.keys(methods).forEach(function (method) {
                        const op = methods[method];
                        html += '<div class="op-card">' +
                          '<div class="op-header">' +
                          '<span class="method-pill">' + escapeHtmlJs(method) + '</span>' +
                          '<span class="op-path">' + escapeHtmlJs(pathKey) + '</span>' +
                          '<span class="op-summary">' + escapeHtmlJs(op.summary || '') + '</span>' +
                          '</div>' +
                          '<div class="op-details"><pre class="spec-json">' +
                          escapeHtmlJs(JSON.stringify(op, null, 2)) +
                          '</pre></div></div>';
                      });
                    });
                    container.innerHTML = html;
                  }

                  const redocScript = document.createElement('script');
                  redocScript.src = '$escapedCdnUrl';
                  redocScript.async = true;
                  redocScript.onload = function () {
                    if (window.Redoc && typeof window.Redoc.init === 'function') {
                      window.Redoc.init(
                        openApiSpec,
                        {
                          scrollYOffset: '.portal-topbar',
                          expandResponses: '200,201',
                          hideDownloadButton: true,
                          theme: {
                            colors: { primary: { main: '#0284c7' } },
                            typography: { fontSize: '14px' }
                          }
                        },
                        document.getElementById('redoc-container')
                      );
                    } else {
                      renderOfflineFallback('Redoc bundle loaded, but Redoc.init is unavailable.');
                    }
                  };
                  redocScript.onerror = function () {
                    renderOfflineFallback('External Redoc CDN script could not be loaded (offline mode). Rendering embedded OpenAPI 3.0 specification locally.');
                  };
                  document.body.appendChild(redocScript);
                })();
              </script>
            </body>
            </html>
        """.trimIndent() + "\n"
    }

    /**
     * Экранирует последовательность '</' внутри встроенного JSON-блока <script type="application/json">,
     * чтобы HTML-парсер браузера не закрыл тег script раньше времени.
     */
    internal fun escapeJsonForInlineScript(rawJson: String): String {
        return rawJson.replace("</", "<\\/")
    }
}
