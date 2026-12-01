"""Accessoires suggérés pour chaque produit publié, par l'API admin de catalog-service.

    python -I accessoires.py --api http://127.0.0.1:8081

Pour chaque produit : ses accessoires actuels sont gardés (choisis à la main), puis complétés jusqu'à 4
par des produits des catégories complémentaires, ceux qui partagent un univers (Gaming, Télétravail…) d'abord.
Rejouable : un produit qui a déjà 4 accessoires ou plus n'est pas modifié.
"""
import argparse
import hashlib
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import charger  # noqa: E402

sys.stdout.reconfigure(encoding="utf-8")
TARGET = 4
COMPLEMENTS = {
    "Ordinateurs portables": ["Souris", "Casques", "Stockage", "Écrans", "Claviers"],
    "Smartphones": ["Casques", "Stockage"],
    "Écrans": ["Claviers", "Souris", "Ordinateurs portables"],
    "Claviers": ["Souris", "Casques", "Écrans"],
    "Souris": ["Claviers", "Casques", "Écrans"],
    "Casques": ["Souris", "Claviers", "Smartphones"],
    "Cartes graphiques": ["Processeurs", "Mémoire", "Stockage", "Écrans"],
    "Processeurs": ["Mémoire", "Cartes graphiques", "Stockage"],
    "Mémoire": ["Processeurs", "Cartes graphiques", "Stockage"],
    "Stockage": ["Mémoire", "Processeurs", "Ordinateurs portables"],
}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--api", required=True)
    args = parser.parse_args()
    api = charger.Api(args.api)
    products = [api.call("GET", f"/products/{p['id']}") for p in api.list("/products?size=100") if p.get("status") == "PUBLIE"]
    by_category = {}
    for p in products:
        by_category.setdefault(p["category"]["name"], []).append(p)

    changed = 0
    for product in products:
        current = [a["id"] for a in product.get("accessories") or []]
        if len(current) >= TARGET:
            continue
        mine = {u["name"] for u in product.get("universes") or []}
        chosen = list(current)
        # Une catégorie complémentaire après l'autre, pour varier les suggestions.
        pools = []
        for category in COMPLEMENTS.get(product["category"]["name"], []):
            pool = [c for c in by_category.get(category, []) if c["id"] != product["id"] and c["id"] not in chosen]
            pool.sort(key=lambda c: (-len(mine & {u["name"] for u in c.get("universes") or []}),
                                     hashlib.sha1(f"{product['slug']}/{c['slug']}".encode()).hexdigest()))
            pools.append(pool)
        while len(chosen) < TARGET and any(pools):
            for pool in pools:
                if pool and len(chosen) < TARGET:
                    chosen.append(pool.pop(0)["id"])
        if chosen != current:
            api.call("PUT", f"/products/{product['id']}/accessories", {"productIds": chosen})
            names = {p["id"]: p["title"] for p in products}
            print(f"{product['title']} : {', '.join(names.get(i, str(i)) for i in chosen)}")
            changed += 1
    print(f"{changed} produits complétés")


if __name__ == "__main__":
    main()
