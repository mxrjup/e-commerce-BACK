"""Variantes réelles et galeries de photos par variante, d'après les fiches LDLC listées dans produits.json (« ldlc »).

    python -I galeries.py --api http://127.0.0.1:8081 --cache <dossier>

Pour chaque produit : les couleurs (et capacités) que LDLC propose deviennent des variantes, et chaque variante reçoit
la galerie de sa propre fiche (6 photos au plus). Rejouable : une variante qui a déjà 2 photos ou plus n'est pas retouchée.
Le produit dont les photos ont été posées à la main (« garderPhotos ») n'est pas touché.
"""
import argparse
import hashlib
import io
import json
import re
import sys
import unicodedata
import urllib.request
from pathlib import Path

from PIL import Image

sys.path.insert(0, str(Path(__file__).resolve().parent))  # lancé avec -I : le dossier du script n'est pas dans le chemin
import charger  # noqa: E402
import ldlc  # noqa: E402

sys.stdout.reconfigure(encoding="utf-8")
HERE = Path(__file__).resolve().parent
MAX_PHOTOS = 6
MAX_OPTIONS = 5
SAME_COLOR = [{"gris sideral", "graphite", "gris", "minuit", "onyx", "carbone"}, {"argent", "silver"}, {"noir", "black"}]


def norm(text):
    return unicodedata.normalize("NFKD", text).encode("ascii", "ignore").decode().lower().strip()


def capacity(label):
    """« 1024 Go » / « 1000 Go » / « 1 To » -> « 1 To » ; « 32 Go (2 x 16 Go) » -> « 32 Go » ; sinon None."""
    found = re.match(r"\s*(\d+)\s*(Go|To)", label)
    if not found:
        return None
    number, unit = int(found.group(1)), found.group(2)
    if unit == "Go" and number >= 1000:
        return f"{round(number / 1000) if number % 1000 == 0 else round(number / 1024)} To"
    return f"{number} {unit}"


def same(dimension, a, b):
    if dimension == "Capacité":
        return capacity(a) is not None and capacity(a) == capacity(b)
    a, b = norm(a), norm(b)
    return a == b or any(a in group and b in group for group in SAME_COLOR)


def gallery(sheet, cache: Path):
    files = []
    for url in sheet["images"][:MAX_PHOTOS]:
        target = cache / ("g-" + hashlib.sha1(url.encode()).hexdigest()[:16] + ".jpg")
        if not target.exists():
            raw = urllib.request.urlopen(urllib.request.Request(url, headers=ldlc.UA), timeout=60).read()
            image = Image.open(io.BytesIO(raw)).convert("RGB")
            image.thumbnail((1600, 1600))
            image.save(target, "JPEG", quality=85, optimize=True)
        files.append(target)
    return files


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--api", required=True)
    parser.add_argument("--cache", required=True, type=Path)
    args = parser.parse_args()
    args.cache.mkdir(parents=True, exist_ok=True)
    data = json.loads((HERE / "produits.json").read_text(encoding="utf-8"))
    api = charger.Api(args.api)
    sheet = lambda pb: ldlc.cached(args.cache / f"{pb}.json", lambda: ldlc.sheet(pb))
    products = {p["slug"]: p for p in api.list("/products?size=100")}

    plans = []
    for slug, pb in data["ldlc"].items():
        if slug in data.get("garderPhotos", []) or slug not in products:
            continue
        main_sheet = sheet(pb)
        dims = {}
        for title, options in main_sheet["groups"].items():
            dimension = ldlc.DIMENSIONS.get(title)
            if dimension and dimension not in dims:
                dims[dimension] = list(options.items())[:MAX_OPTIONS]
        # Couleurs posées à la main quand la fiche LDLC ne liste pas ses sœurs (nom de notre valeur -> fiche).
        if slug in data.get("ldlcCouleurs", {}):
            dims["Couleur"] = list(data["ldlcCouleurs"][slug].items())
        plans.append((slug, main_sheet, dims))

    # Les valeurs d'attribut qui manquent (Menthe, Violet, 4 To...), créées en une fois.
    attributes = {a["name"]: a for a in api.list("/attributes")}
    wanted = {}
    for _, _, dims in plans:
        for dimension, options in dims.items():
            for label, _ in options:
                value = capacity(label) if dimension == "Capacité" else label
                if value and not any(same(dimension, value, v["value"]) for v in attributes[dimension]["values"]):
                    wanted.setdefault(dimension, set()).add(value)
    for dimension, values in wanted.items():
        attribute = attributes[dimension]
        body = [{"id": v["id"], "value": v["value"]} for v in attribute["values"]] + [{"id": None, "value": v} for v in sorted(values)]
        api.call("PUT", f"/attributes/{attribute['id']}", {"name": dimension, "values": body})
        print(f"+ valeurs {dimension} : {sorted(values)}")
    attributes = {a["name"]: a for a in api.list("/attributes")}

    for slug, main_sheet, dims in plans:
        product = api.call("GET", f"/products/{products[slug]['id']}")
        variants = product["variants"]
        first = variants[0]
        print(f"{product['title']}")
        # 1. Les options LDLC absentes deviennent des variantes (sur la base de la première variante).
        for dimension, options in dims.items():
            for rank, (label, pb) in enumerate(options):
                value = capacity(label) if dimension == "Capacité" else label
                if not value:
                    continue
                if any(any(x["attribute"] == dimension and same(dimension, x["value"], value) for x in v["values"]) for v in variants):
                    continue
                # Variantes sans cette dimension (un T7 « 1 To ») : la fiche principale, c'est déjà elles.
                if pb == main_sheet["pb"] and not any(x["attribute"] == dimension for x in first["values"]):
                    continue
                attribute_value = next(v for v in attributes[dimension]["values"] if same(dimension, v["value"], value))
                values = {x["attribute"]: x["valueId"] for x in first["values"]}
                values[dimension] = attribute_value["id"]
                price = float(first["salePriceExclTax"]) * (1 + 0.6 * rank if dimension == "Capacité" else 1)
                sku = f"{first['sku']}-{re.sub(r'[^A-Z0-9]', '', norm(value).upper())[:6]}"
                stock = int(hashlib.sha1(sku.encode()).hexdigest(), 16) % 19 + 2
                created = api.call("POST", f"/products/{product['id']}/variants", {
                    "sku": sku, "purchasePriceExclTax": round(price * 0.72, 2), "salePriceExclTax": round(price, 2),
                    "discountPriceExclTax": None, "ecoTax": first.get("ecoTax") or 0, "weightKg": first["weightKg"],
                    "valueIds": list(values.values()), "initialStock": stock, "alertThreshold": 3})
                variants.append(created)
                print(f"   + variante {dimension} {value} ({sku}, stock {stock})")
        # 2. Chaque variante reçoit la galerie de la fiche de sa couleur (ou capacité), sinon celle du produit.
        for variant in variants:
            if len(variant.get("images") or []) >= 2:
                continue
            source = main_sheet
            for dimension, options in dims.items():
                mine = next((x["value"] for x in variant["values"] if x["attribute"] == dimension), None)
                match = next((pb for label, pb in options if mine and same(dimension, mine, capacity(label) if dimension == "Capacité" else label)), None)
                if match and dimension == "Couleur":
                    source = sheet(match)
                    break
                if match and source is main_sheet:
                    source = sheet(match)
            files = gallery(source, args.cache)
            for image in variant.get("images") or []:
                api.call("DELETE", f"/variants/{variant['id']}/images/{image['id']}")
            for f in files:
                charger.upload(api, variant["id"], f)
            label = ", ".join(x["value"] for x in variant["values"]) or "unique"
            print(f"   {variant['sku']} ({label}) : {len(files)} photos de « {source['name']} »")


if __name__ == "__main__":
    main()
