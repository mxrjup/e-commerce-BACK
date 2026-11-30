"""Lit les fiches LDLC : galerie de photos d'une fiche, et fiches sœurs par couleur ou capacité."""
import json
import re
import time
import urllib.parse
import urllib.request
from pathlib import Path

UA = {"User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126 Safari/537.36"}
DIMENSIONS = {"Couleur": "Couleur", "Capacité": "Capacité", "Capacité de stockage": "Capacité", "Stockage": "Capacité"}


def fetch(url):
    time.sleep(0.7)  # poli avec le site
    return urllib.request.urlopen(urllib.request.Request(url, headers=UA), timeout=30).read().decode("utf-8", "replace")


def search_pb(query, words):
    """Code PB de la première fiche neuve dont le nom contient tous les mots cherchés."""
    page = fetch("https://www.ldlc.com/recherche/" + urllib.parse.quote(query) + "/")
    for block in page.split('class="pdt-item"')[1:]:
        if "second-hand" in block[:600]:
            continue
        found = re.search(r'href="/fiche/(PB\d+)\.html".*?alt="([^"]*)"', block, re.S)
        if found and all(w in re.split(r"[^a-z0-9]+", found.group(2).lower()) for w in words):
            return found.group(1)
    # Une recherche précise ouvre directement la fiche : son adresse canonique donne le code.
    canonical = re.search(r'rel="canonical" href="[^"]*/fiche/(PB\d+)\.html"', page)
    return canonical.group(1) if canonical and 'class="pdt-item"' not in page else None


def sheet(pb):
    """Nom, galerie (photos 1600 px) et fiches sœurs d'une fiche : {"Couleur": {"Blanc": "PB..."}, ...}."""
    page = fetch(f"https://www.ldlc.com/fiche/{pb}.html")
    name, images = None, []
    for block in re.findall(r'<script type="application/ld\+json">(.*?)</script>', page, re.S):
        try:
            data = json.loads(block)
        except ValueError:
            continue
        if isinstance(data, dict) and data.get("@type") == "Product":
            name = data.get("name")
            images = data.get("image") or []
            images = [images] if isinstance(images, str) else images
            break
    groups = {}
    for blk in re.findall(r'<div class="variant">(.*?)</ul>', page, re.S):
        title = re.search(r'title-3">\s*([^&<:]+)', blk)
        if not title:
            continue
        options = dict(re.findall(r'data-variant="([^"]+)"[^>]*data-url-id="(PB\d+)"', blk))
        groups.setdefault(title.group(1).strip(), options)
    return {"pb": pb, "name": name, "images": images, "groups": groups}


def cached(path: Path, compute):
    if path.exists():
        return json.loads(path.read_text(encoding="utf-8"))
    value = compute()
    path.write_text(json.dumps(value, ensure_ascii=False), encoding="utf-8")
    return value
