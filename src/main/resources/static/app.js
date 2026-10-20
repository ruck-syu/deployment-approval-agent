// Shared helpers for both pages. All server data is rendered with textContent (never innerHTML), so
// a commit message or comment containing markup cannot inject script.
"use strict";

const SETTLED = new Set(["AWAITING_APPROVAL", "REJECTED", "DONE", "FAILED"]);

/** Builds an element: h("td", {class: "x"}, "text", childNode). Strings become text nodes. */
function h(tag, attrs, ...children) {
  const el = document.createElement(tag);
  for (const [key, value] of Object.entries(attrs || {})) {
    if (value === null || value === undefined || value === false) continue;
    if (key.startsWith("on")) el.addEventListener(key.slice(2), value);
    else el.setAttribute(key, value === true ? "" : value);
  }
  for (const child of children.flat()) {
    if (child === null || child === undefined || child === false) continue;
    el.append(child instanceof Node ? child : document.createTextNode(String(child)));
  }
  return el;
}

function clear(el, ...children) {
  el.replaceChildren(...children.flat().filter((c) => c !== null && c !== undefined && c !== false));
}

const BADGE = {
  DONE: "ok", APPROVED: "ok", AUTO_APPROVE: "ok", LOW: "ok",
  AWAITING_APPROVAL: "warn", NEEDS_HUMAN: "warn", MEDIUM: "warn", ESCALATED: "warn", PENDING: "warn",
  REJECTED: "bad", FAILED: "bad", REJECT: "bad", HIGH: "bad",
  RECEIVED: "info", GATHERING_CONTEXT: "info", ASSESSING: "info", DEPLOYING: "info", INFO_REQUESTED: "info",
};

function badge(value) {
  if (!value) return h("span", { class: "muted" }, "-");
  return h("span", { class: "badge " + (BADGE[value] || "") }, value.replaceAll("_", " ").toLowerCase());
}

function fmtTime(iso) {
  if (!iso) return "-";
  return new Date(iso).toLocaleString(undefined, { dateStyle: "medium", timeStyle: "short" });
}

function pct(x) {
  return x === null || x === undefined ? "-" : Math.round(x * 100) + "%";
}

// ---- Cold-start aware fetch -------------------------------------------------------------------------------
// Render's free tier sleeps after 15 idle minutes and Neon suspends the database, so the first request can take
// 30-60 s or fail with a gateway error. GETs are retried with backoff behind a friendly banner; writes are not
// retried automatically, because a retry could create a second deployment.

const WAKE_TOTAL_MS = 120_000;
const SLOW_MS = 3_000;
const REQUEST_TIMEOUT_MS = 20_000;

function wakeBanner(show, text) {
  const el = document.getElementById("wake-banner");
  if (!el) return;
  if (text) el.textContent = text;
  el.classList.toggle("show", show);
}

class ApiError extends Error {
  constructor(status, problem) {
    super(problemMessage(status, problem));
    this.status = status;
    this.problem = problem;
  }
}

function problemMessage(status, problem) {
  if (!problem) return "Request failed (" + status + ")";
  const fieldErrors = (problem.errors || []).map((e) => e.field + ": " + e.message);
  return [problem.detail || problem.title || "Request failed (" + status + ")", ...fieldErrors].join(" - ");
}

const isWaking = (status) => status === 502 || status === 503 || status === 504;

async function fetchOnce(path, options) {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), REQUEST_TIMEOUT_MS);
  try {
    return await fetch(window.API_BASE + path, { ...options, signal: controller.signal });
  } finally {
    clearTimeout(timer);
  }
}

async function api(path, options = {}) {
  const method = (options.method || "GET").toUpperCase();
  const started = Date.now();
  const slowTimer = setTimeout(() => wakeBanner(true, "Server is waking up (free-tier cold start, up to a minute)..."), SLOW_MS);
  let delay = 2_000;
  try {
    for (;;) {
      let response;
      try {
        response = await fetchOnce(path, options);
      } catch (networkError) {
        response = null;
      }
      if (response && !isWaking(response.status)) {
        wakeBanner(false);
        const body = response.status === 204 ? null : await response.json().catch(() => null);
        if (!response.ok) throw new ApiError(response.status, body);
        return body;
      }
      if (method !== "GET" || Date.now() - started > WAKE_TOTAL_MS) {
        wakeBanner(true, "The server did not respond. It may still be starting; please try again in a moment.");
        throw new ApiError(response ? response.status : 0, null);
      }
      wakeBanner(true, "Server is waking up (free-tier cold start, up to a minute). Retrying...");
      await new Promise((resolve) => setTimeout(resolve, delay));
      delay = Math.min(delay * 2, 10_000);
    }
  } finally {
    clearTimeout(slowTimer);
  }
}

function postJson(path, body) {
  return api(path, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
}

/** Re-runs load() every few seconds, faster while something is still being processed. */
function autoRefresh(load) {
  let timer = null;
  const tick = async () => {
    let busy = false;
    try {
      busy = await load();
    } catch (e) {
      console.warn(e);
    }
    timer = setTimeout(tick, busy ? 2_000 : 15_000);
  };
  tick();
  return () => clearTimeout(timer);
}
