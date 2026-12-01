# Catalogue de démonstration

`produits.json` décrit 23 produits de plus (smartphones, portables, écrans, périphériques, composants),
les marques et catégories qui leur manquent, et la photo à poser sur les produits déjà présents.
`charger.py` les crée par l'API admin de catalog-service, en respectant ses règles (variantes, prix HT, stock initial),
puis pose une photo par produit.

```bash
# en local (pile Docker de ce dépôt)
python -I scripts/catalogue-demo/charger.py --api http://127.0.0.1:8081 --photos /tmp/photos-catalogue

# sur le cluster : tunnel vers le service, pas de jeton à fournir
kubectl port-forward svc/catalog-service 18081:8081
python -I scripts/catalogue-demo/charger.py --api http://127.0.0.1:18081 --photos /tmp/photos-catalogue
```

Rejouable : un produit dont le slug existe n'est pas recréé, une variante qui a déjà une photo n'en reçoit pas d'autre.
Il faut Python 3.9+ et Pillow.

Ensuite, même API :
- `galeries.py --cache <dossier>` : couleurs et capacités réelles en variantes, galerie de photos par variante (fiches LDLC de `produits.json`) ;
- `accessoires.py` : complète les accessoires suggérés de chaque produit jusqu'à 4 (catégories complémentaires, même univers d'abord ; ceux choisis à la main sont gardés) ;
- `avis.py` : 1 à 4 avis par produit, d'auteurs fictifs `demo-client-N` (rejouable, un avis par auteur et par produit).

**Photos** : ce sont les visuels officiels des fabricants, repris des fiches du revendeur LDLC, pour une démonstration
ponctuelle et non commerciale. Ils ne sont pas versionnés (droits des fabricants) : le dossier `--photos` sert de cache.
Une boutique réelle utiliserait ses propres photos ou les kits presse des marques, avec leur accord.
