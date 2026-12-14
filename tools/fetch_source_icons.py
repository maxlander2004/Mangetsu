#!/usr/bin/env python3
"""Bundle a logo for every Kotatsu source.

Run from the repo root:
    python3 tools/fetch_source_icons.py

Output:
    app/src/main/assets/source_icons/<sourceId>.png
    tools/source_icons_report.txt
"""
import hashlib
import io
import json
import os
import re
import time
from concurrent.futures import ThreadPoolExecutor, as_completed
from urllib.parse import urljoin, urlparse

import requests
from PIL import Image

REPO_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
PARSERS_DIR = os.path.join(REPO_ROOT, "kotatsu-parsers-redo", "src", "main", "kotlin")
ASSETS_DIR = os.path.join(REPO_ROOT, "app", "src", "main", "assets", "source_icons")
REPORT_PATH = os.path.join(REPO_ROOT, "tools", "source_icons_report.txt")

UA = "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
TIMEOUT = 10
TARGET = 128
PADDING = 8

host_re = re.compile(r'"([a-zA-Z0-9][a-zA-Z0-9.-]*\.[a-zA-Z]{2,6})"')
annot_re = re.compile(r'@MangaSourceParser\("([^"]+)",\s*"([^"]+)",\s*"([^"]+)"\)')


def md5_bytes(b):
    return hashlib.md5(b).hexdigest()


def source_id(title, lang):
    key = f"{title.lower()}/{lang}/1"
    digest = hashlib.md5(key.encode()).digest()
    val = 0
    for i in range(8):
        val = (val << 8) | digest[i]
    return val & 0x7FFFFFFFFFFFFFFF


def extract_sources():
    sources = []
    for root, _, files in os.walk(PARSERS_DIR):
        for fn in files:
            if not fn.endswith(".kt"):
                continue
            path = os.path.join(root, fn)
            text = open(path, encoding="utf-8").read()
            m = annot_re.search(text)
            if not m:
                continue
            key, title, lang = m.group(1), m.group(2), m.group(3)
            hosts = host_re.findall(text)
            hosts = [h for h in hosts if not h.startswith(("org.", "kotlin.", "java.", "android."))]
            domain = hosts[0] if hosts else None
            sources.append({"key": key, "title": title, "lang": lang, "domain": domain, "file": fn})
    return sources


def fetch(url, allow_html=False):
    try:
        r = requests.get(url, headers={"User-Agent": UA}, timeout=TIMEOUT)
        if r.status_code != 200:
            return None
        ct = r.headers.get("Content-Type", "")
        if (not allow_html) and "text/html" in ct:
            return None
        return r.content
    except Exception:
        return None


# Google globe signature
def google_globe_hash():
    data = fetch("https://www.google.com/s2/favicons?sz=128&domain=example.invalid")
    return md5_bytes(data) if data else None


GLOBE_HASH = google_globe_hash()


def is_globe(data):
    return GLOBE_HASH is not None and md5_bytes(data) == GLOBE_HASH


def valid_image(data):
    try:
        img = Image.open(io.BytesIO(data))
        img.load()
        return img.width >= 32 and img.height >= 32
    except Exception:
        return False


def to_square_png(data):
    img = Image.open(io.BytesIO(data)).convert("RGBA")
    # fit within TARGET-PADDING*2
    box = TARGET - PADDING * 2
    img.thumbnail((box, box), Image.LANCZOS)
    canvas = Image.new("RGBA", (TARGET, TARGET), (0, 0, 0, 0))
    x = (TARGET - img.width) // 2
    y = (TARGET - img.height) // 2
    canvas.paste(img, (x, y), img)
    out = io.BytesIO()
    canvas.save(out, format="PNG", optimize=True)
    return out.getvalue()


def home_icon_url(page_url):
    html = fetch(page_url, allow_html=True)
    if not html:
        return None
    try:
        text = html.decode("utf-8", "ignore")
    except Exception:
        return None
    # find link tags
    tags = re.findall(r"<link[^>]*>", text, re.IGNORECASE)
    best = None  # (href, size)
    for tag in tags:
        if not re.search(r'rel=["\'][^"\']*(?:icon|apple-touch-icon)[^"\']*["\']', tag, re.IGNORECASE):
            continue
        href_m = re.search(r'href=["\']([^"\']+)["\']', tag, re.IGNORECASE)
        if not href_m:
            continue
        href = href_m.group(1)
        size_m = re.search(r'sizes=["\'](\d+)x\d+["\']', tag, re.IGNORECASE)
        size = int(size_m.group(1)) if size_m else 32
        if best is None or size > best[1]:
            best = (href, size)
    if not best:
        return None
    href = best[0]
    if href.startswith("http://") or href.startswith("https://"):
        return href
    if href.startswith("//"):
        return "https:" + href
    return urljoin(page_url, href)


def process_source(src, keiyoushi_map):
    sid = source_id(src["title"], src["lang"])
    out_path = os.path.join(ASSETS_DIR, f"{sid}.png")
    if os.path.exists(out_path):
        return sid, src, "already exists", None

    # 1. Keiyoushi icon (sources that exist in both apps)
    icon_url = None
    kkey = (src["title"].strip().lower(), src["lang"].strip().lower())
    if kkey in keiyoushi_map:
        icon_url = keiyoushi_map[kkey]
    data = None
    origin = None
    if icon_url:
        data = fetch(icon_url)
        if data and valid_image(data) and not is_globe(data):
            origin = "keiyoushi"
    # 2. Home page icon link
    if data is None and src["domain"]:
        page_url = "https://" + src["domain"].lstrip("www.")
        # try http if https fails later; fetch handles
        ic = home_icon_url(page_url)
        if ic:
            d = fetch(ic)
            if d and valid_image(d) and not is_globe(d):
                data = d
                origin = "home-icon"
    # 3. Google s2 favicons
    if data is None and src["domain"]:
        host = src["domain"].split("/")[0].lower().lstrip("www.")
        url = f"https://www.google.com/s2/favicons?sz=128&domain={host}"
        d = fetch(url)
        if d and valid_image(d) and not is_globe(d):
            data = d
            origin = "google"
    # 4. /favicon.ico
    if data is None and src["domain"]:
        url = "https://" + src["domain"].rstrip("/") + "/favicon.ico"
        d = fetch(url)
        if d and valid_image(d) and not is_globe(d):
            data = d
            origin = "favicon.ico"

    if data is None:
        return sid, src, "no icon", None
    try:
        png = to_square_png(data)
    except Exception as e:
        return sid, src, f"convert error: {e}", None
    os.makedirs(ASSETS_DIR, exist_ok=True)
    with open(out_path, "wb") as f:
        f.write(png)
    return sid, src, origin, len(png)


def main():
    os.makedirs(ASSETS_DIR, exist_ok=True)
    sources = extract_sources()
    print(f"Found {len(sources)} Kotatsu sources")

    # Fetch keiyoushi index
    print("Fetching keiyoushi index...")
    keiyoushi_map = {}
    try:
        r = requests.get("https://raw.githubusercontent.com/keiyoushi/extensions/repo/index.json", timeout=60)
        d = r.json()
        for ext in d["extensionList"]["extensions"]:
            icon_url = ext["resources"].get("iconUrl")
            for s in ext.get("sources", []):
                key = (s["name"].strip().lower(), s["language"].strip().lower())
                if icon_url:
                    keiyoushi_map[key] = icon_url
        print(f"Keiyoushi map entries: {len(keiyoushi_map)}")
    except Exception as e:
        print("Failed to fetch keiyoushi index:", e)

    results = []
    with ThreadPoolExecutor(max_workers=4) as pool:
        futures = {pool.submit(process_source, s, keiyoushi_map): s for s in sources}
        done = 0
        for fut in as_completed(futures):
            sid, src, origin, size = fut.result()
            results.append((sid, src, origin, size))
            done += 1
            if done % 50 == 0:
                print(f"{done}/{len(sources)} done")

    # Write report
    got = [r for r in results if r[2] not in ("no icon",) and not r[2].startswith("convert error") and r[2] != "already exists" or r[2] == "already exists"]
    # categorize
    from collections import Counter
    c = Counter(r[2] for r in results)
    lines = []
    lines.append(f"Total sources: {len(results)}")
    lines.append(f"Icons obtained: {sum(1 for r in results if r[2] not in ('no icon',) and not r[2].startswith('convert error'))}")
    lines.append("")
    lines.append("Breakdown:")
    for k, v in c.most_common():
        lines.append(f"  {k}: {v}")
    lines.append("")
    lines.append("No icon:")
    for sid, src, origin, size in sorted(results, key=lambda r: r[1]["title"]):
        if origin == "no icon" or (isinstance(origin, str) and origin.startswith("convert error")):
            lines.append(f"  {src['title']} ({src['lang']}) domain={src['domain']} id={sid}")
    with open(REPORT_PATH, "w", encoding="utf-8") as f:
        f.write("\n".join(lines) + "\n")
    print("Report written to", REPORT_PATH)
    print("Icons obtained:", sum(1 for r in results if r[2] not in ("no icon",) and not (isinstance(r[2], str) and r[2].startswith("convert error"))))


if __name__ == "__main__":
    main()
