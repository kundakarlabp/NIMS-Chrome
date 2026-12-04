if (typeof importScripts === "function") importScripts("nimsRestApi.js", "bulkNormalizer.js");
const DEFAULT_HELPER = "http://127.0.0.1:8765";
const NIMS_URL_FILTERS = [
  "https://nimsts.edu.in/AHIMSG5/*",
  "https://www.nimsts.edu.in/AHIMSG5/*",
  "https://nimsts.edu.in/HISInvestigationG5/*",
  "https://www.nimsts.edu.in/HISInvestigationG5/*",
  "https://nimsts.edu.in/HIS/*",
  "https://www.nimsts.edu.in/HIS/*",
  "https://nimsts.edu.in/hislogin/*",
  "https://www.nimsts.edu.in/hislogin/*",
  "https://nimsts.edu.in/HISUtilities/*",
  "https://www.nimsts.edu.in/HISUtilities/*",
  "https://nimsts.edu.in/HBIMS/*",
  "https://www.nimsts.edu.in/HBIMS/*"
];
let privateDirectMapping = null;
const pendingBulk = new Map();

chrome.runtime.onMessage.addListener((message, sender, sendResponse) => {
  if (message.type === "NIMS_BULK_CAPTURE") {
    sendResponse({ ok: acceptBulkCapture(message, sender) });
    return false;
  }

  if (message.type === "NIMS_OPEN_PANEL") {
    // Dashboard-driven runtime: acknowledge legacy processor progress without opening UI.
    sendResponse({ ok: true });
    return false;
  }

  if (message.type === "NIMS_PROGRESS") {
    chrome.storage.local.set({ nimsFastSummaryProgress: message.message });
    sendResponse({ ok: true });
    return false;
  }

  if (message.type === "NIMS_FETCH_REPORT") {
    fetchReportWithSession(message.row, sender).then(sendResponse);
    return true;
  }

  if (message.type === "NIMS_DISCOVER_MAPPING") {
    discoverDirectMapping(message.rowPayload, sender).then(sendResponse);
    return true;
  }

  if (message.type === "NIMS_GET_MAPPING_SUMMARY") {
    getDirectMappingSummary().then((summary) => sendResponse({ ok: true, summary }));
    return true;
  }

  if (message.type === "NIMS_CLEAR_DIRECT_MAPPING") {
    clearDirectMapping().then(sendResponse);
    return true;
  }

  if (message.type === "NIMS_FETCH_REPORT_DIRECT") {
    fetchReportDirect(message.rowPayload).then(sendResponse);
    return true;
  }

  if (message.type === "NIMS_RECORD_DIRECT_TEST") {
    recordDirectTestResult(message.result).then(sendResponse);
    return true;
  }

  if (message.type === "NIMS_GET_DIRECT_DIAGNOSTICS") {
    getDirectDiagnostics().then(sendResponse);
    return true;
  }

  if (message.type === "NIMS_HELPER_HEALTH") {
    callHelper("/health").then(sendResponse);
    return true;
  }

  if (message.type === "NIMS_GET_HELPER_SETTINGS") {
    getHelperSettings().then((settings) => sendResponse({ ok: true, settings: safeHelperSettings(settings) }));
    return true;
  }

  if (message.type === "NIMS_SAVE_HELPER_SETTINGS") {
    saveHelperSettings(message.settings || {}).then(sendResponse);
    return true;
  }

  if (message.type === "NIMS_CLEAR_HELPER_SETTINGS") {
    chrome.storage.local.remove("nimsHelperSettings").then(() => sendResponse({ ok: true }));
    return true;
  }

  if (message.type === "NIMS_HELPER_PARSE_REPORT") {
    callHelper("/parse-report", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(message.body || {})
    }).then(sendResponse);
    return true;
  }

  if (message.type === "NIMS_HELPER_SUMMARIZE") {
    callHelper("/summarize", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(message.body || {})
    }).then(sendResponse);
    return true;
  }

  if (message.type === "NIMS_HELPER_CACHE_LOOKUP") {
    callHelper("/cache-lookup", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(message.body || {})
    }).then(sendResponse);
    return true;
  }

  if (message.type === "NIMS_HELPER_CLEAR_CACHE" || message.type === "NIMS_CLEAR_CACHE") {
    callHelper("/clear-cache", { method: "POST" }).then(sendResponse);
    return true;
  }

  if (message.type === "NIMS_CHATGPT_NEXT") {
    if (!isDashboardBridgeSender(sender)) {
      sendResponse({ ok: false, error: "NIMS ChatGPT bridge requires the existing dashboard tab." });
      return false;
    }
    getHelperSettings().then(settings => settings.mode === "local"
      ? callHelper("/chatgpt/next")
      : { ok: false, error: "NIMS ChatGPT requires the local helper; remote helper mode is disabled." }
    ).then(sendResponse);
    return true;
  }

  if (message.type === "NIMS_CHATGPT_SESSION") {
    if (!isDashboardBridgeSender(sender)) {
      sendResponse({ ok: false, error: "NIMS ChatGPT bridge requires the existing dashboard tab." });
      return false;
    }
    callLocalChatGptHelper("/chatgpt/session", message.body || {}).then(sendResponse);
    return true;
  }

  if (message.type === "NIMS_CHATGPT_AWAITING_AUTH") {
    if (!isDashboardBridgeSender(sender)) {
      sendResponse({ ok: false, error: "NIMS ChatGPT bridge requires the existing dashboard tab." });
      return false;
    }
    callLocalChatGptHelper("/chatgpt/awaiting-auth", message.body || {}).then(sendResponse);
    return true;
  }

  if (message.type === "NIMS_CHATGPT_HEARTBEAT") {
    if (!isDashboardBridgeSender(sender)) {
      sendResponse({ ok: false, error: "NIMS ChatGPT bridge requires the existing dashboard tab." });
      return false;
    }
    callLocalChatGptHelper("/chatgpt/heartbeat", message.body || {}).then(sendResponse);
    return true;
  }

  if (message.type === "NIMS_CHATGPT_COMPLETE") {
    if (!isDashboardBridgeSender(sender)) {
      sendResponse({ ok: false, error: "NIMS ChatGPT bridge requires the existing dashboard tab." });
      return false;
    }
    callLocalChatGptHelper("/chatgpt/complete", message.body || {}).then(sendResponse);
    return true;
  }

  if (message.type === "NIMS_CHATGPT_REPORT_COMPLETE") {
    if (!isDashboardBridgeSender(sender)) {
      sendResponse({ ok: false, error: "NIMS ChatGPT bridge requires the existing dashboard tab." });
      return false;
    }
    callLocalChatGptHelper("/chatgpt/report-complete", message.body || {}).then(sendResponse);
    return true;
  }

  if (message.type === "NIMS_CHATGPT_FAIL") {
    if (!isDashboardBridgeSender(sender)) {
      sendResponse({ ok: false, error: "NIMS ChatGPT bridge requires the existing dashboard tab." });
      return false;
    }
    callLocalChatGptHelper("/chatgpt/fail", message.body || {}).then(sendResponse);
    return true;
  }

  if (message.type === "NIMS_SESSION_STATE") {
    handleDashboardSessionState(message.state || {}, sender).then(() => sendResponse({ ok: true }));
    return true;
  }

  if (message.type === "NIMS_DASHBOARD_STATUS") {
    getDashboardSessionStatus().then(sendResponse);
    return true;
  }

  if (message.type === "NIMS_DASHBOARD_LOGIN") {
    openDashboardLogin(sender).then(sendResponse);
    return true;
  }

  if (message.type === "NIMS_DASHBOARD_FETCH_CR") {
    fetchCrForDashboard(message.crNo, sender, message.requestId).then(sendResponse);
    return true;
  }

  return false;
});

async function callHelper(path, options = {}) {
  const settings = await getHelperSettings();
  if (settings.mode === "remote" && !settings.url) {
    return { ok: false, error: "Set the remote helper URL first." };
  }
  const baseUrl = normalizeHelperUrl(settings.url || DEFAULT_HELPER);
  const url = `${baseUrl}${path}`;
  try {
    const headers = new Headers(options.headers || {});
    if (settings.mode === "remote" && settings.apiKey) headers.set("X-NIMS-HELPER-KEY", settings.apiKey);
    const response = await fetch(url, { ...options, headers });
    const text = await response.text();
    let data = null;
    try {
      data = text ? JSON.parse(text) : null;
    } catch {
      data = text;
    }
    if (response.status === 401) return { ok: false, error: "Remote helper unauthorized. Check API key.", data };
    if (!response.ok) return { ok: false, error: `Helper ${path} returned status ${response.status}`, data };
    return { ok: true, data };
  } catch (error) {
    if (settings.mode === "remote") {
      return { ok: false, error: `Remote helper is not reachable. Check the remote helper URL. Details: ${error.message}` };
    }
    return {
      ok: false,
      error: `Local helper is not reachable at 127.0.0.1:8765. Start the helper and retry. Details: ${error.message}`
    };
  }
}

function isDashboardBridgeSender(sender) {
  const url = String(sender && sender.tab && sender.tab.url || "");
  return url.startsWith("https://nims-results-cockpit-ne5nig.v2.appdeploy.ai/");
}

async function callLocalChatGptHelper(path, body) {
  const settings = await getHelperSettings();
  if (settings.mode !== "local") {
    return { ok: false, error: "NIMS ChatGPT requires the local helper; remote helper mode is disabled." };
  }
  return callHelper(path, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(body || {})
  });
}

async function getHelperSettings() {
  const data = await chrome.storage.local.get("nimsHelperSettings");
  const settings = data.nimsHelperSettings || {};
  return {
    mode: settings.mode === "remote" ? "remote" : "local",
    url: normalizeHelperUrl(settings.url || (settings.mode === "remote" ? "" : DEFAULT_HELPER)),
    apiKey: settings.apiKey || ""
  };
}

async function saveHelperSettings(input) {
  const current = await getHelperSettings();
  const mode = input.mode === "remote" ? "remote" : "local";
  const url = mode === "remote" ? normalizeHelperUrl(input.url || current.url || "") : DEFAULT_HELPER;
  if (mode === "remote" && !url) return { ok: false, error: "Set the remote helper URL first." };
  const apiKey = Object.prototype.hasOwnProperty.call(input, "apiKey") && input.apiKey ? String(input.apiKey) : current.apiKey;
  await chrome.storage.local.set({ nimsHelperSettings: { mode, url, apiKey } });
  return { ok: true, settings: safeHelperSettings({ mode, url, apiKey }) };
}

function safeHelperSettings(settings) {
  const key = settings.apiKey || "";
  return {
    mode: settings.mode || "local",
    url: settings.url || DEFAULT_HELPER,
    hasApiKey: Boolean(key),
    apiKeyMasked: key ? `saved (${key.slice(-4).padStart(8, "*")})` : ""
  };
}

function normalizeHelperUrl(value) {
  const raw = String(value || "").trim().replace(/\/+$/, "");
  if (!raw) return "";
  try {
    const parsed = new URL(raw);
    if (!["http:", "https:"].includes(parsed.protocol)) return "";
    return parsed.origin + parsed.pathname.replace(/\/+$/, "");
  } catch {
    return "";
  }
}

async function discoverDirectMapping(rowPayload, sender) {
  const tabId = sender && sender.tab && sender.tab.id;
  const frameId = sender && typeof sender.frameId === "number" ? sender.frameId : 0;
  if (!tabId || !rowPayload || !rowPayload.transient_print_report_arg) {
    return { ok: false, error: "Direct fetch mapping failed for this report." };
  }

  const observed = [];
  const popupPromise = waitForPopupTab(tabId);
  const requestPromise = observePrintReportRequests(tabId, rowPayload.transient_print_report_arg, observed);
  try {
    const clickResult = await chrome.scripting.executeScript({
      target: { tabId, frameIds: [frameId] },
      world: "MAIN",
      func: clickNimsPrintReportRow,
      args: [safeClickLocator(rowPayload.row)]
    });
    const clicked = clickResult && clickResult[0] && clickResult[0].result;
    if (!clicked || clicked.ok === false) {
      return { ok: false, error: (clicked && clicked.error) || "No View Report button found for row" };
    }
    const popupTab = await popupPromise;
    const candidates = await requestPromise;
    if (popupTab && popupTab.id) chrome.tabs.remove(popupTab.id).catch(() => {});
    const refreshedPayload = await readSetPdfTemplatePayload(tabId, frameId);
    const mapping = inferDirectMapping(candidates, { ...rowPayload, ...(refreshedPayload || {}) });
    if (!mapping) return { ok: false, error: "Direct fetch mapping failed for this report." };
    privateDirectMapping = mapping.privateMapping;
    await storeDirectMapping(privateDirectMapping, mapping.safeMappingSummary);
    return { ok: true, summary: mapping.safeMappingSummary, diagnostics: mapping.safeDiagnostics };
  } catch {
    return { ok: false, error: "Direct fetch mapping failed for this report." };
  }
}

async function readSetPdfTemplatePayload(tabId, frameId) {
  const result = await chrome.scripting.executeScript({
    target: { tabId, frameIds: [frameId] },
    func: () => window.NimsFastSummaryUtils && {
      safe_setpdf_template: window.NimsFastSummaryUtils.getSafeSetPdfTemplate(document)
    }
  }).catch(() => []);
  return result && result[0] && result[0].result;
}

function observePrintReportRequests(tabId, transientArg, observed) {
  return new Promise((resolve) => {
    const relatedTabIds = new Set([tabId]);
    const timeout = setTimeout(done, 10000);
    function done() {
      clearTimeout(timeout);
      chrome.tabs.onCreated.removeListener(onTabCreated);
      chrome.webRequest.onBeforeRequest.removeListener(onBeforeRequest);
      chrome.webRequest.onHeadersReceived.removeListener(onHeadersReceived);
      chrome.webRequest.onCompleted.removeListener(onCompleted);
      chrome.webNavigation.onCommitted.removeListener(onNavigation);
      resolve(observed);
    }
    function onTabCreated(tab) {
      if (tab && tab.openerTabId === tabId && tab.id) relatedTabIds.add(tab.id);
    }
    function onBeforeRequest(details) {
      if (!relatedTabIds.has(details.tabId) && details.tabId !== -1) return;
      if (!isAllowedNimsUrl(details.url)) return;
      const candidate = {
        method: details.method || "GET",
        url: details.url,
        tabId: details.tabId,
        frameId: details.frameId,
        type: details.type || "",
        initiator: details.initiator || "",
        formData: details.requestBody && details.requestBody.formData ? details.requestBody.formData : {},
        queryParamNames: queryParamNames(details.url),
        argMatch: requestContainsArg(details, transientArg),
        contentType: "",
        statusCode: 0,
        responseSize: 0,
        openedPopup: false
      };
      observed.push(candidate);
      if (candidate.argMatch) setTimeout(done, 400);
    }
    function onHeadersReceived(details) {
      const item = observed.find((candidate) => candidate.url === details.url);
      if (!item) return;
      const header = (details.responseHeaders || []).find((inner) => /^content-type$/i.test(inner.name));
      if (header) item.contentType = header.value || "";
    }
    function onCompleted(details) {
      const item = observed.find((candidate) => candidate.url === details.url);
      if (!item) return;
      item.statusCode = details.statusCode || 0;
      item.responseSize = details.responseSize || 0;
    }
    function onNavigation(details) {
      if (relatedTabIds.has(details.tabId) && isAllowedNimsUrl(details.url)) {
        observed.push({ method: "GET", url: details.url, tabId: details.tabId, frameId: details.frameId, type: "navigation", formData: {}, queryParamNames: queryParamNames(details.url), argMatch: String(details.url).includes(transientArg), contentType: "", statusCode: 0, responseSize: 0, openedPopup: details.tabId !== tabId });
      }
    }
    chrome.tabs.onCreated.addListener(onTabCreated);
    chrome.webRequest.onBeforeRequest.addListener(onBeforeRequest, { urls: NIMS_URL_FILTERS }, ["requestBody"]);
    chrome.webRequest.onHeadersReceived.addListener(onHeadersReceived, { urls: NIMS_URL_FILTERS }, ["responseHeaders"]);
    chrome.webRequest.onCompleted.addListener(onCompleted, { urls: NIMS_URL_FILTERS });
    chrome.webNavigation.onCommitted.addListener(onNavigation);
  });
}

function requestContainsArg(details, transientArg) {
  const arg = String(transientArg || "");
  if (!arg) return false;
  if (String(details.url || "").includes(encodeURIComponent(arg)) || String(details.url || "").includes(arg)) return true;
  const formData = details.requestBody && details.requestBody.formData ? details.requestBody.formData : {};
  return Object.values(formData).some((values) => (values || []).some((value) => String(value) === arg));
}

function inferDirectMapping(candidates, rowPayload) {
  if (rowPayload.safe_setpdf_template && rowPayload.safe_setpdf_template.discovered) {
    return inferSetPdfMapping(candidates, rowPayload);
  }
  const arg = rowPayload.transient_print_report_arg;
  const currentFields = rowPayload.transient_form_fields || {};
  const ranked = [...candidates].reverse().filter((candidate) => isAllowedNimsUrl(candidate.url));
  const matched = ranked.find((candidate) => candidate.argMatch) || ranked.find((candidate) => /report|print|pdf|process/i.test(safePath(candidate.url)));
  if (!matched) return null;
  const parsed = new URL(matched.url);
  const method = String(matched.method || "GET").toUpperCase();
  const privateMapping = {
    method,
    origin: parsed.origin,
    pathname: parsed.pathname,
    queryParamNames: queryParamNames(matched.url),
    postFieldNames: Object.keys(matched.formData || {}),
    argumentParameterName: "",
    requiredFieldNames: [],
    discoveredAt: new Date().toISOString()
  };

  if (method === "POST") {
    const formData = matched.formData || {};
    for (const [name, values] of Object.entries(formData)) {
      if ((values || []).some((value) => String(value) === arg)) privateMapping.argumentParameterName = name;
      else privateMapping.requiredFieldNames.push(name);
    }
    if (!privateMapping.argumentParameterName) privateMapping.argumentParameterName = inferArgumentFieldFromCurrentFields(currentFields);
  } else {
    for (const [name, value] of parsed.searchParams.entries()) {
      if (value === arg) privateMapping.argumentParameterName = name;
      else if (Object.prototype.hasOwnProperty.call(currentFields, name)) privateMapping.requiredFieldNames.push(name);
    }
  }
  if (!privateMapping.argumentParameterName) return null;
  privateMapping.requiredFieldNames = unique(privateMapping.requiredFieldNames.filter((name) => name !== privateMapping.argumentParameterName));
  privateMapping.status = "candidate";
  privateMapping.validated = false;
  privateMapping.lastClassification = "";
  privateMapping.discoveredRequests = candidates.map(safeRequestDiagnostic);
  privateMapping.selectedTestRow = safeSelectedRow(rowPayload.row);
  privateMapping.safeFormStructure = rowPayload.safe_form_structure || null;
  return {
    privateMapping,
    safeMappingSummary: safeMappingSummary(privateMapping, "candidate"),
    safeDiagnostics: safeDiagnosticsForMapping(privateMapping)
  };
}

function inferSetPdfMapping(candidates, rowPayload) {
  const template = rowPayload.safe_setpdf_template;
  const privateMapping = {
    method: "GET",
    origin: template.origin,
    pathname: template.pathname,
    queryParamNames: template.queryParamNames || ["hmode", "fileName"],
    postFieldNames: [],
    modeParameterName: template.modeParamName,
    modeParameterValue: "PRINTREPORT",
    argumentParameterName: template.argumentParameterName,
    requiredFieldNames: [],
    discoveredAt: new Date().toISOString(),
    mappingSource: "setPdf",
    setPdfTemplateDiscovered: true,
    status: "candidate",
    validated: false,
    lastClassification: "",
    discoveredRequests: candidates.map(safeRequestDiagnostic),
    selectedTestRow: safeSelectedRow(rowPayload.row),
    safeFormStructure: rowPayload.safe_form_structure || null
  };
  return {
    privateMapping,
    safeMappingSummary: safeMappingSummary(privateMapping, "candidate"),
    safeDiagnostics: safeDiagnosticsForMapping(privateMapping)
  };
}

function inferArgumentFieldFromCurrentFields(currentFields) {
  const names = Object.keys(currentFields || {});
  return names.find((name) => /lab|req|requisition|report|sample|accession|test/i.test(name)) || "";
}

async function fetchReportDirect(rowPayload) {
  const mapping = await getPrivateDirectMapping();
  if (!mapping) return { ok: false, error: "Direct mapping not discovered. Click Discover Mapping first." };
  if (!rowPayload || !rowPayload.transient_print_report_arg) {
    return { ok: false, error: "Direct fetch mapping failed for this report." };
  }
  const fields = rowPayload.transient_form_fields || {};
  const missing = (mapping.requiredFieldNames || []).filter((name) => !Object.prototype.hasOwnProperty.call(fields, name));
  if (missing.length) return { ok: false, error: "Required dynamic form field missing in current NIMS page." };
  try {
    const request = buildDirectRequest(mapping, rowPayload.transient_print_report_arg, fields);
    const response = await fetch(request.url, request.options);
    const contentType = response.headers.get("content-type") || "";
    const buffer = await response.arrayBuffer();
    const classified = classifyReportResponse(buffer, contentType, response.status, safeHostPath(response.url));
    mapping.lastClassification = classified.classification;
    await storeDirectMapping(mapping, safeMappingSummary(mapping, mapping.status || "candidate"));
    if (["html_report_viewer", "html_duplicate_report_page"].includes(classified.classification)) {
      const second = await fetchSecondStageReport(buffer, contentType, response.url);
      if (second) return second;
    }
    const reportError = directFetchErrorForClassification(classified.classification);
    if (reportError) return { ok: false, error: reportError, status: response.status, finalUrlSafeHostPath: safeHostPath(response.url), contentType, classification: classified.classification, byteLength: classified.byteLength, safeKeywords: classified.safeKeywords };
    if (!response.ok) return { ok: false, error: "Direct fetch mapping failed for this report.", status: response.status, finalUrlSafeHostPath: safeHostPath(response.url), contentType };
    return {
      ok: true,
      status: response.status,
      contentType,
      finalUrlSafeHostPath: safeHostPath(response.url),
      classification: classified.classification,
      byteLength: classified.byteLength,
      safeKeywords: classified.safeKeywords,
      base64: arrayBufferToBase64(buffer)
    };
  } catch {
    return { ok: false, error: "Direct fetch mapping failed for this report.", classification: "fetch_error" };
  }
}

function buildDirectRequest(mapping, transientArg, fields) {
  const method = String(mapping.method || "GET").toUpperCase();
  const url = new URL(mapping.pathname || "/", mapping.origin);
  const params = new URLSearchParams();
  for (const name of mapping.requiredFieldNames || []) params.set(name, fields[name] || "");
  if (mapping.modeParameterName) params.set(mapping.modeParameterName, mapping.modeParameterValue || "PRINTREPORT");
  params.set(mapping.argumentParameterName, transientArg);
  if (method === "POST") {
    return {
      url: url.href,
      options: {
        method: "POST",
        credentials: "include",
        redirect: "follow",
        headers: { "Content-Type": "application/x-www-form-urlencoded" },
        body: params.toString()
      }
    };
  }
  url.search = params.toString();
  return { url: url.href, options: { method: "GET", credentials: "include", redirect: "follow" } };
}

async function fetchSecondStageReport(buffer, contentType, baseUrl) {
  const ctype = (contentType || "").toLowerCase();
  if (!ctype.includes("text/html")) return null;
  const html = new TextDecoder("utf-8").decode(buffer.slice(0, 200000));
  const url = findSecondStageUrl(html, baseUrl);
  if (!url || !isAllowedNimsUrl(url)) return null;
  try {
    const response = await fetch(url, { credentials: "include", redirect: "follow" });
    const nextContentType = response.headers.get("content-type") || "";
    const nextBuffer = await response.arrayBuffer();
    const classified = classifyReportResponse(nextBuffer, nextContentType, response.status, safeHostPath(response.url));
    const error = directFetchErrorForClassification(classified.classification);
    if (error) return { ok: false, error, status: response.status, finalUrlSafeHostPath: safeHostPath(response.url), contentType: nextContentType, classification: classified.classification, byteLength: classified.byteLength, safeKeywords: classified.safeKeywords };
    return {
      ok: true,
      status: response.status,
      contentType: nextContentType,
      finalUrlSafeHostPath: safeHostPath(response.url),
      classification: classified.classification,
      byteLength: classified.byteLength,
      safeKeywords: classified.safeKeywords,
      base64: arrayBufferToBase64(nextBuffer)
    };
  } catch {
    return { ok: false, error: "Second-stage report extraction failed.", classification: "fetch_error" };
  }
}

function findSecondStageUrl(html, baseUrl) {
  const patterns = [
    /<(?:iframe|embed|object)[^>]+(?:src|data)\s*=\s*["']([^"']+)["']/i,
    /<a[^>]+href\s*=\s*["']([^"']*(?:pdf|report|print)[^"']*)["']/i,
    /<form[^>]+action\s*=\s*["']([^"']+)["']/i
  ];
  for (const pattern of patterns) {
    const match = html.match(pattern);
    if (!match) continue;
    try {
      return new URL(match[1], baseUrl).href;
    } catch {
      return "";
    }
  }
  return "";
}

function classifyReportResponse(buffer, contentType, status, urlHostPath) {
  const byteLength = buffer ? buffer.byteLength : 0;
  const ctype = (contentType || "").toLowerCase();
  const hostPath = String(urlHostPath || "").toLowerCase();
  if (!buffer || byteLength === 0) return classificationResult("empty_response", byteLength, []);
  const bytes = new Uint8Array(buffer.slice(0, 5));
  const startsPdf = bytes[0] === 0x25 && bytes[1] === 0x50 && bytes[2] === 0x44 && bytes[3] === 0x46;
  if (ctype.includes("application/pdf") || startsPdf) return classificationResult("pdf_report", byteLength, ["pdf"]);
  if (byteLength < 20) return classificationResult("empty_response", byteLength, []);
  if (!ctype.includes("text/html") && !ctype.includes("text/plain")) return classificationResult("unsupported_content_type", byteLength, []);
  const text = new TextDecoder("utf-8").decode(buffer.slice(0, 50000)).toLowerCase();
  if (/\b(login|session expired|session has expired|authentication|captcha|otp|sign in|password)\b/.test(text)) {
    return classificationResult("html_login_or_session", byteLength, safeKeywords(text));
  }
  if (/duplicate\s+result\s+report/.test(text)) {
    return classificationResult("html_duplicate_report_page", byteLength, safeKeywords(text));
  }
  if (/<(?:iframe|embed|object)\b|pdfviewer|viewer|window\.print|print\s*\(/.test(text)) {
    return classificationResult("html_report_viewer", byteLength, safeKeywords(text));
  }
  if (hasReportValues(text) && !/view\s*report/.test(text)) {
    return classificationResult(ctype.includes("text/html") ? "html_report_content" : "text_report", byteLength, safeKeywords(text));
  }
  if ([404, 405, 500].includes(Number(status))) return classificationResult("wrong_endpoint", byteLength, safeKeywords(text));
  return classificationResult(ctype.includes("text/html") ? "html_unrecognized_report_candidate" : "unsupported_content_type", byteLength, safeKeywords(text));
}

function hasReportValues(text) {
  return /\b(hemoglobin|haemoglobin|creatinine|culture|bilirubin|platelet|sodium|potassium|urea|wbc|tlc|report)\b/.test(text)
    && /\d+(?:\.\d+)?/.test(text);
}

function classificationResult(classification, byteLength, safeKeywordsList) {
  return { classification, byteLength, safeKeywords: (safeKeywordsList || []).slice(0, 20) };
}

function safeKeywords(text) {
  const allowed = ["pdf", "report", "viewer", "print", "duplicate", "login", "session", "expired", "hemoglobin", "creatinine", "culture", "bilirubin", "platelet", "sodium", "potassium", "urea", "wbc", "tlc", "iframe", "embed", "object"];
  return allowed.filter((word) => new RegExp(`\\b${word}\\b`, "i").test(text || ""));
}

function directFetchErrorForClassification(classification) {
  if (classification === "pdf_report" || classification === "text_report" || classification === "html_report_content") return "";
  if (classification === "html_login_or_session") return "Session expired or direct fetch missing session context.";
  if (classification === "html_report_viewer") return "Direct fetch returned report viewer HTML, not the report PDF. Second-stage PDF extraction needed.";
  if (classification === "html_duplicate_report_page") return "Direct fetch reached duplicate-report page. Second-stage mapping needed.";
  if (classification === "empty_response") return "Direct fetch returned empty response.";
  if (classification === "wrong_endpoint") return "Direct fetch endpoint is not the report endpoint.";
  if (classification === "unsupported_content_type") return "Direct fetch returned unsupported content type.";
  if (classification === "fetch_error") return "Direct fetch mapping failed for this report.";
  return "Direct fetch returned unrecognized report candidate HTML.";
}

async function detectDirectReportFailure(buffer, contentType) {
  const classified = classifyReportResponse(buffer, contentType, 200, "");
  return directFetchErrorForClassification(classified.classification);
}

async function recordDirectTestResult(result) {
  const mapping = await getPrivateDirectMapping();
  if (!mapping) return { ok: false, error: "Direct mapping not discovered. Click Discover Mapping first." };
  const safe = sanitizeDirectTestResult(result || {});
  mapping.lastTestDirectFetch = safe;
  mapping.lastClassification = safe.classification || "";
  mapping.validated = Boolean(safe.ok && safe.parsed);
  mapping.status = mapping.validated ? "validated" : "failed";
  if (mapping.validated) mapping.validatedAt = new Date().toISOString();
  await storeDirectMapping(mapping, safeMappingSummary(mapping, mapping.status));
  return { ok: true, summary: safeMappingSummary(mapping, mapping.status) };
}

function sanitizeDirectTestResult(result) {
  return {
    ok: Boolean(result.ok),
    parsed: Boolean(result.parsed),
    status: Number(result.status || 0),
    contentType: result.contentType || "",
    endpoint: result.finalUrlSafeHostPath || result.endpoint || "",
    classification: result.classification || "",
    parameterCount: Number(result.parameterCount || 0),
    hasCulture: Boolean(result.hasCulture),
    reportTags: result.reportTags || [],
    errors: (result.errors || []).slice(0, 5)
  };
}

async function getDirectDiagnostics() {
  const mapping = await getPrivateDirectMapping();
  if (!mapping) {
    const data = await chrome.storage.local.get("nimsDirectMappingSummary");
    return { ok: true, diagnostics: { mappingStatus: (data.nimsDirectMappingSummary && data.nimsDirectMappingSummary.status) || "none" } };
  }
  return { ok: true, diagnostics: safeDiagnosticsForMapping(mapping) };
}

function safeDiagnosticsForMapping(mapping) {
  return {
    mappingStatus: mapping.status || "candidate",
    method: mapping.method || "",
    endpoint: safeHostPath(`${mapping.origin || ""}${mapping.pathname || ""}`),
    argumentParameterName: mapping.argumentParameterName || "",
    queryParamNames: mapping.queryParamNames || [],
    postFieldNames: mapping.postFieldNames || [],
    requiredFieldNames: mapping.requiredFieldNames || [],
    discoveredAt: mapping.discoveredAt || "",
    validatedAt: mapping.validatedAt || "",
    lastClassification: mapping.lastClassification || "",
    setPdfTemplateDiscovered: Boolean(mapping.setPdfTemplateDiscovered),
    reportModeParameterName: mapping.modeParameterName || "",
    reportArgumentParameterName: mapping.argumentParameterName || "",
    selectedTestRow: mapping.selectedTestRow || null,
    safeFormStructure: mapping.safeFormStructure || null,
    discoveredRequests: mapping.discoveredRequests || [],
    lastTestDirectFetch: mapping.lastTestDirectFetch || null
  };
}

function safeSelectedRow(row) {
  return {
    date_sent: row && row.date_sent || "",
    report_name: row && row.report_name || "",
    department: row && row.department || "",
    onclick_function_name: row && row.onclick_function_name || "",
    onclick_arg_count: Number(row && row.onclick_arg_count || 0)
  };
}

function safeRequestDiagnostic(candidate) {
  return {
    method: candidate.method || "",
    endpoint: safeHostPath(candidate.url || ""),
    initiator: safeHostPath(candidate.initiator || ""),
    tabId: Number(candidate.tabId || 0),
    frameId: Number(candidate.frameId || 0),
    type: candidate.type || "",
    statusCode: Number(candidate.statusCode || 0),
    contentType: candidate.contentType || "",
    responseSize: Number(candidate.responseSize || 0),
    queryParamNames: queryParamNames(candidate.url || ""),
    postFieldNames: Object.keys(candidate.formData || {}),
    openedPopup: Boolean(candidate.openedPopup),
    argMatch: Boolean(candidate.argMatch)
  };
}

function queryParamNames(url) {
  try {
    return Array.from(new URL(url || "").searchParams.keys());
  } catch {
    return [];
  }
}

/*
  Test-only export. The service worker is not loaded through CommonJS in Chrome,
  but static tests can exercise the response classifier without mocking Chrome.
*/
if (typeof module !== "undefined" && module.exports) {
  module.exports = {
    classifyReportResponse,
    directFetchErrorForClassification,
    safeRequestDiagnostic,
    safeMappingSummary
  };
}

async function storeDirectMapping(privateMapping, summary) {
  if (chrome.storage.session) {
    await chrome.storage.session.set({ nimsDirectPrivateMapping: privateMapping });
  }
  await chrome.storage.local.set({ nimsDirectMappingSummary: summary });
}

async function getPrivateDirectMapping() {
  if (privateDirectMapping) return privateDirectMapping;
  if (!chrome.storage.session) return null;
  const data = await chrome.storage.session.get("nimsDirectPrivateMapping");
  privateDirectMapping = data.nimsDirectPrivateMapping || null;
  return privateDirectMapping;
}

async function getDirectMappingSummary() {
  const mapping = await getPrivateDirectMapping();
  if (mapping) return safeMappingSummary(mapping, mapping.status || "candidate");
  const data = await chrome.storage.local.get("nimsDirectMappingSummary");
  return data.nimsDirectMappingSummary || { status: "none" };
}

async function clearDirectMapping() {
  privateDirectMapping = null;
  if (chrome.storage.session) await chrome.storage.session.remove("nimsDirectPrivateMapping");
  await chrome.storage.local.remove("nimsDirectMappingSummary");
  return { ok: true };
}

function safeMappingSummary(mapping, status) {
  return {
    status,
    method: mapping.method || "",
    endpoint: safeHostPath(`${mapping.origin || ""}${mapping.pathname || ""}`),
    argumentParameterName: mapping.argumentParameterName || "",
    modeParameterName: mapping.modeParameterName || "",
    queryParamNames: mapping.queryParamNames || [],
    requiredFieldNames: mapping.requiredFieldNames || [],
    discoveredAt: mapping.discoveredAt || new Date().toISOString(),
    validatedAt: mapping.validatedAt || "",
    lastClassification: mapping.lastClassification || "",
    lastTestDirectFetch: mapping.lastTestDirectFetch || null
  };
}

function safeHostPath(url) {
  try {
    const parsed = new URL(url || "");
    return `${parsed.hostname}${parsed.pathname}`;
  } catch {
    return "";
  }
}

function safePath(url) {
  try {
    return new URL(url || "").pathname;
  } catch {
    return "";
  }
}

function isAllowedNimsUrl(url) {
  try {
    const parsed = new URL(url || "");
    return parsed.protocol === "https:" && ["nimsts.edu.in", "www.nimsts.edu.in"].includes(parsed.hostname)
      && (/^\/AHIMSG5\//.test(parsed.pathname) || /^\/HISInvestigationG5\//.test(parsed.pathname));
  } catch {
    return false;
  }
}

function unique(values) {
  return Array.from(new Set(values));
}

async function fetchReportWithSession(row, sender) {
  const url = row.source_url || row.href;
  if (!url) {
    if (isSupportedPrintReportRow(row)) {
      return captureReportByClick(row, sender);
    }
    return { ok: false, error: "NIMS onclick/form workflow needs specific mapping" };
  }

  try {
    const response = await fetch(url, { credentials: "include", redirect: "follow" });
    const contentType = response.headers.get("content-type") || "";
    const buffer = await response.arrayBuffer();
    const htmlError = await detectHtmlAuthFailure(buffer, contentType);
    if (htmlError) return { ok: false, error: htmlError, status: response.status, finalUrl: response.url, contentType };
    if (response.ok && buffer.byteLength > 0) {
      return {
        ok: true,
        status: response.status,
        contentType,
        finalUrl: response.url,
        base64: arrayBufferToBase64(buffer)
      };
    }
    const tabResult = await fetchViaTemporaryTab(url);
    return tabResult.ok ? tabResult : { ok: false, error: `Fetch returned ${response.status}` };
  } catch (error) {
    const tabResult = await fetchViaTemporaryTab(url);
    return tabResult.ok ? tabResult : { ok: false, error: error.message };
  }
}

function isSupportedPrintReportRow(row) {
  return Boolean(
    row
    && !row.source_url
    && !row.href
    && row.onclick_function_name === "printReport"
    && Number(row.onclick_arg_count || 0) === 1
  );
}

async function captureReportByClick(row, sender) {
  const tabId = sender && sender.tab && sender.tab.id;
  const frameId = sender && typeof sender.frameId === "number" ? sender.frameId : 0;
  if (!tabId) return { ok: false, error: "Unable to capture NIMS printReport output" };

  let popupTab = null;
  const popupPromise = waitForPopupTab(tabId);
  try {
    await setProgress("Waiting for report popup");
    const clickResult = await chrome.scripting.executeScript({
      target: { tabId, frameIds: [frameId] },
      world: "MAIN",
      func: clickNimsPrintReportRow,
      args: [safeClickLocator(row)]
    });
    const clicked = clickResult && clickResult[0] && clickResult[0].result;
    if (!clicked || clicked.ok === false) {
      return { ok: false, error: (clicked && clicked.error) || "No View Report button found for row" };
    }

    popupTab = await popupPromise;
    if (popupTab && popupTab.id) {
      await setProgress("Capturing report content");
      const captured = await captureLoadedTab(popupTab.id);
      await setProgress("Closing temporary tab");
      await chrome.tabs.remove(popupTab.id).catch(() => {});
      return captured.ok ? captured : { ok: false, error: captured.error || "Report popup opened but content could not be fetched" };
    }

    const sameFrame = await captureSameFrameReport(tabId, frameId);
    if (sameFrame.ok) return sameFrame;
    return { ok: false, error: "printReport did not open a popup/tab" };
  } catch {
    return { ok: false, error: "Unable to capture NIMS printReport output" };
  } finally {
    if (popupTab && popupTab.id) chrome.tabs.remove(popupTab.id).catch(() => {});
  }
}

function safeClickLocator(row) {
  return {
    row_index: Number(row.row_index),
    view_report_button_index: Number(row.view_report_button_index),
    report_name: row.report_name || "",
    date_sent: row.date_sent || "",
    onclick_function_name: row.onclick_function_name || "",
    onclick_arg_count: Number(row.onclick_arg_count || 0)
  };
}

function waitForPopupTab(openerTabId) {
  return new Promise((resolve) => {
    const timeout = setTimeout(done, 6000, null);
    function done(tab) {
      clearTimeout(timeout);
      chrome.tabs.onCreated.removeListener(listener);
      resolve(tab || null);
    }
    function listener(tab) {
      if (tab && tab.openerTabId === openerTabId) done(tab);
    }
    chrome.tabs.onCreated.addListener(listener);
  });
}

async function captureLoadedTab(tabId) {
  try {
    await waitForTabComplete(tabId);
    const tab = await chrome.tabs.get(tabId);
    const finalUrl = tab.url || "";
    if (!finalUrl) return { ok: false, error: "Report popup opened but content could not be fetched" };
    const response = await fetch(finalUrl, { credentials: "include", redirect: "follow" });
    const contentType = response.headers.get("content-type") || "";
    const buffer = await response.arrayBuffer();
    const htmlError = await detectHtmlAuthFailure(buffer, contentType);
    if (htmlError) return { ok: false, error: htmlError, status: response.status, finalUrl, contentType };
    if (!response.ok || buffer.byteLength === 0) {
      return { ok: false, error: "Report popup opened but content could not be fetched", status: response.status, finalUrl, contentType };
    }
    return { ok: true, status: response.status, finalUrl, contentType, base64: arrayBufferToBase64(buffer) };
  } catch {
    return { ok: false, error: "Report popup opened but content could not be fetched" };
  }
}

async function captureSameFrameReport(tabId, frameId) {
  await delay(1500);
  const result = await chrome.scripting.executeScript({
    target: { tabId, frameIds: [frameId] },
    func: readPossibleReportDocument
  }).catch(() => []);
  const payload = result && result[0] && result[0].result;
  if (!payload || !payload.ok) return { ok: false, error: "Unable to capture NIMS printReport output" };
  const bytes = new TextEncoder().encode(payload.text);
  return {
    ok: true,
    status: 200,
    finalUrl: payload.url || "",
    contentType: "text/plain",
    base64: arrayBufferToBase64(bytes)
  };
}

function clickNimsPrintReportRow(locator) {
  function visible(node) {
    if (!node || node.hidden) return false;
    const style = window.getComputedStyle(node);
    return style.display !== "none" && style.visibility !== "hidden";
  }
  function text(node) {
    return ((node && (node.innerText || node.textContent || node.value)) || "").replace(/\s+/g, " ").trim();
  }
  function parseFunctionCall(onclick) {
    const match = String(onclick || "").match(/([A-Za-z_$][\w$]*)\s*\(([\s\S]*)\)/);
    if (!match) return { name: "", count: 0 };
    let count = 0;
    let current = "";
    let quote = "";
    for (let index = 0; index < match[2].length; index += 1) {
      const char = match[2][index];
      if (quote) {
        if (char === quote && match[2][index - 1] !== "\\") quote = "";
      } else if (char === "'" || char === '"') {
        quote = char;
      } else if (char === ",") {
        if (current.trim()) count += 1;
        current = "";
        continue;
      }
      current += char;
    }
    if (current.trim()) count += 1;
    return { name: match[1], count };
  }
  function isPrintReportButton(node) {
    if (!/view\s*report/i.test(text(node))) return false;
    const parsed = parseFunctionCall(node.getAttribute("onclick") || "");
    return parsed.name === locator.onclick_function_name && parsed.count === locator.onclick_arg_count;
  }
  const rows = Array.from(document.querySelectorAll("tr"));
  const row = Number.isFinite(locator.row_index) ? rows[locator.row_index] : null;
  let button = null;
  if (row && visible(row)) {
    button = Array.from(row.querySelectorAll("a, button, input[type='button'], input[type='submit']"))
      .find((node) => visible(node) && isPrintReportButton(node));
  }
  if (!button && Number.isFinite(locator.view_report_button_index) && locator.view_report_button_index >= 0) {
    button = Array.from(document.querySelectorAll("a, button, input[type='button'], input[type='submit']"))
      .filter((node) => visible(node) && isPrintReportButton(node))[locator.view_report_button_index];
  }
  if (!button) return { ok: false, error: "No View Report button found for row" };
  button.click();
  return { ok: true };
}

function readPossibleReportDocument() {
  const text = (document.body && (document.body.innerText || document.body.textContent) || "").replace(/\s+/g, " ").trim();
  const viewReportRows = Array.from(document.querySelectorAll("tr")).filter((row) => /view\s*report/i.test(row.innerText || row.textContent || "")).length;
  if (text.length < 40 || viewReportRows > 5) return { ok: false };
  if (!/\b(hemoglobin|creatinine|culture|bilirubin|platelet|sodium|potassium|report)\b/i.test(text)) return { ok: false };
  return { ok: true, text, url: location.href };
}

async function fetchViaTemporaryTab(url) {
  let tab;
  try {
    tab = await chrome.tabs.create({ url, active: false });
    await waitForTabComplete(tab.id);
    const current = await chrome.tabs.get(tab.id);
    const finalUrl = current.url || url;
    const response = await fetch(finalUrl, { credentials: "include", redirect: "follow" });
    const buffer = await response.arrayBuffer();
    const contentType = response.headers.get("content-type") || "";
    const htmlError = await detectHtmlAuthFailure(buffer, contentType);
    if (htmlError) return { ok: false, error: htmlError, status: response.status, finalUrl, contentType };
    return {
      ok: response.ok,
      status: response.status,
      finalUrl,
      contentType,
      base64: arrayBufferToBase64(buffer)
    };
  } catch (error) {
    return { ok: false, error: `Popup/new-tab workflow needs manual support: ${error.message}` };
  } finally {
    if (tab && tab.id) chrome.tabs.remove(tab.id).catch(() => {});
  }
}

function waitForTabComplete(tabId) {
  return new Promise((resolve) => {
    const timeout = setTimeout(done, 8000);
    function done() {
      clearTimeout(timeout);
      chrome.tabs.onUpdated.removeListener(listener);
      resolve();
    }
    function listener(updatedTabId, info) {
      if (updatedTabId === tabId && info.status === "complete") done();
    }
    chrome.tabs.onUpdated.addListener(listener);
  });
}

function setProgress(message) {
  return chrome.storage.local.set({ nimsFastSummaryProgress: message });
}

function delay(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

function arrayBufferToBase64(buffer) {
  let binary = "";
  const bytes = new Uint8Array(buffer);
  for (let i = 0; i < bytes.byteLength; i += 1) binary += String.fromCharCode(bytes[i]);
  return btoa(binary);
}

async function detectHtmlAuthFailure(buffer, contentType) {
  const ctype = (contentType || "").toLowerCase();
  if (!ctype.includes("text/html")) return "";
  const text = new TextDecoder("utf-8").decode(buffer.slice(0, 5000)).toLowerCase();
  if (/\b(login|session expired|session has expired|authentication|captcha|otp|sign in|password)\b/.test(text)) {
    return "Session expired or login page returned";
  }
  return "HTML response is not a recognizable report";
}

const DASHBOARD_URL_PATTERN = "https://nims-results-cockpit-ne5nig.v2.appdeploy.ai/*";
const NIMS_LOGIN_URL_DASHBOARD = "https://www.nimsts.edu.in/AHIMSG5/hissso/loginLogin.action";
let dashboardLoginWindowId = null;
let dashboardHostWindowId = null;
let dashboardWorkerTabId = null;
let dashboardLastAuthenticated = null;

async function pushDashboardEvent(eventType, payload) {
  const tabs = await chrome.tabs.query({ url: [DASHBOARD_URL_PATTERN] }).catch(() => []);
  await Promise.all(tabs.map(tab => tab.id
    ? chrome.tabs.sendMessage(tab.id, { type: "NIMS_DASHBOARD_EVENT", eventType, payload: payload || {} }).catch(() => {})
    : Promise.resolve()));
}

// chrome.storage.session survives MV3 service-worker suspension during manual CAPTCHA.
const DASHBOARD_PENDING_LOGIN_KEY = "nimsDashboardPendingLogin";
let dashboardLoginClosing = false;

async function readPendingDashboardLogin() {
  try {
    const stored = (await chrome.storage.session.get(DASHBOARD_PENDING_LOGIN_KEY))[DASHBOARD_PENDING_LOGIN_KEY];
    if (stored && Number.isInteger(stored.popupWindowId)) return stored;
  } catch {}
  return Number.isInteger(dashboardLoginWindowId)
    ? { popupWindowId: dashboardLoginWindowId, hostWindowId: dashboardHostWindowId }
    : null;
}

async function savePendingDashboardLogin(popupWindowId, hostWindowId) {
  dashboardLoginWindowId = popupWindowId;
  dashboardHostWindowId = hostWindowId;
  try {
    await chrome.storage.session.set({
      [DASHBOARD_PENDING_LOGIN_KEY]: { popupWindowId, hostWindowId }
    });
  } catch {}
}

async function clearPendingDashboardLogin() {
  dashboardLoginWindowId = null;
  dashboardHostWindowId = null;
  try { await chrome.storage.session.remove(DASHBOARD_PENDING_LOGIN_KEY); } catch {}
}

async function finishDashboardLogin(tab) {
  if (dashboardLoginClosing || !tab || !tab.id) return;
  const pending = await readPendingDashboardLogin();
  if (!pending || tab.windowId !== pending.popupWindowId) return;
  const hostWindowId = pending.hostWindowId;
  if (!Number.isInteger(hostWindowId) || hostWindowId === pending.popupWindowId) return;
  dashboardLoginClosing = true;
  try {
    // Keep the authenticated NIMS tab for subsequent API calls. Move it before
    // closing ONLY the popup created by this connector, never a user-owned tab.
    await chrome.tabs.move(tab.id, { windowId: hostWindowId, index: -1 });
    dashboardWorkerTabId = tab.id;
    try {
      const dashboardTabs = await chrome.tabs.query({
        windowId: hostWindowId, url: [DASHBOARD_URL_PATTERN]
      });
      const dashboardTab = dashboardTabs.find(item => item.id);
      if (dashboardTab) await chrome.tabs.update(dashboardTab.id, { active: true });
    } catch {}
    try { await chrome.windows.remove(pending.popupWindowId); } catch {}
    try { await chrome.windows.update(hostWindowId, { focused: true }); } catch {}
    await clearPendingDashboardLogin();
  } catch {
    // If the authenticated tab could not be preserved, keep its login window open.
  } finally {
    dashboardLoginClosing = false;
  }
}

async function handleDashboardSessionState(state, sender) {
  const tab = sender && sender.tab;
  if (!tab || !tab.id) return;
  if (state && state.authenticated) {
    dashboardWorkerTabId = tab.id;
    dashboardLastAuthenticated = {
      tabId: tab.id,
      frameId: typeof sender.frameId === "number" ? sender.frameId : 0,
      patient: state.patient || {},
      updatedAt: Date.now()
    };
    await finishDashboardLogin(tab);
    await pushDashboardEvent("KBP_NIMS_STATUS", { ok: true, loggedIn: true, state: "logged_in" });
  }
}

async function frameIdsForTab(tabId) {
  const frames = await chrome.webNavigation.getAllFrames({ tabId }).catch(() => []);
  const ids = frames.map(frame => frame.frameId);
  return ids.length ? ids : [0];
}

async function messageFrames(tabId, message) {
  const frameIds = await frameIdsForTab(tabId);
  const out = [];
  for (const frameId of frameIds) {
    try {
      const response = await chrome.tabs.sendMessage(tabId, message, { frameId });
      if (response) out.push({ frameId, response });
    } catch {}
  }
  return out;
}

async function probeNimsTab(tabId) {
  const responses = await messageFrames(tabId, { type: "NIMS_BRIDGE_PROBE" });
  const states = responses.map(item => ({ frameId: item.frameId, ...(item.response.state || {}) }));
  return {
    tabId,
    states,
    authenticated: states.some(state => state.authenticated),
    crFrame: states.find(state => state.crFieldReady) || null,
    reportFrame: states.find(state => Number(state.reportRows || 0) > 0) || null
  };
}

async function getDashboardSessionStatus() {
  // Reconfirm authentication from an actual protected NIMS frame; a login URL
  // or a stale popup ID is never evidence of a valid session.
  const tabs = await chrome.tabs.query({ url: NIMS_URL_FILTERS }).catch(() => []);
  for (const tab of tabs) {
    if (!tab.id) continue;
    const probe = await probeNimsTab(tab.id);
    if (probe.authenticated) {
      dashboardWorkerTabId = tab.id;
      dashboardLastAuthenticated = { tabId: tab.id, frameId: 0, updatedAt: Date.now() };
      await finishDashboardLogin(tab);
      return { ok: true, loggedIn: true, state: "logged_in" };
    }
  }
  const pending = await readPendingDashboardLogin();
  if (!pending) return { ok: true, loggedIn: false, state: "logged_out" };
  try {
    await chrome.windows.get(pending.popupWindowId);
    return { ok: true, loggedIn: false, state: "signing_in" };
  } catch {
    await clearPendingDashboardLogin();
    return { ok: true, loggedIn: false, state: "logged_out" };
  }
}

async function openDashboardLogin(sender) {
  const current = await getDashboardSessionStatus();
  if (current.loggedIn) return current;
  const pending = await readPendingDashboardLogin();
  if (pending) {
    try {
      await chrome.windows.update(pending.popupWindowId, { focused: true });
      return { ok: true, loggedIn: false, state: "signing_in" };
    } catch { await clearPendingDashboardLogin(); }
  }
  const dashboardTabs = await chrome.tabs.query({ url: [DASHBOARD_URL_PATTERN] }).catch(() => []);
  const hostWindowId = sender && sender.tab && Number.isInteger(sender.tab.windowId)
    ? sender.tab.windowId
    : (dashboardTabs[0] && dashboardTabs[0].windowId);
  if (!Number.isInteger(hostWindowId)) {
    return { ok: false, loggedIn: false, state: "error", error: "Dashboard window was not found. Refresh the dashboard and retry." };
  }
  const created = await chrome.windows.create({
    url: NIMS_LOGIN_URL_DASHBOARD,
    type: "popup",
    width: 1160,
    height: 820,
    focused: true
  });
  if (!Number.isInteger(created.id)) {
    return { ok: false, loggedIn: false, state: "error", error: "Unable to open the NIMS login window." };
  }
  await savePendingDashboardLogin(created.id, hostWindowId);
  await pushDashboardEvent("KBP_NIMS_STATUS", { ok: true, loggedIn: false, state: "signing_in" });
  return { ok: true, loggedIn: false, state: "signing_in" };
}

async function waitForTabCompleteSafe(tabId, timeoutMs = 15000) {
  const started = Date.now();
  while (Date.now() - started < timeoutMs) {
    try {
      const tab = await chrome.tabs.get(tabId);
      if (tab.status === "complete") return true;
    } catch { return false; }
    await delay(250);
  }
  return false;
}

async function ensureDashboardWorkerTab() {
  if (dashboardWorkerTabId) {
    try {
      await chrome.tabs.get(dashboardWorkerTabId);
      const probe = await probeNimsTab(dashboardWorkerTabId);
      if (probe.authenticated) return dashboardWorkerTabId;
    } catch {}
  }
  const status = await getDashboardSessionStatus();
  if (status.loggedIn && dashboardWorkerTabId) return dashboardWorkerTabId;
  const created = await chrome.tabs.create({ url: NIMS_LOGIN_URL_DASHBOARD, active: false });
  if (!created.id) throw new Error("Unable to open authenticated NIMS session.");
  dashboardWorkerTabId = created.id;
  await waitForTabCompleteSafe(created.id);
  for (let i = 0; i < 20; i += 1) {
    const probe = await probeNimsTab(created.id);
    if (probe.authenticated) return created.id;
    await delay(350);
  }
  throw new Error("NIMS session is not authenticated. Sign in again.");
}

async function openOneCrNavigationStep(tabId) {
  const frameIds = await frameIdsForTab(tabId);
  const ordered = [0, ...frameIds.filter(frameId => frameId !== 0)];
  const responses = [];

  // Important: do not stop at the first frame that merely says "ok".
  // In the NIMS frameset the top shell can be waiting/cooldown while the menu
  // frame is the one that can actually click Investigation or the CR-wise item.
  // Give every injected frame one bounded navigation opportunity per cycle.
  for (const frameId of ordered) {
    try {
      const response = await chrome.tabs.sendMessage(
        tabId,
        { type: "NIMS_BRIDGE_OPEN_CR" },
        { frameId }
      );
      if (response) responses.push({ frameId, response });
    } catch {}
  }

  if (!responses.length) return { ok: false };

  const score = (item) => {
    const response = item.response || {};
    const stage = String(response.stage || response.detectedStage || "");
    const action = String(response.action || "");
    let value = response.ok ? 10 : 0;
    if (response.done) value += 1000;
    if (stage === "report_list") value += 900;
    if (stage === "cr_search") value += 800;
    if (stage === "investigation_menu") value += 500;
    if (stage === "home") value += 300;
    if (/clicked_|selected_|called_|navigated_/i.test(action)) value += 200;
    if (/waiting|cooldown|none/i.test(action)) value -= 50;
    if (item.frameId !== 0) value += 5;
    return value;
  };

  responses.sort((a, b) => score(b) - score(a));
  const best = responses[0];
  return { ok: Boolean(best.response && best.response.ok), frameId: best.frameId, response: best.response };
}

async function findCrFrame(tabId) {
  let lastStep = null;
  for (let attempt = 0; attempt < 24; attempt += 1) {
    const probe = await probeNimsTab(tabId);
    if (probe.crFrame) return probe.crFrame.frameId;
    lastStep = await openOneCrNavigationStep(tabId);
    await delay(attempt < 6 ? 550 : 850);
  }
  const response = lastStep && lastStep.response ? lastStep.response : {};
  const stage = String(response.stage || response.detectedStage || "").trim();
  const action = String(response.action || "").trim();
  const detail = [stage, action].filter(Boolean).join("/");
  throw new Error(
    "Unable to open the NIMS CR-wise results page"
    + (detail ? " (last navigation: " + detail + ")" : "")
    + "."
  );
}

async function waitForReportFrame(tabId) {
  for (let attempt = 0; attempt < 30; attempt += 1) {
    const probe = await probeNimsTab(tabId);
    if (probe.reportFrame) return probe.reportFrame.frameId;
    await delay(500);
  }
  throw new Error("NIMS did not return a result list for this CR number.");
}

function cultureNarrative(culture) {
  if (!culture) return "";
  const organisms = Array.isArray(culture.organisms) && culture.organisms.length
    ? culture.organisms.join(", ")
    : String(culture.organism || "");
  const pieces = [
    culture.site_specimen || culture.site || culture.specimen || "",
    culture.result || culture.result_status || "",
    organisms,
    culture.growth_quantity || "",
    culture.comment || "",
    Array.isArray(culture.susceptible_antibiotics) && culture.susceptible_antibiotics.length ? "Susceptible: " + culture.susceptible_antibiotics.join(", ") : "",
    Array.isArray(culture.resistant_antibiotics) && culture.resistant_antibiotics.length ? "Resistant: " + culture.resistant_antibiotics.join(", ") : ""
  ].filter(Boolean);
  return pieces.join(" · ");
}

function createBulkRequestId() {
  return "bulk-" + Date.now().toString(36) + "-" + Math.random().toString(36).slice(2, 10);
}

function waitForBulkCapture(tabId, requestId, timeoutMs = 40000) {
  const previous = pendingBulk.get(tabId);
  if (previous) {
    clearTimeout(previous.timer);
    previous.reject(new Error("A newer NIMS bulk request replaced the previous request."));
  }
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => {
      pendingBulk.delete(tabId);
      reject(new Error("NIMS Custom Sheet bulk API response was not captured."));
    }, timeoutMs);
    pendingBulk.set(tabId, { requestId, resolve, reject, timer });
  });
}

function acceptBulkCapture(message, sender) {
  const tabId = sender && sender.tab && sender.tab.id;
  if (!tabId) return false;
  const pending = pendingBulk.get(tabId);
  if (!pending || pending.requestId !== String(message.requestId || "")) return false;
  clearTimeout(pending.timer);
  pendingBulk.delete(tabId);
  pending.resolve(message.body);
  return true;
}

async function optionalBulkReportMetadata(crNo) {
  if (!self.NimsRestApi || !self.NimsRestApi.fetchReportList) return [];
  try {
    const timeout = new Promise(resolve => setTimeout(() => resolve(null), 3500));
    const normalized = await Promise.race([
      self.NimsRestApi.fetchReportList(crNo, fetch, "33101"),
      timeout
    ]);
    if (!normalized) return [];
    return (normalized.reports || []).map(report => ({
      id: report.id,
      title: report.title,
      date: report.date,
      url: report.url || (report.token && self.NimsRestApi.verifiedReportUrlForToken
        ? self.NimsRestApi.verifiedReportUrlForToken(report.token)
        : ""),
      token: report.token || ""
    }));
  } catch (error) {
    if (error && error.code === "NIMS_IDENTITY_MISMATCH") throw error;
    return [];
  }
}

function canonicalReportKey(report, listIndex, rowIndex) {
  const clean = value => String(value == null ? "" : value).trim().toLowerCase();
  const url = clean(report.url || report.resolvedUrl);
  const doc = clean(report.documentReference || report.documentRef);
  const stage = clean(report.reportStage || report.stage);
  const reportNo = clean(report.reportNumber || report.reportNo);
  const accession = clean(report.labNumber || report.labNo);
  const sample = clean(report.sampleNumber || report.sampleNo);
  const identity = [doc, reportNo, accession, sample, stage].join("|");
  if (url) return "pdf|" + url + "|" + identity;
  if (doc || reportNo) return "document|" + identity;
  const sourceId = clean(report.sourceOrderId || report.id);
  if (sourceId) return "source|" + sourceId + "|" + accession + "|" + sample + "|" + stage;
  return "unidentified|" + listIndex + "|" + rowIndex;
}

function mergeReportInventories(...lists) {
  const merged = new Map();
  lists.forEach((list, listIndex) => {
    (Array.isArray(list) ? list : []).forEach((report, rowIndex) => {
      if (!report || (!report.title && !report.url)) return;
      const key = canonicalReportKey(report, listIndex, rowIndex);
      const previous = merged.get(key);
      if (!previous) { merged.set(key, { ...report }); return; }
      const updated = { ...previous };
      for (const [field, value] of Object.entries(report)) {
        if (value !== undefined && value !== null && value !== "") updated[field] = value;
      }
      merged.set(key, updated);
    });
  });
  return Array.from(merged.values());
}

async function fetchBrowserReportInventory(tabId, crNo) {
  const existing = await probeNimsTab(tabId);
  let inventoryTabId = tabId;
  let temporaryTabId = null;
  let reportFrameId = null;

  if (existing.reportFrame) {
    const displayedCrNo = String(existing.reportFrame.patient && existing.reportFrame.patient.crNo || "").replace(/\D/g, "");
    if (displayedCrNo === crNo) reportFrameId = existing.reportFrame.frameId;
  }

  try {
    if (reportFrameId === null) {
      // Isolate report inventory from the Trends tab used by the structured API.
      // The inactive tab shares the already-authenticated NIMS browser session.
      const created = await chrome.tabs.create({ url: NIMS_LOGIN_URL_DASHBOARD, active: false });
      if (!created.id) throw new Error("Unable to open NIMS source-report inventory.");
      temporaryTabId = created.id;
      inventoryTabId = created.id;
      await waitForTabCompleteSafe(inventoryTabId);

      const crFrameId = await findCrFrame(inventoryTabId);
      let submitted;
      try {
        submitted = await chrome.tabs.sendMessage(
          inventoryTabId,
          { type: "NIMS_BRIDGE_SUBMIT_CR", crNo },
          { frameId: crFrameId }
        );
      } catch (error) {
        if (!/back\/forward cache|message channel is closed/i.test(String(error && error.message || ""))) throw error;
        submitted = { ok: true };
      }
      if (!submitted || submitted.ok === false) throw new Error((submitted && submitted.error) || "Unable to submit CR number for report inventory.");
      reportFrameId = await waitForReportFrame(inventoryTabId);
    }

    const extracted = await chrome.tabs.sendMessage(
      inventoryTabId,
      { type: "NIMS_BRIDGE_EXTRACT_DASHBOARD_DATA" },
      { frameId: reportFrameId }
    );
    const returnedCrNo = String(extracted && extracted.patient && extracted.patient.crNo || "").replace(/\D/g, "");
    if ((extracted && extracted.patient && extracted.patient.identityConflict) || (returnedCrNo && returnedCrNo !== crNo)) {
      const error = new Error("NIMS identity verification failed while loading source reports.");
      error.code = "NIMS_IDENTITY_MISMATCH";
      throw error;
    }
    if (!returnedCrNo) {
      const error = new Error("NIMS source-report page did not expose a verifiable CR number.");
      error.code = "NIMS_IDENTITY_UNVERIFIED";
      throw error;
    }

    return {
      reports: Array.isArray(extracted && extracted.reports) ? extracted.reports : [],
      reportCount: Number(extracted && extracted.reportCount || 0),
      linkedReportCount: Number(extracted && extracted.linkedReportCount || 0)
    };
  } finally {
    if (temporaryTabId) chrome.tabs.remove(temporaryTabId).catch(() => {});
  }
}
async function enrichBulkReportInventory(tabId, crNo, restReports) {
  const current = Array.isArray(restReports) ? restReports : [];
  const directCount = current.filter(report => report && report.url).length;
  if (current.length && directCount === current.length) {
    return { reports: current, source: "report_list_rest", browserUsed: false };
  }
  try {
    const browser = await fetchBrowserReportInventory(tabId, crNo);
    return {
      reports: mergeReportInventories(current, browser.reports),
      source: "authenticated_report_inventory",
      browserUsed: true,
      browserReportCount: browser.reportCount,
      browserLinkedReportCount: browser.linkedReportCount
    };
  } catch (error) {
    if (error && error.code === "NIMS_IDENTITY_MISMATCH") throw error;
    return {
      reports: current,
      source: current.length ? "report_list_rest_partial" : "report_inventory_unavailable",
      browserUsed: true,
      error: error && error.message ? error.message : "Source-report inventory unavailable."
    };
  }
}

async function fetchStructuredBulkResults(tabId, crNo) {
  const opened = await chrome.tabs.sendMessage(tabId, { type: "NIMS_BULK_OPEN_TRENDS" });
  if (!opened || !opened.ok) throw new Error((opened && opened.error) || "Unable to open NIMS Investigation Trends.");

  const requestId = createBulkRequestId();
  const capturePromise = waitForBulkCapture(tabId, requestId);
  let run;
  try {
    run = await chrome.tabs.sendMessage(tabId, {
      type: "NIMS_BULK_RUN_CUSTOM",
      crNo,
      requestId
    });
  } catch (error) {
    const pending = pendingBulk.get(tabId);
    if (pending && pending.requestId === requestId) {
      clearTimeout(pending.timer);
      pendingBulk.delete(tabId);
      pending.reject(error);
    }
    throw error;
  }

  if (!run || !run.ok) {
    const pending = pendingBulk.get(tabId);
    if (pending && pending.requestId === requestId) {
      clearTimeout(pending.timer);
      pendingBulk.delete(tabId);
      pending.reject(new Error((run && run.error) || "NIMS Custom Sheet retrieval failed."));
    }
    throw new Error((run && run.error) || "NIMS Custom Sheet retrieval failed.");
  }

  const rawBulk = await capturePromise;
  const restReportIndex = await optionalBulkReportMetadata(crNo);
  const inventory = await enrichBulkReportInventory(tabId, crNo, restReportIndex);
  const reportIndex = inventory.reports;
  const bundle = self.NimsBulkNormalizer.normalizeBulk(rawBulk, crNo, {
    patient: run.value && run.value.patient ? run.value.patient : { crNo },
    reportIndex
  });
  bundle.schemaVersion = "nims-clinical-bundle/1.0";
  bundle.source = "nims_bulk_api";
  if (bundle.patient) {
    bundle.patient.provenance = { source: "nims", identityVerified: true };
  }
  bundle.results = (bundle.results || []).map(result => ({
    ...result,
    provenance: { ...(result.provenance || {}), source: "nims", retrieval: "nims_bulk_api" }
  }));
  bundle.reports = (bundle.reports || []).map(report => ({
    ...report,
    provenance: { ...(report.provenance || {}), source: "nims", retrieval: "nims_rest_report_list" }
  }));
  bundle.coverage = {
    ...(bundle.coverage || {}),
    reportInventoryAvailable: reportIndex.length > 0,
    reportInventorySource: inventory.source,
    linkedReportCount: reportIndex.filter(report => report && report.url).length,
    structuredApiResultCount: Array.isArray(bundle.results) ? bundle.results.length : 0
  };
  bundle.reportInventory = {
    source: inventory.source,
    browserUsed: Boolean(inventory.browserUsed),
    reportCount: reportIndex.length,
    linkedReportCount: reportIndex.filter(report => report && report.url).length
  };
  return bundle;
}

async function tryBulkApiForDashboard(tabId, crNo) {
  if (!self.NimsBulkNormalizer) {
    return { ok: false, reason: "Structured NIMS bulk normalizer unavailable.", code: "NIMS_BULK_UNAVAILABLE" };
  }
  try {
    const bundle = await fetchStructuredBulkResults(tabId, crNo);
    if (!bundle || !Array.isArray(bundle.results) || !bundle.results.length) {
      return { ok: false, reason: "NIMS Custom Sheet API returned no structured values.", code: "NIMS_BULK_EMPTY" };
    }
    return {
      ok: true,
      bundle,
      diagnostics: {
        source: "nims_bulk_api",
        resultCount: bundle.results.length,
        reportCount: Array.isArray(bundle.reports) ? bundle.reports.length : 0
      }
    };
  } catch (error) {
    return {
      ok: false,
      reason: error && error.message ? error.message : "NIMS Custom Sheet API retrieval failed.",
      code: error && error.code ? error.code : "NIMS_BULK_FAILED"
    };
  }
}

function bundleFromParsedReports(crNo, extracted, state) {
  const reports = ((extracted && extracted.reports) || []).map(report => ({
    ...report,
    provenance: { source: "nims" }
  }));
  const availableOriginals = new Set(reports.map(report => report.url).filter(Boolean));
  const results = [];
  let resultIndex = 0;
  const parsedReports = (state && state.parsedReports) || [];
  for (const report of parsedReports) {
    const sourcePdf = report.sourceDocumentUrl || "";
    const pdfUrl = availableOriginals.has(sourcePdf) ? sourcePdf : "";
    for (const parameter of report.parameters || []) {
      results.push({
        id: "nims-" + (++resultIndex),
        group: report.report_type || (report.report_tags || []).join(", "),
        test: report.report_name || parameter.name || "Investigation",
        parameter: parameter.canonical_name || parameter.name || "Result",
        date: parameter.date_sent || report.date_sent || "",
        value: parameter.value == null ? "" : String(parameter.value),
        unit: parameter.unit || "",
        refRange: parameter.reference_range || "",
        abnormal: parameter.abnormal_flag || "unknown",
        reportId: report.report_id || "",
        pdfUrl,
        provenance: { source: "nims" }
      });
    }
    const cultures = [];
    if (report.culture) cultures.push(report.culture);
    if (Array.isArray(report.culture_results)) cultures.push(...report.culture_results);
    for (const culture of cultures) {
      const narrative = cultureNarrative(culture);
      if (!narrative) continue;
      results.push({
        id: "nims-" + (++resultIndex),
        group: "Microbiology",
        test: report.report_name || "Culture",
        parameter: "Culture result",
        date: culture.reporting_date || culture.collection_date || culture.date_sent || report.date_sent || "",
        value: narrative,
        reportId: report.report_id || "",
        pdfUrl,
        provenance: { source: "nims" }
      });
    }
  }
  return {
    schemaVersion: "nims-clinical-bundle/1.0",
    generatedAt: new Date().toISOString(),
    patient: {
      name: extracted && extracted.patient ? extracted.patient.name || "" : "",
      crNo: extracted && extracted.patient && extracted.patient.crNo ? extracted.patient.crNo : crNo,
      provenance: { source: "nims", identityVerified: true }
    },
    results,
    reports,
    enquiryRows: [],
    coverage: {
      resultCount: results.length,
      reportCount: reports.length,
      parsedReportCount: parsedReports.length
    }
  };
}

async function tryRestApiForDashboard(crNo) {
  if (!self.NimsRestApi) return { ok: false, fallback: true, reason: "REST adapter unavailable." };
  try {
    const reportList = await self.NimsRestApi.fetchReportList(crNo, fetch, "33101");
    const diagnostics = self.NimsRestApi.safeDiagnostics(reportList);
    // reportList is now the preferred discovery path. Until a returned row exposes a
    // verified report URL/token contract, parsing remains on the proven browser path.
    // This is deliberately fail-closed: never guess a report URL from patient data.
    const usable = reportList.reports
      .map(report => ({
        ...report,
        resolvedUrl: report.url || self.NimsRestApi.verifiedReportUrlForToken(report.token)
      }))
      .filter(report => report.resolvedUrl);
    if (!usable.length) return { ok: false, fallback: true, diagnostics, reason: "REST report rows expose neither a verified report URL nor a safe report token." };

    const parsedReports = [];
    const sourceReports = [];
    const reportDiagnostics = { attempted: usable.length, fetchFailures: 0, classificationFailures: 0, parseFailures: 0, parsed: 0 };
    for (const report of usable) {
      try {
        const response = await fetch(report.resolvedUrl, { method: "GET", credentials: "include", redirect: "follow" });
        const contentType = response.headers.get("content-type") || "";
        const buffer = await response.arrayBuffer();
        const classified = classifyReportResponse(buffer, contentType, response.status, safeHostPath(response.url));
        if (!response.ok) {
          reportDiagnostics.fetchFailures += 1;
          continue;
        }
        if (directFetchErrorForClassification(classified.classification)) {
          reportDiagnostics.classificationFailures += 1;
          continue;
        }
        const parsed = await callHelper("/parse-report", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({
            report_id: report.id,
            report_name: report.title,
            date_sent: report.date,
            content_type: contentType,
            pdf_base64: arrayBufferToBase64(buffer)
          })
        });
        if (parsed && parsed.ok && parsed.data) {
          parsedReports.push({ ...parsed.data, sourceDocumentUrl: report.resolvedUrl, sourceDocumentId: report.id });
          sourceReports.push({ id: report.id, title: report.title, date: report.date, department: report.department,
            url: report.resolvedUrl, labNumber: report.labNumber || "", sampleNumber: report.sampleNumber || "",
            reportNumber: report.reportNumber || "", reportStage: report.reportStage || "" });
          reportDiagnostics.parsed += 1;
        } else {
          reportDiagnostics.parseFailures += 1;
        }
      } catch {
        reportDiagnostics.fetchFailures += 1;
      }
    }
    Object.assign(diagnostics, reportDiagnostics);
    if (!parsedReports.length) return { ok: false, fallback: true, diagnostics, reason: "REST discovery succeeded but no report parsed through the verified report URLs." };
    const extracted = { patient: { name: reportList.patientName || "", crNo: reportList.returnedCrNo || crNo }, reports: sourceReports };
    const bundle = bundleFromParsedReports(crNo, extracted, { parsedReports });
    if (!bundle.results.length) return { ok: false, fallback: true, diagnostics, reason: "REST reports parsed without structured values." };
    bundle.source = "nims_rest_api";
    bundle.coverage = { resultCount: bundle.results.length, reportCount: reportList.reports.length, parsedReportCount: parsedReports.length };
    return { ok: true, bundle, diagnostics };
  } catch (error) {
    return {
      ok: false,
      fallback: true,
      reason: error && error.message ? error.message : "NIMS REST retrieval failed.",
      code: error && error.code ? error.code : ""
    };
  }
}

async function fetchCrForDashboardLegacy(crNo) {
  const tabId = await ensureDashboardWorkerTab();
  const existing = await probeNimsTab(tabId);
  let reportFrameId = null;
  if (existing.reportFrame) {
    const displayedCrNo = String(existing.reportFrame.patient && existing.reportFrame.patient.crNo || "").replace(/\D/g, "");
    if (displayedCrNo === crNo) reportFrameId = existing.reportFrame.frameId;
    else {
      // A previous CR's list must never be reused for a new request. Return to
      // the authenticated shell and let its native menu build a fresh SSO URL.
      await chrome.tabs.update(tabId, { url: NIMS_LOGIN_URL_DASHBOARD });
      await waitForTabCompleteSafe(tabId);
    }
  }
  if (reportFrameId === null) {
    const crFrameId = await findCrFrame(tabId);
    let submitted;
    try {
      submitted = await chrome.tabs.sendMessage(tabId, { type: "NIMS_BRIDGE_SUBMIT_CR", crNo }, { frameId: crFrameId });
    } catch (error) {
      // A successful form submission can navigate before Chrome delivers the
      // reply, closing the old content-script port as it enters page cache.
      if (!/back\/forward cache|message channel is closed/i.test(String(error && error.message || ""))) throw error;
      submitted = { ok: true };
    }
    if (!submitted || submitted.ok === false) throw new Error((submitted && submitted.error) || "Unable to submit CR number.");
    reportFrameId = await waitForReportFrame(tabId);
  }
  const extracted = await chrome.tabs.sendMessage(tabId, { type: "NIMS_BRIDGE_EXTRACT_DASHBOARD_DATA" }, { frameId: reportFrameId });
  const returnedCrNo = String(extracted && extracted.patient && extracted.patient.crNo || "").replace(/\D/g, "");
  if ((extracted && extracted.patient && extracted.patient.identityConflict) || (returnedCrNo && returnedCrNo !== crNo)) {
    const error = new Error("NIMS identity verification failed: the returned page contains a conflicting CR number. Results were not retrieved.");
    error.code = "NIMS_IDENTITY_MISMATCH";
    throw error;
  }
  if (!returnedCrNo) {
    const error = new Error("NIMS identity verification failed: the returned report page does not display a verifiable CR number. Results were not retrieved.");
    error.code = "NIMS_IDENTITY_UNVERIFIED";
    throw error;
  }
  const processed = await chrome.tabs.sendMessage(tabId, { type: "NIMS_BRIDGE_RUN_SUMMARY", mode: "bulk_full" }, { frameId: reportFrameId });
  if (!processed || processed.ok === false) {
    const reason = processed && processed.error ? processed.error : "NIMS values could not be parsed.";
    throw new Error("The CR result list opened, but structured value extraction failed: " + reason);
  }
  const bundle = bundleFromParsedReports(crNo, extracted, processed.state);
  if (!bundle.results.length) throw new Error("The NIMS result list opened, but no structured result values were produced.");
  bundle.source = "authenticated_browser_fallback";
  return bundle;
}

function normalizeDashboardRequestId(value) {
  const raw = String(value || "").trim();
  if (/^[A-Za-z0-9._:-]{8,128}$/.test(raw)) return raw;
  return "dash-" + Date.now().toString(36) + "-" + Math.random().toString(36).slice(2, 10);
}

async function fetchCrForDashboard(rawCrNo, sender, rawRequestId) {
  const crNo = String(rawCrNo || "").replace(/\D/g, "");
  const requestId = normalizeDashboardRequestId(rawRequestId);
  if (!/^\d{15}$/.test(crNo)) return { ok: false, error: "Enter the 15-digit NIMS CR number.", requestId };
  const startedAt = Date.now();
  const attempts = [];
  const context = { requestId, crNo };
  const stage = async (name, detail) => pushDashboardEvent("KBP_NIMS_RETRIEVAL_STAGE", {
    ...context,
    stage: name,
    detail: detail || ""
  });
  try {
    const session = await getDashboardSessionStatus();
    if (!session.loggedIn) {
      await openDashboardLogin(sender);
      await pushDashboardEvent("KBP_NIMS_AUTH_REQUIRED", {
        ...context,
        state: "signing_in",
        preferredSource: "nims_bulk_api"
      });
      return { ok: true, pendingAuth: true, requestId };
    }

    await pushDashboardEvent("KBP_NIMS_FETCH_STARTED", {
      ...context,
      preferredSource: "nims_bulk_api"
    });
    await stage("structured_api", "Opening NIMS Investigation Trends and requesting structured values.");

    const workerTabId = await ensureDashboardWorkerTab();
    const bulkStarted = Date.now();
    const bulk = await tryBulkApiForDashboard(workerTabId, crNo);
    attempts.push({
      source: "nims_bulk_api",
      ok: Boolean(bulk.ok),
      code: bulk.ok ? "" : (bulk.code || "NIMS_BULK_FAILED"),
      reason: bulk.ok ? "" : (bulk.reason || "The structured NIMS API did not return usable results."),
      durationMs: Date.now() - bulkStarted,
      diagnostics: bulk.diagnostics || {}
    });
    if (!bulk.ok && bulk.code === "NIMS_IDENTITY_MISMATCH") {
      const mismatch = new Error("NIMS identity verification failed: the structured API returned a different CR number. Results were not retrieved.");
      mismatch.code = bulk.code;
      throw mismatch;
    }

    let bundle;
    let source;
    if (bulk.ok) {
      bundle = bulk.bundle;
      source = "nims_bulk_api";
    } else {
      await stage("report_list", "Structured values were unavailable; checking verified report-list REST retrieval.");
      const restStarted = Date.now();
      const rest = await tryRestApiForDashboard(crNo);
      attempts.push({
        source: "nims_rest_api",
        ok: Boolean(rest.ok),
        code: rest.ok ? "" : (rest.code || "NIMS_REST_UNAVAILABLE"),
        reason: rest.ok ? "" : (rest.reason || "The report-list REST fallback did not return usable reports."),
        durationMs: Date.now() - restStarted,
        diagnostics: rest.diagnostics || {}
      });
      if (!rest.ok && rest.code === "NIMS_IDENTITY_MISMATCH") {
        const mismatch = new Error("NIMS identity verification failed: the report-list API returned a different CR number. Results were not retrieved.");
        mismatch.code = rest.code;
        throw mismatch;
      }
      if (rest.ok) {
        bundle = rest.bundle;
        source = "nims_rest_api";
      } else {
        await pushDashboardEvent("KBP_NIMS_SOURCE_FALLBACK", {
          ...context,
          from: "nims_api",
          to: "authenticated_browser_fallback",
          reason: [bulk.reason, rest.reason].filter(Boolean).join(" | ") || "NIMS API paths unavailable.",
          diagnostics: {
            structuredBulk: bulk.diagnostics || { code: bulk.code || "" },
            reportList: rest.diagnostics || { code: rest.code || "" }
          }
        });
        await stage("browser_fallback", "Using authenticated CR-wise browser retrieval.");
        const browserStarted = Date.now();
        bundle = await fetchCrForDashboardLegacy(crNo);
        attempts.push({
          source: "authenticated_browser_fallback",
          ok: true,
          code: "",
          durationMs: Date.now() - browserStarted,
          diagnostics: {}
        });
        source = "authenticated_browser_fallback";
      }
    }

    const completedAt = new Date().toISOString();
    bundle.source = source;
    bundle.retrievedAt = bundle.retrievedAt || completedAt;
    bundle.retrieval = {
      strategy: source,
      completedAt,
      durationMs: Date.now() - startedAt,
      attempts: attempts.map(item => ({
        source: item.source,
        ok: item.ok,
        code: item.code,
        reason: item.reason || "",
        durationMs: item.durationMs,
        diagnostics: item.diagnostics
      }))
    };
    bundle.coverage = {
      ...(bundle.coverage || {}),
      resultCount: Array.isArray(bundle.results) ? bundle.results.length : 0,
      reportCount: Array.isArray(bundle.reports) ? bundle.reports.length : 0,
      completenessScope: source === "nims_bulk_api"
        ? "structured_values_plus_verified_report_inventory_when_available"
        : "source_dependent"
    };

    await pushDashboardEvent("KBP_NIMS_BULK_RESULTS", {
      ...context,
      payload: bundle,
      diagnostics: bundle.retrieval
    });
    return {
      ok: true,
      requestId,
      source,
      resultCount: bundle.results.length,
      reportCount: bundle.reports.length,
      durationMs: Date.now() - startedAt
    };
  } catch (error) {
    const message = error && error.message ? error.message : "NIMS retrieval failed.";
    if (/session.*not authenticated|authentication required|sign in again|session expired|please login again/i.test(message)) {
      await openDashboardLogin(sender);
      await pushDashboardEvent("KBP_NIMS_AUTH_REQUIRED", {
        ...context,
        state: "signing_in",
        reason: "session_expired",
        preferredSource: "nims_bulk_api"
      });
      return { ok: true, pendingAuth: true, requestId };
    }
    await pushDashboardEvent("KBP_NIMS_FETCH_ERROR", {
      ...context,
      error: message,
      diagnostics: { durationMs: Date.now() - startedAt, attempts }
    });
    return { ok: false, requestId, error: message };
  }
}
