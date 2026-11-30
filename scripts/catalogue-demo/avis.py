"""Avis de démonstration sur le catalogue, par l'API de catalog-service (en-tête X-Auth-Subject).

    python -I avis.py --api http://127.0.0.1:8081

Les auteurs sont des comptes fictifs « demo-client-N » : un avis par auteur et par produit, donc rejouable
(un second passage remplace les avis au lieu d'en ajouter). Données de démonstration, comme le reste du catalogue.
"""
import argparse
import hashlib
import json
import sys
import urllib.request
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import charger  # noqa: E402

sys.stdout.reconfigure(encoding="utf-8")

COMMENTS = {
    "Souris": [(5, "Très précise et confortable en main, je ne reviens pas en arrière."), (4, "Bonne prise en main, la molette est un vrai plus. Logiciel un peu lourd."),
               (5, "Parfaite pour le travail comme pour le jeu, autonomie au rendez-vous."), (3, "Correcte, mais un peu petite pour ma main.")],
    "Claviers": [(5, "Frappe agréable, rétroéclairage réussi. Très bon clavier."), (4, "Bonne qualité de fabrication, un peu bruyant le soir."),
                 (5, "Je l'utilise tous les jours depuis des semaines, aucun souci."), (4, "Très bien, j'aurais aimé un repose-poignet inclus.")],
    "Casques": [(5, "Son excellent et réduction de bruit bluffante dans le train."), (4, "Confortable pendant des heures, micro correct."),
                (5, "Autonomie énorme, je le recharge une fois par semaine."), (3, "Bon son mais il chauffe un peu les oreilles l'été.")],
    "Écrans": [(5, "Image superbe, les couleurs sont fidèles dès le déballage."), (4, "Très bon écran, pied réglable pratique. Menus peu intuitifs."),
               (5, "Fluide en jeu, aucun pixel mort sur le mien."), (4, "Rapport qualité-prix correct, livré bien emballé.")],
    "Ordinateurs portables": [(5, "Rapide, silencieux et léger : idéal pour les cours."), (4, "Très bonne machine, l'autonomie annoncée est un peu optimiste."),
                              (5, "Écran magnifique et clavier agréable, je recommande."), (4, "Bon portable, chauffe un peu en charge lourde.")],
    "Smartphones": [(5, "Photos excellentes et batterie qui tient la journée."), (4, "Très fluide, un peu glissant sans coque."),
                    (5, "Écran superbe, je suis ravi de mon achat."), (3, "Bien, mais la charge est un peu lente.")],
    "Cartes graphiques": [(5, "Silencieuse et performante en 1440p, très satisfait."), (4, "Bonnes performances, prévoir un boîtier assez long.")],
    "Processeurs": [(5, "Gros gain en jeu par rapport à mon ancien processeur."), (4, "Performant, prévoir un bon refroidissement.")],
    "Stockage": [(5, "Installation en cinq minutes, les débits sont au rendez-vous."), (4, "Rapide et fiable, rien à redire pour le prix."),
                 (5, "Mes chargements de jeux sont quasi instantanés.")],
    "Mémoire": [(5, "Profil XMP/EXPO activé sans problème, stable."), (4, "Fonctionne bien, l'éclairage RGB est joli.")],
}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--api", required=True)
    args = parser.parse_args()
    base = args.api.rstrip("/")
    admin = charger.Api(args.api)
    total = 0
    for product in admin.list("/products?size=100"):
        if product.get("status") != "PUBLIE":
            continue
        detail = admin.call("GET", f"/products/{product['id']}")
        pool = COMMENTS.get(detail["category"]["name"])
        if not pool:
            continue
        seed = int(hashlib.sha1(product["slug"].encode()).hexdigest(), 16)
        count = 1 + seed % len(pool)  # entre 1 et 4 avis selon le produit
        for n in range(count):
            rating, comment = pool[(seed + n) % len(pool)]
            req = urllib.request.Request(f"{base}/api/catalog/products/{product['slug']}/reviews",
                                         data=json.dumps({"rating": rating, "comment": comment}).encode(), method="POST",
                                         headers={"Content-Type": "application/json", "X-Auth-Subject": f"demo-client-{n + 1}"})
            urllib.request.urlopen(req, timeout=30).read()
            total += 1
        print(f"{product['title']} : {count} avis")
    print(f"{total} avis publiés")


if __name__ == "__main__":
    main()
