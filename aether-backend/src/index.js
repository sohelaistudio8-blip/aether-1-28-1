/**
 * AETHER Backend (Cloudflare Worker) - Gemini Live WebSocket relay + token broker.
 *
 * Purpose: the real Gemini API key stays on the server. The Android app holds only the
 * backend's own token (AETHER_BACKEND_TOKEN) and opens a WebSocket to this Worker. The Worker
 * connects to Google's BidiGenerateContent WebSocket with the real key (server side only) and
 * relays text and binary frames in both directions, unchanged.
 *
 * Why a relay: with this Google account/key, an ephemeral token alone was rejected on the Live
 * WebSocket (CLOSED 1008 "Permission denied on the service"). A real connection worked only when
 * the real API key was also present. The relay keeps that key on the server.
 *
 * Secrets (wrangler secret put, never in code or git):
 * - GEMINI_API_KEY        real Gemini API key (server side only)
 * - AETHER_BACKEND_TOKEN  random long token that the AETHER app sends as Bearer
 *
 * Nothing here ever logs or returns a secret. Error replies carry short codes only.
 */

const VERSION = "1.1.0";
const SERVICE = "aether-backend";
const UPSTREAM_PATH = "/v1beta/auth_tokens";
const WS_PATH = "/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent";
const LIVE_WS_PATH = "/v1/live/ws";
const RELAY_DEFAULT_MODEL = "gemini-live-1";
const DEFAULT_API_BASE = "https://generativelanguage.googleapis.com";
const DEFAULT_WS_BASE = "wss://generativelanguage.googleapis.com";
const DEFAULT_MODELS = [
  "gemini-live-1",
  "gemini-4-live"
];
const DEFAULT_TOKEN_TTL_SEC = 1800; // 30 minutes (API default)
const DEFAULT_SESSION_TTL_SEC = 60; // 1 minute to start a new session (API default)
const MAX_TTL_SEC = 20 * 3600; // API limit: less than 20 hours in the future
const MAX_BODY_BYTES = 16 * 1024;

export function jsonResponse(data, status = 200, extraHeaders = {}) {
  return new Response(JSON.stringify(data), {
    status,
    headers: {
      "content-type": "application/json; charset=utf-8",
      "cache-control": "no-store",
      ...extraHeaders
    }
  });
}

/** Constant-time string compare, so a wrong token cannot be guessed by timing. */
export function safeEqual(a, b) {
  const enc = new TextEncoder();
  const x = enc.encode(String(a));
  const y = enc.encode(String(b));
  if (x.length !== y.length || x.length === 0) return false;
  let diff = 0;
  for (let i = 0; i < x.length; i++) diff |= x[i] ^ y[i];
  return diff === 0;
}

/** Returns "ok", "config_missing" (no AETHER_BACKEND_TOKEN set) or "unauthorized". */
export function checkAuth(request, env) {
  const expected = String(env.AETHER_BACKEND_TOKEN || "").trim();
  if (!expected) return "config_missing";
  const header = String(request.headers.get("Authorization") || "").trim();
  const m = /^Bearer\s+(.+)$/i.exec(header);
  if (!m) return "unauthorized";
  return safeEqual(m[1].trim(), expected) ? "ok" : "unauthorized";
}

/** WebSocket relay uses the same Authorization header as the HTTP API. Long-lived query-string tokens are rejected to avoid URL/log/referrer leakage. */

export function normalizeModel(raw) {
  let m = String(raw || "").trim();
  if (m.startsWith("models/")) m = m.slice(7);
  return m;
}

export function allowedModels(env) {
  const raw = String(env.ALLOWED_MODELS || "").trim();
  if (!raw) return [...DEFAULT_MODELS];
  const list = raw.split(",").map((s) => normalizeModel(s)).filter(Boolean);
  return list; // ALLOWED_MODELS set but empty fails closed (no default re-enable)
}

function intVar(value, fallback, min, max) {
  const n = Number.parseInt(String(value ?? ""), 10);
  const v = Number.isFinite(n) ? n : fallback;
  return Math.min(max, Math.max(min, v));
}

/** Remove any key-looking value from an upstream message before returning it. */
function redact(text, env) {
  let s = String(text || "").replace(/\s+/g, " ").trim();
  s = s.replace(/([?&](?:key|access_token)=)[^&\s"']+/gi, "$1[redacted]");
  const key = String(env.GEMINI_API_KEY || "").trim();
  if (key && key.length >= 6) s = s.split(key).join("[redacted]");
  return s.slice(0, 300);
}

function upstreamMessage(bodyText) {
  try {
    const o = JSON.parse(bodyText);
    return String(o?.error?.message || "");
  } catch (_) {
    return "";
  }
}

/** Read an HTTP body without buffering more than the route's strict byte limit. */
async function readBodyLimited(request, maxBytes) {
  const declared = Number(request.headers.get("Content-Length"));
  if (Number.isFinite(declared) && declared > maxBytes) return { tooLarge: true, text: "" };
  if (!request.body) return { tooLarge: false, text: "" };
  const reader = request.body.getReader();
  const chunks = [];
  let total = 0;
  try {
    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      total += value.byteLength;
      if (total > maxBytes) {
        try { await reader.cancel(); } catch (_) {}
        return { tooLarge: true, text: "" };
      }
      chunks.push(value);
    }
  } finally {
    try { reader.releaseLock(); } catch (_) {}
  }
  const bytes = new Uint8Array(total);
  let offset = 0;
  for (const chunk of chunks) {
    bytes.set(chunk, offset);
    offset += chunk.byteLength;
  }
  try {
    return { tooLarge: false, text: new TextDecoder("utf-8", { fatal: true }).decode(bytes) };
  } catch (_) {
    return { tooLarge: false, text: null };
  }
}

async function handleLiveToken(request, env, deps) {
  const auth = checkAuth(request, env);
  if (auth === "config_missing") {
    return jsonResponse({ error: "backend_token_missing" }, 503);
  }
  if (auth !== "ok") return jsonResponse({ error: "unauthorized" }, 401);

  const apiKey = String(env.GEMINI_API_KEY || "").trim();
  if (!apiKey) return jsonResponse({ error: "gemini_key_missing" }, 503);

  // Body is optional: {"model": "gemini-live-1"}
  let requestedModel = "";
  const body = await readBodyLimited(request, MAX_BODY_BYTES);
  if (body.tooLarge) return jsonResponse({ error: "body_too_large" }, 413);
  if (body.text == null) return jsonResponse({ error: "bad_request" }, 400);
  if (body.text.trim().length > 0) {
    let parsed;
    try {
      parsed = JSON.parse(body.text);
    } catch (_) {
      return jsonResponse({ error: "bad_request" }, 400);
    }
    if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
      return jsonResponse({ error: "bad_request" }, 400);
    }
    if (Object.keys(parsed).some((key) => key !== "model")) {
      return jsonResponse({ error: "bad_request" }, 400);
    }
    if (Object.hasOwn(parsed, "model")) {
      if (typeof parsed.model !== "string" || parsed.model.length > 200) {
        return jsonResponse({ error: "bad_request" }, 400);
      }
      requestedModel = normalizeModel(parsed.model);
    }
  }

  const models = allowedModels(env);
  const model = requestedModel || models[0];
  if (!models.includes(model)) {
    return jsonResponse({ error: "model_not_allowed", allowedModels: models }, 400);
  }

  const nowMs = deps.now();
  const ttlSec = intVar(env.GEMINI_TOKEN_TTL_SECONDS, DEFAULT_TOKEN_TTL_SEC, 30, MAX_TTL_SEC);
  const sessionTtlSec = intVar(
    env.GEMINI_SESSION_START_TTL_SECONDS,
    DEFAULT_SESSION_TTL_SEC,
    5,
    ttlSec
  );
  const expiresAt = new Date(nowMs + ttlSec * 1000).toISOString();
  const newSessionExpiresAt = new Date(nowMs + sessionTtlSec * 1000).toISOString();

  // Bind each short-lived token to the server-approved Bidi model and AUDIO modality.
  // This enforces the allowlist at Google's auth-token boundary too, not only in the relay.
  const upstreamBody = JSON.stringify({
    uses: 1,
    expireTime: expiresAt,
    newSessionExpireTime: newSessionExpiresAt,
    bidiGenerateContentSetup: {
      model: `models/${model}`,
      generationConfig: { responseModalities: ["AUDIO"] },
      // Opt-in client session resumption needs explicit permission in the token constraints.
      // The app only sends sessionResumption in setup when the user enables that privacy option.
      sessionResumption: {}
    }
  });

  const apiBase = String(env.GEMINI_API_BASE || DEFAULT_API_BASE).replace(/\/+$/, "");
  const wsBase = String(env.GEMINI_WS_BASE || DEFAULT_WS_BASE).replace(/\/+$/, "");

  let res;
  try {
    res = await deps.fetch(apiBase + UPSTREAM_PATH, {
      method: "POST",
      headers: {
        "content-type": "application/json",
        "x-goog-api-key": apiKey
      },
      body: upstreamBody
    });
  } catch (_) {
    return jsonResponse({ error: "gemini_unreachable" }, 502);
  }

  const text = await res.text();
  if (!res.ok) {
    const status = res.status;
    const message = redact(upstreamMessage(text), env);
    if (status === 429) {
      return jsonResponse({ error: "gemini_rate_limited", upstreamStatus: status, message }, 429);
    }
    if (status === 401 || status === 403) {
      return jsonResponse({ error: "gemini_key_rejected", upstreamStatus: status, message }, 502);
    }
    if (status === 400) {
      return jsonResponse({ error: "gemini_bad_request", upstreamStatus: status, message }, 400);
    }
    return jsonResponse({ error: "gemini_upstream_error", upstreamStatus: status, message }, 502);
  }

  let token = "";
  try {
    const reply = JSON.parse(text);
    token = String(reply?.name || "").trim();
  } catch (_) {
    token = "";
  }
  if (!token) return jsonResponse({ error: "gemini_bad_reply" }, 502);

  return jsonResponse({
    token,
    model,
    uses: 1,
    expiresAt,
    newSessionExpiresAt,
    authParam: "access_token",
    wsUrl: `${wsBase}${WS_PATH}?access_token=${encodeURIComponent(token)}`
  });
}

/** Upstream Gemini Live WebSocket URL. Contains the real key, server side only: never return it. */
export function buildUpstreamWsUrl(env, apiKey) {
  const wsBase = String(env.GEMINI_WS_BASE || DEFAULT_WS_BASE).replace(/\/+$/, "");
  return `${wsBase}${WS_PATH}?key=${encodeURIComponent(apiKey)}`;
}

/**
 * URL used for the Workers `fetch(..., { headers: { Upgrade: "websocket" } })` call.
 * Workers fetch takes an http(s) URL plus the Upgrade header; wss:// makes fetch throw.
 */
export function buildUpstreamRelayUrl(env, apiKey) {
  const base = String(env.GEMINI_WS_BASE || DEFAULT_WS_BASE)
    .replace(/\/+$/, "")
    .replace(/^wss:/i, "https:")
    .replace(/^ws:/i, "http:");
  return `${base}${WS_PATH}?key=${encodeURIComponent(apiKey)}`;
}

const RESERVED_CLOSE_CODES = new Set([1004, 1005, 1006, 1012, 1013, 1014, 1015]);

/** Close codes 1006 etc. cannot be sent in a close frame; map them to 1011. */
export function safeCloseCode(code) {
  const c = Number(code);
  if (!Number.isFinite(c) || c < 1000 || c >= 5000 || RESERVED_CLOSE_CODES.has(c)) return 1011;
  if (c === 1016 || c === 1100 || c === 2000) return 1011;
  return c;
}

function safeClose(ws, code, reason) {
  try {
    if (!ws) return;
    // Close reasons are returned to the peer. Never echo API keys or bearer/token material.
    const sanitized = String(reason || "").slice(0, 512)
      .replace(/AIza[0-9A-Za-z_-]{20,}/g, "[redacted]")
      .replace(/Bearer\s+[^\s,;]+/gi, "Bearer [redacted]")
      .replace(/auth_tokens\/[^\s?]+/gi, "auth_tokens/[redacted]");
    // RFC 6455 limits the UTF-8 close reason to 123 bytes, not 123 JS characters.
    // Slice first: never let an untrusted upstream reason cause an unbounded O(n²) scan.
    let safeReason = "";
    const encoder = new TextEncoder();
    for (const char of sanitized.slice(0, 123)) {
      if (encoder.encode(safeReason + char).length > 123) break;
      safeReason += char;
    }
    ws.close(safeCloseCode(code), safeReason);
  } catch (_) {}
}

/**
 * Relay logic between the client socket and the upstream Gemini socket.
 * - Text and binary frames pass through unchanged.
 * - The first client text frame, when [opts.model] is set, has its setup.model replaced with
 *   "models/<model>", so the Worker decides the model (validated against ALLOWED_MODELS).
 * - Close/error on either side closes the other side with the same code (or 1011 if reserved).
 */
export function wireRelay(clientWs, upstreamWs, opts = {}) {
  const model = opts.model ? normalizeModel(opts.model) : "";
  let clientClosed = false;
  let upstreamClosed = false;
  let firstClientText = true;

  function rewriteSetup(data) {
    if (typeof data !== "string") return null;
    let obj;
    try { obj = JSON.parse(data); } catch (_) { return null; }
    if (!obj || typeof obj !== "object" || Array.isArray(obj) ||
        !obj.setup || typeof obj.setup !== "object" || Array.isArray(obj.setup)) return null;
    // The server-selected allowlisted model always wins over the client-supplied model.
    if (model) obj.setup.model = "models/" + model;
    return JSON.stringify(obj);
  }

  function onClientMessage(ev) {
    if (clientClosed || upstreamClosed) return;
    let data = ev?.data;
    // No frame of any kind may reach Gemini before the initial JSON setup is validated.
    // This prevents pre-setup binary traffic and guarantees that the first text frame
    // cannot bypass model enforcement.
    if (firstClientText) {
      const rewritten = rewriteSetup(data);
      if (rewritten == null) {
        clientClosed = true;
        upstreamClosed = true;
        safeClose(upstreamWs, 1008, "initial setup frame required");
        safeClose(clientWs, 1008, "initial setup frame required");
        return;
      }
      firstClientText = false;
      data = rewritten;
    } else if (typeof data === "string") {
      // Later setup frames are rewritten too: the allowlist model always wins.
      const again = rewriteSetup(data);
      if (again != null) data = again;
    }
    try {
      upstreamWs.send(data);
    } catch (_) {
      clientClosed = true;
      upstreamClosed = true;
      safeClose(upstreamWs, 1011, "upstream send failed");
      safeClose(clientWs, 1011, "upstream send failed");
    }
  }

  function onUpstreamMessage(ev) {
    if (clientClosed || upstreamClosed) return;
    try {
      clientWs.send(ev?.data);
    } catch (_) {
      clientClosed = true;
      upstreamClosed = true;
      safeClose(clientWs, 1011, "client send failed");
      safeClose(upstreamWs, 1011, "client send failed");
    }
  }

  function onClientClose(ev) {
    if (clientClosed) return;
    clientClosed = true;
    if (!upstreamClosed) {
      upstreamClosed = true;
      safeClose(upstreamWs, ev?.code, ev?.reason);
    }
  }

  function onUpstreamClose(ev) {
    if (upstreamClosed) return;
    upstreamClosed = true;
    if (!clientClosed) {
      clientClosed = true;
      safeClose(clientWs, ev?.code, ev?.reason);
    }
  }

  function onClientError() {
    if (clientClosed) return;
    clientClosed = true;
    if (!upstreamClosed) {
      upstreamClosed = true;
      safeClose(upstreamWs, 1011, "client error");
    }
  }

  function onUpstreamError() {
    if (upstreamClosed) return;
    upstreamClosed = true;
    if (!clientClosed) {
      clientClosed = true;
      safeClose(clientWs, 1011, "upstream error");
    }
  }

  clientWs.addEventListener("message", onClientMessage);
  upstreamWs.addEventListener("message", onUpstreamMessage);
  clientWs.addEventListener("close", onClientClose);
  upstreamWs.addEventListener("close", onUpstreamClose);
  clientWs.addEventListener("error", onClientError);
  upstreamWs.addEventListener("error", onUpstreamError);

  return { onClientMessage, onUpstreamMessage, onClientClose, onUpstreamClose };
}

async function handleLiveRelay(request, env, url, deps) {
  if (request.method.toUpperCase() !== "GET") return jsonResponse({ error: "method_not_allowed" }, 405);
  const upgrade = String(request.headers.get("Upgrade") || "").toLowerCase();
  if (upgrade !== "websocket") return jsonResponse({ error: "upgrade_required" }, 426);

  const auth = checkAuth(request, env);
  if (auth === "config_missing") return jsonResponse({ error: "backend_token_missing" }, 503);
  if (auth !== "ok") return jsonResponse({ error: "unauthorized" }, 401);

  const apiKey = String(env.GEMINI_API_KEY || "").trim();
  if (!apiKey) return jsonResponse({ error: "gemini_key_missing" }, 503);

  const models = allowedModels(env);
  const requested = normalizeModel(url.searchParams.get("model") || "");
  const model = requested || (models.includes(RELAY_DEFAULT_MODEL) ? RELAY_DEFAULT_MODEL : models[0]);
  if (!model || !models.includes(model)) {
    return jsonResponse({ error: "model_not_allowed", allowedModels: models }, 400);
  }

  let upstreamResp;
  try {
    upstreamResp = await deps.fetch(buildUpstreamRelayUrl(env, apiKey), {
      headers: { Upgrade: "websocket" }
    });
  } catch (_) {
    return jsonResponse({ error: "gemini_unreachable" }, 502);
  }

  const upstream = upstreamResp?.webSocket;
  if (!upstream || upstreamResp.status !== 101) {
    try {
      if (upstream && typeof upstream.close === "function") upstream.close(1011, "upstream rejected");
    } catch (_) {}
    const status = Number(upstreamResp?.status) || 502;
    if (status === 429) {
      return jsonResponse({ error: "gemini_rate_limited", upstreamStatus: status }, 429);
    }
    if (status === 401 || status === 403) {
      return jsonResponse({ error: "gemini_key_rejected", upstreamStatus: status }, 502);
    }
    return jsonResponse({ error: "gemini_upstream_error", upstreamStatus: status }, 502);
  }

  const pair = deps.webSocketPair();
  const client = pair[0];
  const server = pair[1];
  server.accept();
  upstream.accept();
  wireRelay(server, upstream, { model });

  return deps.wsResponse(client);
}

function handleStatus(request, env) {
  const auth = checkAuth(request, env);
  if (auth === "config_missing") {
    return jsonResponse({ error: "backend_token_missing" }, 503);
  }
  if (auth !== "ok") return jsonResponse({ error: "unauthorized" }, 401);
  return jsonResponse({
    status: "ok",
    service: SERVICE,
    version: VERSION,
    geminiKeyConfigured: Boolean(String(env.GEMINI_API_KEY || "").trim()),
    backendTokenConfigured: true,
    allowedModels: allowedModels(env),
    relayPath: LIVE_WS_PATH,
    relayDefaultModel: (() => { const m = allowedModels(env); return m.includes(RELAY_DEFAULT_MODEL) ? RELAY_DEFAULT_MODEL : (m[0] || null); })(),
    tokenTtlSeconds: intVar(env.GEMINI_TOKEN_TTL_SECONDS, DEFAULT_TOKEN_TTL_SEC, 30, MAX_TTL_SEC),
    sessionStartTtlSeconds: intVar(
      env.GEMINI_SESSION_START_TTL_SECONDS,
      DEFAULT_SESSION_TTL_SEC,
      5,
      intVar(env.GEMINI_TOKEN_TTL_SECONDS, DEFAULT_TOKEN_TTL_SEC, 30, MAX_TTL_SEC)
    ),
    upstream: "generativelanguage.googleapis.com" + UPSTREAM_PATH
  });
}

export async function handleRequest(request, env = {}, deps = {}) {
  const fetchImpl = deps.fetch || ((...a) => fetch(...a));
  const now = deps.now || (() => Date.now());
  const url = new URL(request.url);
  const path = url.pathname.replace(/\/+$/, "") || "/";
  const method = request.method.toUpperCase();

  if (path === "/health") {
    if (method !== "GET" && method !== "HEAD") return jsonResponse({ error: "method_not_allowed" }, 405);
    return jsonResponse({ status: "ok", service: SERVICE, version: VERSION });
  }

  if (path === "/v1/service/status") {
    if (method !== "GET") return jsonResponse({ error: "method_not_allowed" }, 405);
    return handleStatus(request, env);
  }

  if (path === "/v1/live/token") {
    if (method !== "POST") return jsonResponse({ error: "method_not_allowed" }, 405);
    return handleLiveToken(request, env, { fetch: fetchImpl, now });
  }

  if (path === LIVE_WS_PATH) {
    return handleLiveRelay(request, env, url, {
      fetch: fetchImpl,
      webSocketPair: deps.webSocketPair || (() => new WebSocketPair()),
      wsResponse: deps.wsResponse || ((client) => new Response(null, { status: 101, webSocket: client }))
    });
  }

  return jsonResponse({ error: "not_found" }, 404);
}

export default {
  async fetch(request, env) {
    return handleRequest(request, env);
  }
};
