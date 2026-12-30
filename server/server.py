"""
Omnikit Fast Extractor API — Always-on FastAPI + warm yt-dlp (100% Free Self-Hosted)

Returns exact format JSON up to 4K (2160p), 2K (1440p), 1080p, 720p, 480p, 360p,
plus direct Audio (M4A / MP3) streams without cold-starting Python per request.

Run locally or via Docker / Cloudflare Tunnel:
    uvicorn server:app --host 0.0.0.0 --port 8080
"""

from __future__ import annotations

import os
import time
from typing import Any, Optional
from urllib.parse import urlparse

from fastapi import FastAPI, Header, HTTPException
from fastapi.middleware.cors import CORSMiddleware
from pydantic import BaseModel
import yt_dlp

app = FastAPI(title="Omnikit Extractor API", version="1.0.0")

app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],
    allow_methods=["GET", "POST", "OPTIONS"],
    allow_headers=["*"],
)

API_SECRET = os.getenv("API_SECRET", "").strip()

# Keep yt-dlp options pre-built for warm in-memory extraction
BASE_YDL_OPTS: dict[str, Any] = {
    "quiet": True,
    "no_warnings": True,
    "skip_download": True,
    "noplaylist": True,
    "socket_timeout": 8,
    "retries": 1,
    "extract_flat": False,
}

# Reusable warm YoutubeDL instance
_YDL_POOL = yt_dlp.YoutubeDL(BASE_YDL_OPTS)

# Simple in-memory TTL cache (url -> (expires_at, response_dict))
_CACHE: dict[str, tuple[float, dict[str, Any]]] = {}
_CACHE_TTL_SEC = 180.0


class ExtractRequest(BaseModel):
    url: str


def _is_valid_https(url: str) -> bool:
    try:
        parsed = urlparse(url)
        return parsed.scheme == "https" and bool(parsed.netloc)
    except Exception:
        return False


def _format_size(fmt: dict[str, Any], duration_sec: float) -> int:
    size = fmt.get("filesize") or fmt.get("filesize_approx") or 0
    if size and size > 0:
        return int(size)
    tbr = fmt.get("tbr") or fmt.get("vbr") or fmt.get("abr") or 0
    if tbr and duration_sec > 0:
        return int((float(tbr) * 1000.0 / 8.0) * duration_sec)
    return -1


def _pick_best_audio(formats: list[dict[str, Any]], duration_sec: float) -> Optional[dict[str, Any]]:
    audio_candidates = [
        f for f in formats
        if f.get("url")
        and str(f.get("url", "")).startswith("https://")
        and f.get("vcodec") in (None, "none")
        and f.get("acodec") not in (None, "none")
    ]
    if not audio_candidates:
        return None
    # Prefer AAC/M4A for zero-FFmpeg on-device MediaMuxer compatibility
    def score(f: dict[str, Any]) -> tuple[int, float]:
        ext = (f.get("ext") or "").lower()
        acodec = (f.get("acodec") or "").lower()
        mp4_friendly = 1 if (ext in ("m4a", "mp4") or acodec.startswith("mp4a")) else 0
        abr = float(f.get("abr") or f.get("tbr") or 0.0)
        return (mp4_friendly, abr)

    best = max(audio_candidates, key=score)
    return {
        "url": best["url"],
        "ext": (best.get("ext") or "m4a").lower(),
        "bitrateKbps": int(best.get("abr") or best.get("tbr") or 0),
        "approxSizeBytes": _format_size(best, duration_sec),
    }


def _build_formats(info: dict[str, Any]) -> list[dict[str, Any]]:
    raw_formats: list[dict[str, Any]] = info.get("formats") or []
    duration_sec = float(info.get("duration") or 0.0)
    best_audio = _pick_best_audio(raw_formats, duration_sec)

    options: list[dict[str, Any]] = []
    seen_heights: set[int] = set()

    # 1. Progressive MP4 (video + audio already combined) — ideal for TikTok / IG / FB
    progressive = [
        f for f in raw_formats
        if f.get("url")
        and str(f.get("url", "")).startswith("https://")
        and f.get("vcodec") not in (None, "none")
        and f.get("acodec") not in (None, "none")
    ]
    progressive.sort(key=lambda f: (int(f.get("height") or 0), float(f.get("tbr") or 0)), reverse=True)

    # 2. Adaptive video-only MP4/AVC/HEVC streams (paired with best AAC/M4A for on-device MediaMuxer)
    adaptive = [
        f for f in raw_formats
        if f.get("url")
        and str(f.get("url", "")).startswith("https://")
        and f.get("vcodec") not in (None, "none")
        and f.get("acodec") in (None, "none")
        and (f.get("ext") or "").lower() in ("mp4", "m4v", "webm")
    ]
    # Prefer MP4 H.264/HEVC at each height so Android MediaMuxer merges natively in 0 MB
    adaptive.sort(
        key=lambda f: (
            int(f.get("height") or 0),
            1 if (f.get("ext") or "").lower() == "mp4" else 0,
            float(f.get("tbr") or 0),
        ),
        reverse=True,
    )

    target_tiers = [2160, 1440, 1080, 720, 480, 360]

    for f in progressive + adaptive:
        height = int(f.get("height") or 0)
        if height <= 0:
            continue
        bucket = next((t for t in target_tiers if height >= t - 40), height)
        if bucket in seen_heights:
            continue

        is_progressive = f.get("acodec") not in (None, "none")
        if not is_progressive and best_audio is None:
            continue

        ext = (f.get("ext") or "mp4").lower()
        video_size = _format_size(f, duration_sec)
        audio_size = best_audio["approxSizeBytes"] if (not is_progressive and best_audio) else 0
        total_approx = (
            video_size + max(0, audio_size)
            if video_size > 0
            else -1
        )
        label = (
            f"4K ({height}p)" if height >= 2160
            else f"2K ({height}p)" if height >= 1440
            else f"{height}p {ext.upper()}"
        )
        entry: dict[str, Any] = {
            "id": str(f.get("format_id") or f"v_{height}"),
            "label": label,
            "height": height,
            "ext": ext,
            "url": f["url"],
            "isAudioOnly": False,
            "approxSizeBytes": total_approx,
            "acceptRanges": True,
        }
        if not is_progressive and best_audio is not None:
            entry["audioUrl"] = best_audio["url"]
            entry["subtitle"] = f"{ext.upper()} • Video + Audio (on-device mux)"
        else:
            entry["subtitle"] = f"{ext.upper()} • Ready stream"
        options.append(entry)
        seen_heights.add(bucket)

    # Fallback: single top-level URL returned by extractor
    if not options and info.get("url") and str(info["url"]).startswith("https://"):
        ext = (info.get("ext") or "mp4").lower()
        options.append({
            "id": "original",
            "label": f"Original ({ext.upper()})",
            "height": int(info.get("height") or 0),
            "ext": ext,
            "url": info["url"],
            "isAudioOnly": False,
            "approxSizeBytes": _format_size(info, duration_sec),
            "acceptRanges": True,
            "subtitle": f"{ext.upper()} • Ready stream",
        })

    # Audio-only option (M4A / MP3 direct stream)
    if best_audio is not None:
        aext = best_audio["ext"]
        abr = best_audio["bitrateKbps"]
        options.append({
            "id": f"audio_{aext}",
            "label": f"Audio ({aext.upper()}{' ' + str(abr) + 'k' if abr > 0 else ''})",
            "height": 0,
            "ext": aext,
            "url": best_audio["url"],
            "isAudioOnly": True,
            "bitrateKbps": abr,
            "approxSizeBytes": best_audio["approxSizeBytes"],
            "acceptRanges": True,
            "subtitle": f"{aext.upper()} • Direct audio",
        })

    return options


@app.get("/ping")
@app.get("/health")
def ping() -> dict[str, Any]:
    return {"ok": True, "service": "omnikit-fastapi", "ts": int(time.time() * 1000)}


@app.post("/extract")
def extract_media(
    req: ExtractRequest,
    x_omnikit_key: Optional[str] = Header(default=None),
) -> dict[str, Any]:
    if API_SECRET and x_omnikit_key != API_SECRET:
        raise HTTPException(status_code=401, detail="Unauthorized")

    target_url = req.url.strip()
    if not _is_valid_https(target_url):
        raise HTTPException(status_code=400, detail="Only valid HTTPS URLs are supported.")

    now = time.time()
    cached = _CACHE.get(target_url)
    if cached and cached[0] > now:
        return cached[1]

    try:
        info = _YDL_POOL.extract_info(target_url, download=False)
        if not info:
            raise HTTPException(status_code=404, detail="No media info found.")
        if "entries" in info and info["entries"]:
            info = next((e for e in info["entries"] if e), info)

        formats = _build_formats(info)
        if not formats:
            raise HTTPException(status_code=422, detail="No downloadable HTTPS streams available.")

        payload = {
            "title": (info.get("title") or "Omnikit Media").strip(),
            "uploader": (info.get("uploader") or info.get("channel") or "").strip(),
            "durationSec": int(info.get("duration") or 0),
            "thumbnail": info.get("thumbnail") if _is_valid_https(str(info.get("thumbnail") or "")) else "",
            "formats": formats,
        }
        _CACHE[target_url] = (now + _CACHE_TTL_SEC, payload)
        # Keep memory bounded
        if len(_CACHE) > 256:
            oldest_key = min(_CACHE, key=lambda k: _CACHE[k][0])
            _CACHE.pop(oldest_key, None)
        return payload
    except HTTPException:
        raise
    except Exception as exc:
        raise HTTPException(status_code=502, detail=f"Extraction failed: {exc}")
