package com.example.httpclient

object HttpToSwaggerUiGenerator {

    private const val DEFAULT_SWAGGER_CSS_URL =
        "https://unpkg.com/swagger-ui-dist@5/swagger-ui.css"
    private const val DEFAULT_SWAGGER_BUNDLE_JS_URL =
        "https://unpkg.com/swagger-ui-dist@5/swagger-ui-bundle.js"
    private const val DEFAULT_SWAGGER_PRESET_JS_URL =
        "https://unpkg.com/swagger-ui-dist@5/swagger-ui-standalone-preset.js"

    /**
     * Генерирует автономный интерактивный HTML-портал Swagger UI из .http / .rest файла
     * с поддержкой кнопки "Try it out" и выполнения живых запросов из браузера.
     */
    fun generatePortalFromHttpContent(
        rawHttpText: String,
        apiTitle: String = "Interactive Swagger UI Portal",
        apiVersion: String = "1.0.0",
        swaggerCssUrl: String = DEFAULT_SWAGGER_CSS_URL,
        swaggerBundleJsUrl: String = DEFAULT_SWAGGER_BUNDLE_JS_URL,
        swaggerPresetJsUrl: String = DEFAULT_SWAGGER_PRESET_JS_URL
    ): String {
        val openApiJson = HttpToOpenApiGenerator.generateFromHttpContent(
            rawHttpText = rawHttpText,
            apiTitle = apiTitle,
            apiVersion = apiVersion,
            format = OpenApiOutputFormat.JSON
        )
        return renderSwaggerUiHtml(
            openApiJson = openApiJson,
            pageTitle = apiTitle,
            swaggerCssUrl = swaggerCssUrl,
            swaggerBundleJsUrl = swaggerBundleJsUrl,
            swaggerPresetJsUrl = swaggerPresetJsUrl
        )
    }

    /**
     * Оборачивает спецификацию OpenAPI 3.0.3 JSON в интерактивную HTML-страницу Swagger UI
     * с поддержкой "Try it out", переопределением базового URL/токена и встроенным оффлайн-раннером.
     */
    fun renderSwaggerUiHtml(
        openApiJson: String,
        pageTitle: String = "Interactive Swagger UI Portal",
        swaggerCssUrl: String = DEFAULT_SWAGGER_CSS_URL,
        swaggerBundleJsUrl: String = DEFAULT_SWAGGER_BUNDLE_JS_URL,
        swaggerPresetJsUrl: String = DEFAULT_SWAGGER_PRESET_JS_URL
    ): String {
        val safeEmbeddedSpec = HttpToRedocPortalGenerator.escapeJsonForInlineScript(openApiJson.trim())
        val escapedTitle = HtmlReportGenerator.escapeHtml(pageTitle)
        val escapedCss = HtmlReportGenerator.escapeHtml(swaggerCssUrl)
        val escapedBundleJs = HtmlReportGenerator.escapeHtml(swaggerBundleJsUrl)
        val escapedPresetJs = HtmlReportGenerator.escapeHtml(swaggerPresetJsUrl)

        return """
            <!DOCTYPE html>
            <html lang="en">
            <head>
              <meta charset="UTF-8" />
              <meta name="viewport" content="width=device-width, initial-scale=1.0" />
              <title>$escapedTitle — Swagger UI</title>
              <link rel="stylesheet" href="$escapedCss" />
              <style>
                * { box-sizing: border-box; }
                body {
                  margin: 0;
                  padding: 0;
                  font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, Inter, sans-serif;
                  background: #fafafa;
                  color: #1e293b;
                }
                .swagger-topbar-custom {
                  display: flex;
                  flex-wrap: wrap;
                  align-items: center;
                  justify-content: space-between;
                  gap: 12px;
                  padding: 10px 20px;
                  background: #1b2432;
                  color: #f8fafc;
                  border-bottom: 1px solid #334155;
                  position: sticky;
                  top: 0;
                  z-index: 1000;
                }
                .topbar-brand {
                  display: flex;
                  align-items: center;
                  gap: 10px;
                  font-weight: 600;
                  font-size: 0.95rem;
                }
                .badge-live {
                  background: #16a34a;
                  color: #ffffff;
                  padding: 2px 8px;
                  border-radius: 6px;
                  font-size: 0.75rem;
                  font-weight: 700;
                }
                .topbar-controls {
                  display: flex;
                  flex-wrap: wrap;
                  align-items: center;
                  gap: 8px;
                }
                .topbar-input {
                  background: #0f172a;
                  color: #f8fafc;
                  border: 1px solid #475569;
                  border-radius: 6px;
                  padding: 5px 10px;
                  font-size: 0.8rem;
                  min-width: 210px;
                }
                .topbar-btn {
                  background: #2563eb;
                  color: #ffffff;
                  border: none;
                  border-radius: 6px;
                  padding: 6px 12px;
                  font-size: 0.8rem;
                  font-weight: 600;
                  cursor: pointer;
                }
                .topbar-btn.secondary {
                  background: #334155;
                }
                .topbar-btn:hover {
                  filter: brightness(1.1);
                }
                .cors-hint-bar {
                  background: #eff6ff;
                  border-bottom: 1px solid #bfdbfe;
                  color: #1e40af;
                  padding: 8px 20px;
                  font-size: 0.82rem;
                  display: flex;
                  justify-content: space-between;
                  align-items: center;
                }
                #offline-swagger-runner {
                  display: none;
                  max-width: 1120px;
                  margin: 20px auto;
                  padding: 0 20px;
                }
                .runner-card {
                  background: #ffffff;
                  border: 1px solid #cbd5e1;
                  border-radius: 8px;
                  margin-bottom: 16px;
                  padding: 14px;
                }
                .runner-header {
                  display: flex;
                  align-items: center;
                  gap: 10px;
                  margin-bottom: 10px;
                }
                .method-tag {
                  background: #2563eb;
                  color: #fff;
                  padding: 3px 8px;
                  border-radius: 4px;
                  font-weight: 700;
                  font-size: 0.75rem;
                  text-transform: uppercase;
                }
                .runner-textarea {
                  width: 100%;
                  min-height: 90px;
                  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
                  font-size: 0.82rem;
                  padding: 8px;
                  border: 1px solid #cbd5e1;
                  border-radius: 6px;
                  margin-bottom: 8px;
                }
                .runner-output {
                  background: #0f172a;
                  color: #e2e8f0;
                  padding: 10px;
                  border-radius: 6px;
                  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
                  font-size: 0.8rem;
                  white-space: pre-wrap;
                  overflow-x: auto;
                }
              </style>
            </head>
            <body>
              <div class="swagger-topbar-custom">
                <div class="topbar-brand">
                  <span>$escapedTitle</span>
                  <span class="badge-live">Swagger UI • Try It Out</span>
                </div>
                <div class="topbar-controls">
                  <input type="text" id="overrideBaseUrlInput" class="topbar-input" placeholder="Override Base URL (optional)" />
                  <input type="password" id="quickBearerTokenInput" class="topbar-input" placeholder="Quick Bearer Token (optional)" />
                  <button type="button" class="topbar-btn secondary" id="downloadOpenApiSpecBtn">Download openapi.json</button>
                </div>
              </div>

              <div class="cors-hint-bar" id="corsHintBar">
                <span>
                  <strong>Live Browser Requests:</strong> Click <em>Try it out</em> &rarr; <em>Execute</em> on any endpoint.
                  Ensure target API allows browser CORS requests (<code>Access-Control-Allow-Origin</code>).
                </span>
                <button type="button" class="topbar-btn secondary" id="dismissCorsHintBtn">Dismiss</button>
              </div>

              <div id="swagger-ui"></div>
              <div id="offline-swagger-runner"></div>

              <script id="embedded-openapi-spec" type="application/json">
            $safeEmbeddedSpec
              </script>

              <script>
                (function () {
                  const specText = document.getElementById('embedded-openapi-spec').textContent;
                  const openApiSpec = JSON.parse(specText);

                  document.getElementById('dismissCorsHintBtn').addEventListener('click', function () {
                    document.getElementById('corsHintBar').style.display = 'none';
                  });

                  document.getElementById('downloadOpenApiSpecBtn').addEventListener('click', function () {
                    const blob = new Blob([JSON.stringify(openApiSpec, null, 2)], { type: 'application/json' });
                    const url = URL.createObjectURL(blob);
                    const a = document.createElement('a');
                    a.href = url;
                    a.download = 'openapi.json';
                    a.click();
                    URL.revokeObjectURL(url);
                  });

                  function applyCustomRequestOverrides(req) {
                    const customBase = document.getElementById('overrideBaseUrlInput').value.trim().replace(/\/+$/, '');
                    if (customBase && req.url) {
                      try {
                        const parsed = new URL(req.url);
                        req.url = customBase + parsed.pathname + parsed.search;
                      } catch (_) {
                        if (req.url.startsWith('/')) {
                          req.url = customBase + req.url;
                        }
                      }
                    }

                    const quickToken = document.getElementById('quickBearerTokenInput').value.trim();
                    if (quickToken) {
                      req.headers = req.headers || {};
                      req.headers['Authorization'] = quickToken.toLowerCase().startsWith('bearer ')
                        ? quickToken
                        : 'Bearer ' + quickToken;
                    }
                    return req;
                  }

                  function escapeHtmlJs(str) {
                    return String(str).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;');
                  }

                  function mountOfflineInteractiveRunner() {
                    const container = document.getElementById('offline-swagger-runner');
                    container.style.display = 'block';
                    const defaultServer = (openApiSpec.servers && openApiSpec.servers[0] && openApiSpec.servers[0].url) || 'http://localhost:8080';

                    let html = '<h2>' + escapeHtmlJs(openApiSpec.info?.title || 'API Console') + ' (Built-in Fetch Runner)</h2>';
                    const paths = openApiSpec.paths || {};
                    let opIdx = 0;

                    Object.keys(paths).forEach(function (pathKey) {
                      const methods = paths[pathKey] || {};
                      Object.keys(methods).forEach(function (method) {
                        const op = methods[method];
                        const currentId = opIdx++;
                        const jsonMedia = op.requestBody && op.requestBody.content && op.requestBody.content['application/json'];
                        const sampleBody = jsonMedia && jsonMedia.example ? JSON.stringify(jsonMedia.example, null, 2) : '';

                        html += '<div class="runner-card">' +
                          '<div class="runner-header">' +
                          '<span class="method-tag">' + escapeHtmlJs(method) + '</span>' +
                          '<strong>' + escapeHtmlJs(pathKey) + '</strong>' +
                          '<span>' + escapeHtmlJs(op.summary || '') + '</span>' +
                          '</div>' +
                          '<input type="text" id="url_' + currentId + '" class="topbar-input" style="width:100%;margin-bottom:8px;" value="' +
                          escapeHtmlJs(defaultServer + pathKey) + '" />' +
                          (sampleBody ? '<textarea id="body_' + currentId + '" class="runner-textarea">' + escapeHtmlJs(sampleBody) + '</textarea>' : '') +
                          '<button type="button" class="topbar-btn" onclick="window.__executeOfflineOp(' + currentId + ', \'' + escapeHtmlJs(method.toUpperCase()) + '\')">Execute Live Request</button>' +
                          '<pre id="out_' + currentId + '" class="runner-output" style="margin-top:8px;">Ready.</pre>' +
                          '</div>';
                      });
                    });

                    container.innerHTML = html;

                    window.__executeOfflineOp = async function (idx, method) {
                      const outEl = document.getElementById('out_' + idx);
                      const rawUrl = document.getElementById('url_' + idx).value.trim();
                      const bodyEl = document.getElementById('body_' + idx);
                      const overridden = applyCustomRequestOverrides({ url: rawUrl, headers: {} });
                      if (bodyEl) {
                        overridden.headers['Content-Type'] = 'application/json';
                      }
                      outEl.textContent = 'Sending ' + method + ' ' + overridden.url + ' ...';
                      try {
                        const started = performance.now();
                        const resp = await fetch(overridden.url, {
                          method: method,
                          headers: overridden.headers,
                          body: bodyEl ? bodyEl.value : undefined
                        });
                        const elapsed = Math.round(performance.now() - started);
                        const respText = await resp.text();
                        outEl.textContent = 'HTTP ' + resp.status + ' ' + resp.statusText + ' (' + elapsed + ' ms)\n\n' + respText;
                      } catch (err) {
                        outEl.textContent = 'Network / CORS Error: ' + err.message;
                      }
                    };
                  }

                  function loadScript(src) {
                    return new Promise(function (resolve, reject) {
                      const s = document.createElement('script');
                      s.src = src;
                      s.async = true;
                      s.onload = resolve;
                      s.onerror = reject;
                      document.body.appendChild(s);
                    });
                  }

                  Promise.all([
                    loadScript('$escapedBundleJs'),
                    loadScript('$escapedPresetJs')
                  ]).then(function () {
                    if (typeof window.SwaggerUIBundle === 'function') {
                      window.ui = window.SwaggerUIBundle({
                        spec: openApiSpec,
                        dom_id: '#swagger-ui',
                        deepLinking: true,
                        tryItOutEnabled: true,
                        displayRequestDuration: true,
                        filter: true,
                        presets: [
                          window.SwaggerUIBundle.presets.apis,
                          window.SwaggerUIStandalonePreset
                        ],
                        layout: 'BaseLayout',
                        requestInterceptor: applyCustomRequestOverrides
                      });
                    } else {
                      mountOfflineInteractiveRunner();
                    }
                  }).catch(function () {
                    mountOfflineInteractiveRunner();
                  });
                })();
              </script>
            </body>
            </html>
        """.trimIndent() + "\n"
    }
}
