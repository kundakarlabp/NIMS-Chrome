(function () {
  "use strict";
  if (window.__KBP_NIMS_DASHBOARD_BRIDGE_INSTALLED__) return;
  window.__KBP_NIMS_DASHBOARD_BRIDGE_INSTALLED__ = true;
  const BRIDGE_VERSION = chrome.runtime.getManifest().version;

  function bridgePayload(payload) {
    return { ...(payload || {}), version: BRIDGE_VERSION };
  }

  function post(type, payload) {
    window.postMessage({ type, ...bridgePayload(payload) }, window.location.origin);
  }

  function transient(error) {
    return /message channel closed|port closed|receiving end does not exist/i.test(String(error && error.message || ""));
  }

  async function send(type, payload, retry) {
    const attempts = retry ? 3 : 1;
    let lastError = null;
    for (let attempt = 0; attempt < attempts; attempt += 1) {
      try {
        return await chrome.runtime.sendMessage({ type, ...(payload || {}) });
      } catch (error) {
        lastError = error;
        if (!transient(error) || attempt === attempts - 1) break;
        await new Promise(resolve => setTimeout(resolve, 120 * (attempt + 1)));
      }
    }
    return {
      ok: false,
      transient: transient(lastError),
      error: transient(lastError)
        ? "NIMS connector communication restarted. Retry the request."
        : String(lastError && lastError.message || "NIMS browser bridge unavailable.")
    };
  }

  let chatgptPollTimer = null;
  let chatgptPollInFlight = false;
  let chatgptPendingJob = null;

  function scheduleChatGptPoll(delayMs = 3000) {
    if (chatgptPollTimer) clearTimeout(chatgptPollTimer);
    chatgptPollTimer = setTimeout(pollChatGptQueue, delayMs);
  }

  function chatgptJobContext(job) {
    return {
      job_id: String(job && job.job_id || ""),
      request_id: String(job && job.request_id || ""),
      cr_no: String(job && job.cr_no || "")
    };
  }

  async function markChatGptAwaitingAuth(job) {
    if (!job) return;
    job.awaitingAuth = true;
    await send("NIMS_CHATGPT_AWAITING_AUTH", {
      body: chatgptJobContext(job)
    }, true);
  }

  async function failChatGptJob(job, error) {
    if (!job) return;
    await send("NIMS_CHATGPT_FAIL", {
      body: { ...chatgptJobContext(job), error: String(error || "NIMS retrieval failed").slice(0, 500) }
    }, true);
    if (chatgptPendingJob && chatgptPendingJob.job_id === job.job_id) chatgptPendingJob = null;
  }

  async function runChatGptReportJob(job) {
    const session = await send("NIMS_DASHBOARD_STATUS", {}, true);
    if (!session || !session.loggedIn) {
      await send("NIMS_DASHBOARD_LOGIN", {}, true);
      await markChatGptAwaitingAuth(job);
      return;
    }
    const report = job.report || {};
    if (!report.id || !report.url) {
      await failChatGptJob(job, "No verified original NIMS PDF link is available for this report.");
      return;
    }
    const fetched = await send("NIMS_FETCH_REPORT", {
      row: {
        id: report.id,
        source_url: report.url,
        href: report.url,
        report_name: report.title || "NIMS source report",
        date_sent: report.date || ""
      }
    }, true);
    if (!fetched || fetched.ok === false || !fetched.base64) {
      const error = String(fetched && fetched.error || "");
      if (/session.*expired|authentication required|sign in again|please login again|session timeout/i.test(error)) {
        await send("NIMS_DASHBOARD_LOGIN", {}, true);
        await markChatGptAwaitingAuth(job);
        return;
      }
      await failChatGptJob(job, error || "The original NIMS report could not be fetched.");
      return;
    }
    const completed = await send("NIMS_CHATGPT_REPORT_COMPLETE", {
      body: {
        ...chatgptJobContext(job),
        report_id: report.id,
        final_url: fetched.finalUrl || "",
        pdf_base64: fetched.base64,
        content_type: fetched.contentType || "application/pdf"
      }
    }, true);
    if (!completed || completed.ok === false || !completed.data || completed.data.ok === false) {
      await failChatGptJob(job, completed && completed.error || "The local PDF identity check failed.");
      return;
    }
    if (chatgptPendingJob && chatgptPendingJob.job_id === job.job_id) {
      chatgptPendingJob = null;
      scheduleChatGptPoll(1000);
    }
  }

  async function runChatGptJob(job) {
    if (!job || chatgptPendingJob) return;
    chatgptPendingJob = job;
    if (job.kind === "report") {
      await runChatGptReportJob(job);
      return;
    }
    const response = await send("NIMS_DASHBOARD_FETCH_CR", {
      crNo: job.cr_no,
      requestId: job.request_id
    }, true);
    if (response && response.pendingAuth) {
      await markChatGptAwaitingAuth(job);
      return;
    }
    if (!response || response.ok === false) {
      await failChatGptJob(job, response && response.error || "NIMS retrieval failed.");
    }
    // Results are completed only by the matching, identity-verified bundle event.
  }

  async function resumeChatGptJob() {
    const job = chatgptPendingJob;
    if (!job || !job.awaitingAuth) return;
    job.awaitingAuth = false;
    if (job.kind === "report") {
      await runChatGptReportJob(job);
      return;
    }
    const response = await send("NIMS_DASHBOARD_FETCH_CR", {
      crNo: job.cr_no,
      requestId: job.request_id
    }, true);
    if (response && response.pendingAuth) {
      await markChatGptAwaitingAuth(job);
      return;
    }
    if (!response || response.ok === false) {
      await failChatGptJob(job, response && response.error || "NIMS retrieval failed after login.");
    }
  }

  async function pollChatGptQueue() {
    if (chatgptPollInFlight) return;
    if (chatgptPendingJob) {
      send("NIMS_CHATGPT_HEARTBEAT", {
        body: chatgptJobContext(chatgptPendingJob)
      }, false).catch(() => {});
      scheduleChatGptPoll(5000);
      return;
    }
    chatgptPollInFlight = true;
    let delayMs = 4000;
    try {
      const response = await send("NIMS_CHATGPT_NEXT", {}, false);
      const job = response && response.ok && response.data && response.data.ok
        ? response.data.job
        : null;
      if (job) {
        delayMs = 1500;
        await runChatGptJob(job);
      } else if (response && response.ok) {
        delayMs = 3000;
      } else {
        delayMs = 10000;
      }
    } catch {
      delayMs = 10000;
    } finally {
      chatgptPollInFlight = false;
      scheduleChatGptPoll(delayMs);
    }
  }

  async function emitStatus() {
    const response = await send("NIMS_DASHBOARD_STATUS", {}, true);
    post("KBP_NIMS_STATUS", response || { ok: false, loggedIn: false });
    await send("NIMS_CHATGPT_SESSION", {
      body: {
        logged_in: Boolean(response && response.loggedIn),
        state: String(response && response.state || "unknown")
      }
    }, false);
    scheduleChatGptPoll(1500);
  }

  window.addEventListener("message", async (event) => {
    if (event.source !== window || event.origin !== window.location.origin || !event.data) return;
    if (event.data.type === "KBP_NIMS_PING") {
      post("KBP_NIMS_PONG", { ready: true });
      return;
    }
    if (event.data.type === "KBP_NIMS_STATUS_REQUEST") {
      await emitStatus();
      return;
    }
    if (event.data.type === "KBP_NIMS_LOGIN_REQUEST") {
      const response = await send("NIMS_DASHBOARD_LOGIN");
      post("KBP_NIMS_LOGIN_RESPONSE", response || { ok: false });
      return;
    }
    if (event.data.type === "KBP_NIMS_HELPER_STATUS_REQUEST") {
      const settings = await send("NIMS_GET_HELPER_SETTINGS");
      const health = settings && settings.ok ? await send("NIMS_HELPER_HEALTH") : { ok: false, error: "Helper settings unavailable." };
      post("KBP_NIMS_HELPER_STATUS", {
        ok: Boolean(settings && settings.ok),
        settings: settings && settings.settings ? settings.settings : null,
        health: health ? { ok: Boolean(health.ok), error: health.error || "" } : { ok: false, error: "Helper health unavailable." }
      });
      return;
    }
    if (event.data.type === "KBP_NIMS_HELPER_SAVE_REQUEST") {
      const response = await send("NIMS_SAVE_HELPER_SETTINGS", {
        settings: {
          mode: "remote",
          url: String(event.data.url || ""),
          apiKey: String(event.data.apiKey || "")
        }
      });
      const health = response && response.ok ? await send("NIMS_HELPER_HEALTH") : { ok: false, error: response && response.error ? response.error : "Helper settings were not saved." };
      post("KBP_NIMS_HELPER_SAVE_RESPONSE", {
        ok: Boolean(response && response.ok),
        settings: response && response.settings ? response.settings : null,
        health: health ? { ok: Boolean(health.ok), error: health.error || "" } : { ok: false, error: "Helper health unavailable." },
        error: response && response.error ? response.error : ""
      });
      return;
    }
    if (event.data.type === "KBP_NIMS_FETCH_REQUEST") {
      const crNo = String(event.data.crNo || "");
      const requestId = String(event.data.requestId || "").slice(0, 128);
      const response = await send("NIMS_DASHBOARD_FETCH_CR", { crNo, requestId }, true);
      if (response && response.ok === false) {
        post("KBP_NIMS_FETCH_ERROR", {
          error: response.error || "NIMS retrieval failed.",
          requestId,
          crNo
        });
      }
    }
  });

  chrome.runtime.onMessage.addListener((message) => {
    if (!message || message.type !== "NIMS_DASHBOARD_EVENT") return false;
    const payload = message.payload || {};
    post(message.eventType, payload);

    if (message.eventType === "KBP_NIMS_STATUS") {
      send("NIMS_CHATGPT_SESSION", {
        body: {
          logged_in: Boolean(payload.loggedIn),
          state: String(payload.state || (payload.loggedIn ? "logged_in" : "logged_out"))
        }
      }, false).catch(() => {});
      if (payload.loggedIn && chatgptPendingJob && chatgptPendingJob.awaitingAuth) {
        resumeChatGptJob().catch(() => {});
      }
      return false;
    }

    if (message.eventType === "KBP_NIMS_AUTH_REQUIRED") {
      if (chatgptPendingJob && payload.requestId === chatgptPendingJob.request_id) {
        markChatGptAwaitingAuth(chatgptPendingJob).catch(() => {});
      }
      return false;
    }

    if (message.eventType === "KBP_NIMS_BULK_RESULTS") {
      const job = chatgptPendingJob;
      if (job && payload.requestId === job.request_id && payload.crNo === job.cr_no) {
        const resultBundle = payload.payload;
        if (!resultBundle || !resultBundle.patient ||
            String(resultBundle.patient.crNo || "") !== job.cr_no ||
            resultBundle.patient.provenance?.identityVerified !== true) {
          failChatGptJob(job, "NIMS returned a result bundle without matching verified patient identity.").catch(() => {});
          return false;
        }
        send("NIMS_CHATGPT_COMPLETE", {
          body: { ...chatgptJobContext(job), payload: resultBundle }
        }, true).then(response => {
          if (!response || response.ok === false || !response.data || response.data.ok === false) {
            failChatGptJob(job, response && response.error || "Local NIMS helper rejected the verified result bundle.").catch(() => {});
            return;
          }
          if (chatgptPendingJob && chatgptPendingJob.job_id === job.job_id) {
            chatgptPendingJob = null;
            scheduleChatGptPoll(1000);
          }
        }).catch(error => failChatGptJob(job, error && error.message || "Unable to deliver NIMS results locally."));
      }
      return false;
    }

    if (message.eventType === "KBP_NIMS_FETCH_ERROR") {
      const job = chatgptPendingJob;
      if (job && payload.requestId === job.request_id && payload.crNo === job.cr_no) {
        failChatGptJob(job, payload.error || "NIMS retrieval failed.").catch(() => {});
      }
      return false;
    }
    return false;
  });

  try { document.documentElement.setAttribute("data-nims-connector-ready", "1"); } catch {}
  post("KBP_NIMS_BRIDGE_READY", { ready: true });
  emitStatus();
})();