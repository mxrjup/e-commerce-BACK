"""Remplit le catalogue de démonstration à partir de produits.json, par l'API admin de catalog-service.

    python -I charger.py --api http://127.0.0.1:8081 --photos <dossier> [--photos-seulement] [--planche planche.jpg]

L'API visée est celle de catalog-service lui-même (pas la gateway), en local ou par
`kubectl port-forward svc/catalog-service 18081:8081`. Le script est rejouable :
un produit dont le slug existe déjà n'est pas recréé, une variante qui a déjà une photo n'en reçoit pas d'autre.

Photos : photo officielle du premier produit neuf trouvé par la recherche du site LDLC (démo d'un jour, non diffusée),
réencodées en JPEG (1600 px au plus). Elles ne sont pas versionnées : le dossier --photos sert de cache.
"""
import argparse
import io
import json
import re
import sys
import unicodedata
import urllib.error
import urllib.parse
import urllib.request
import uuid
from pathlib import Path

from PIL import Image

sys.stdout.reconfigure(encoding="utf-8")
HERE = Path(__file__).resolve().parent
UA = {"User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126 Safari/537.36"}


def slugify(text):
    text = unicodedata.normalize("NFKD", text).encode("ascii", "ignore").decode()
    return re.sub(r"[^a-z0-9]+", "-", text.lower()).strip("-")


class Api:
    def __init__(self, base):
        self.base = base.rstrip("/") + "/api/admin/catalog"

    def call(self, method, path, body=None, raw=None, content_type="application/json"):
        data = raw if raw is not None else (json.dumps(body).encode() if body is not None else None)
        req = urllib.request.Request(self.base + path, data=data, method=method,
                                     headers={"Content-Type": content_type} if data else {})
        try:
            with urllib.request.urlopen(req, timeout=60) as r:
                text = r.read().decode()
                return json.loads(text) if text else None
        except urllib.error.HTTPError as e:
            raise SystemExit(f"{method} {path} -> {e.code} {e.read().decode()[:400]}")

    def list(self, path):
        data = self.call("GET", path)
        return data if isinstance(data, list) else data["content"]


def shop_photo(query, cache: Path):
    """Télécharge (une fois) la photo officielle du premier produit neuf trouvé par la recherche du site LDLC."""
    target = cache / f"{slugify(query)}.jpg"
    if target.exists():
        return target
    page = urllib.request.urlopen(urllib.request.Request(
        "https://www.ldlc.com/recherche/" + urllib.parse.quote(query) + "/", headers=UA), timeout=30).read().decode("utf-8", "replace")
    words = [w for w in re.split(r"[^a-z0-9]+", slugify(query)) if len(w) >= 2]
    candidates = []
    for block in page.split('class="pdt-item"')[1:]:
        found = re.search(r'<img src="https://media\.ldlc\.com/r\d+/(ld/products/[^"]+\.jpg)"[^>]*alt="([^"]*)"', block)
        if found and "second-hand" not in block[:600]:
            candidates.append((found.group(1), found.group(2)))
    # Le nom doit contenir tous les mots cherches : sinon on prend un accessoire « pour MacBook ».
    chosen = next(((img, alt) for img, alt in candidates if all(w in slugify(alt).split("-") for w in words)), None)
    if not chosen:
        og = re.search(r'og:image" content="https://media\.ldlc\.com/r\d+/(ld/products/[^"]+\.jpg)"', page)
        title = re.search(r"<title>([^<]*)</title>", page)
        if og and not candidates:
            chosen = (og.group(1), title.group(1) if title else query)
    if chosen:
        raw = urllib.request.urlopen(urllib.request.Request("https://media.ldlc.com/r1600/" + chosen[0], headers=UA), timeout=60).read()
        image = Image.open(io.BytesIO(raw)).convert("RGB")
        image.thumbnail((1600, 1600))
        image.save(target, "JPEG", quality=85, optimize=True)
        print(f"   photo : {chosen[1]}")
        return target
    print(f"   AUCUNE photo trouvée pour « {query} »")
    return None


def upload(api, variant_id, photo: Path):
    boundary = uuid.uuid4().hex
    body = (f"--{boundary}\r\nContent-Disposition: form-data; name=\"file\"; filename=\"{photo.name}\"\r\n"
            f"Content-Type: image/jpeg\r\n\r\n").encode() + photo.read_bytes() + f"\r\n--{boundary}--\r\n".encode()
    api.call("POST", f"/variants/{variant_id}/images", raw=body, content_type=f"multipart/form-data; boundary={boundary}")


def add_photo(api, product_id, query, cache):
    if not query:
        return
    variants = api.call("GET", f"/products/{product_id}")["variants"]
    missing = [v for v in variants if not v.get("images")]
    if not missing:
        return
    photo = shop_photo(query, cache)
    for variant in missing if photo else []:
        upload(api, variant["id"], photo)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--api", required=True)
    parser.add_argument("--photos", required=True, type=Path, help="dossier cache des photos")
    parser.add_argument("--photos-seulement", action="store_true")
    parser.add_argument("--planche", type=Path, help="enregistre une planche des photos pour les vérifier")
    args = parser.parse_args()
    args.photos.mkdir(parents=True, exist_ok=True)
    data = json.loads((HERE / "produits.json").read_text(encoding="utf-8"))
    api = Api(args.api)

    products = {p["slug"]: p for p in api.list("/products?size=100")}
    if not args.photos_seulement:
        brands = {b["name"]: b["id"] for b in api.list("/brands")}
        for name in data["brands"]:
            if name not in brands:
                brands[name] = api.call("POST", "/brands", {"name": name, "slug": slugify(name)})["id"]
                print(f"+ marque {name}")
        categories = {c["name"]: c["id"] for c in api.list("/categories")}
        for c in data["categories"]:
            if c["name"] not in categories:
                parent = categories[c["parent"]] if c["parent"] else None
                categories[c["name"]] = api.call("POST", "/categories", {"name": c["name"], "slug": c["slug"], "parentId": parent})["id"]
                print(f"+ catégorie {c['name']}")
        for attribute in api.list("/attributes"):
            wanted = data["attributeValues"].get(attribute["name"], [])
            present = [v["value"] for v in attribute["values"]]
            if any(w not in present for w in wanted):
                values = [{"id": v["id"], "value": v["value"]} for v in attribute["values"]]
                values += [{"id": None, "value": w} for w in wanted if w not in present]
                api.call("PUT", f"/attributes/{attribute['id']}", {"name": attribute["name"], "values": values})
                print(f"+ valeurs {attribute['name']} : {[w for w in wanted if w not in present]}")
        values = {(a["name"], v["value"]): v["id"] for a in api.list("/attributes") for v in a["values"]}
        universes = {u["name"]: u["id"] for u in api.list("/universes")}

        for p in data["products"]:
            if p["slug"] in products:
                continue
            created = api.call("POST", "/products", {
                "title": p["title"], "slug": p["slug"], "description": f"<p>{p['description']}</p>",
                "brandId": brands[p["brand"]], "categoryId": categories[p["category"]], "vatRateId": None,
                "universeIds": [universes[u] for u in p["universes"]],
                "specifications": [{"key": k, "value": v} for k, v in p["specs"].items()]})
            for v in p["variants"]:
                api.call("POST", f"/products/{created['id']}/variants", {
                    "sku": v["sku"], "purchasePriceExclTax": round(v["price"] * 0.72, 2),
                    "salePriceExclTax": v["price"], "discountPriceExclTax": v.get("discount"),
                    "ecoTax": v.get("ecotax", 0.10), "weightKg": v["weight"],
                    "valueIds": [values[(k, val)] for k, val in v["values"].items()],
                    "initialStock": v["stock"], "alertThreshold": 3})
            api.call("PUT", f"/products/{created['id']}/status", {"status": "PUBLIE"})
            products[p["slug"]] = created
            print(f"+ produit {p['title']} ({len(p['variants'])} variante(s))")

    print("Photos :")
    wanted = {**data["photosForExisting"], **{p["slug"]: p["photo"] for p in data["products"]}}
    for slug, query in wanted.items():
        if slug not in products:
            print(f"   ? produit inconnu : {slug}")
            continue
        print(f" - {slug}")
        add_photo(api, products[slug]["id"], query, args.photos)

    if args.planche:
        shots = [(s, args.photos / f"{slugify(q)}.jpg") for s, q in wanted.items() if q]
        shots = [(s, f) for s, f in shots if f.exists()]
        sheet = Image.new("RGB", (6 * 220, ((len(shots) + 5) // 6) * 240), "white")
        from PIL import ImageDraw
        draw = ImageDraw.Draw(sheet)
        for i, (slug, f) in enumerate(shots):
            thumb = Image.open(f)
            thumb.thumbnail((210, 210))
            x, y = (i % 6) * 220, (i // 6) * 240
            sheet.paste(thumb, (x + 5, y + 5))
            draw.text((x + 5, y + 220), slug[:34], fill="black")
        sheet.save(args.planche, quality=80)
        print(f"Planche : {args.planche}")


if __name__ == "__main__":
    main()
