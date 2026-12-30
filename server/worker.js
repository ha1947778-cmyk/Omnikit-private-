/**
 * Omnikit Extractor Edge Proxy — Cloudflare Worker (100% Free Tier compatible)
 *
 * Environment variables (set in Cloudflare Worker Settings -> Variables):
 *   BACKEND_URLS   Comma-separated HTTPS URLs of your always-on FastAPI yt-dlp server(s)
 *                  e.g. "https://yt-primary.example.com,https://yt-backup.example.com"
 *   API_SECRET     (Optional) Shared header token forwarded as X-Omnikit-Key to your backend
 *
 * Endpoints:
 *   GET  /ping     -> { ok: true, edge: "cf", ts }
 *   POST /extract  -> { url: "https://..." } -> fast JSON formats up to 4K + MP3/M4A
 */

const CORS_HEADERS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, POST, HEAD, OPTIONS",
  "Access-Control-Allow-Headers": "Content-Type, Accept",
};

const UPSTREAM_TIMEOUT_MS = 9000;
const CACHE_TTL_SECONDS = 120;

export default {
  async fetch(request, env, ctx) {
    const url = new URL(request.url);

    if (request.method === "OPTIONS") {
      return new Response(null, { status: 204, headers: CORS_HEADERS });
    }

    if (url.pathname === "/ping" || url.pathname === "/health") {
      return jsonResponse({ ok: true, edge: "cloudflare", ts: Date.now() }, 200);
    }

    if (url.pathname === "/extract" && request.method === "POST") {
      let targetUrl = "";
      try {
        const body = await request.json();
        targetUrl = (body?.url || "").trim();
      } catch {
        return jsonResponse({ error: "Invalid JSON body." }, 400);
      }

      if (!/^https:\/\/\S+/i.test(targetUrl)) {
        return jsonResponse({ error: "Only valid HTTPS URLs are supported." }, 400);
      }

      const backends = String(env.BACKEND_URLS || "")
        .split(",")
        .map((s) => s.trim().replace(/\/+$/, ""))
        .filter((s) => s.startsWith("https://"));

      if (backends.length === 0) {
        return jsonResponse(
          { error: "Worker BACKEND_URLS env variable is not configured." },
          503
        );
      }

      // Check short edge cache for identical URL metadata lookups
      const cacheKey = new Request(
        `${url.origin}/__cache?u=${encodeURIComponent(targetUrl)}`,
        { method: "GET" }
      );
      const cache = caches.default;
      const cached = await cache.match(cacheKey);
      if (cached) {
        const resp = new Response(cached.body, cached);
        Object.entries(CORS_HEADERS).forEach(([k, v]) => resp.headers.set(k, v));
        resp.headers.set("X-Cache", "HIT");
        return resp;
      }

      let lastErr = "All extractor backends failed.";
      for (const backend of backends) {
        const controller = new AbortController();
        const timer = setTimeout(() => controller.abort(), UPSTREAM_TIMEOUT_MS);
        try {
          const headers = {
            "Content-Type": "application/json",
            "Accept": "application/json",
            "User-Agent": "Omnikit-CF-Worker/1.0",
          };
          if (env.API_SECRET) {
            headers["X-Omnikit-Key"] = env.API_SECRET;
          }

          const upstreamResp = await fetch(`${backend}/extract`, {
            method: "POST",
            headers,
            body: JSON.stringify({ url: targetUrl }),
            signal: controller.signal,
          });
          clearTimeout(timer);

          const text = await upstreamResp.text();
          if (upstreamResp.ok) {
            const response = new Response(text, {
              status: 200,
              headers: {
                ...CORS_HEADERS,
                "Content-Type": "application/json; charset=utf-8",
                "Cache-Control": `public, max-age=${CACHE_TTL_SECONDS}`,
                "X-Cache": "MISS",
              },
            });
            ctx.waitUntil(cache.put(cacheKey, response.clone()));
            return response;
          }
          lastErr = `Backend returned HTTP ${upstreamResp.status}`;
        } catch (err) {
          clearTimeout(timer);
          lastErr = err?.name === "AbortError" ? "Backend timed out" : String(err?.message || err);
        }
      }

      return jsonResponse({ error: lastErr }, 502);
    }

    return jsonResponse({ error: "Not found. Use GET /ping or POST /extract." }, 404);
  },
};

function jsonResponse(data, status = 200) {
  return new Response(JSON.stringify(data), {
    status,
    headers: {
      ...CORS_HEADERS,
      "Content-Type": "application/json; charset=utf-8",
    },
  });
}
