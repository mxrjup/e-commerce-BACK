-- Copie de l'adresse de livraison au moment de l'achat : si le client modifie ou supprime
-- ensuite l'adresse de son carnet, la commande garde celle ou elle a ete envoyee.
-- Colonnes facultatives : les commandes passees avant cette version n'ont que adresse_livraison_id.
ALTER TABLE commande ADD COLUMN livraison_destinataire VARCHAR(255);
ALTER TABLE commande ADD COLUMN livraison_rue VARCHAR(255);
ALTER TABLE commande ADD COLUMN livraison_complement VARCHAR(255);
ALTER TABLE commande ADD COLUMN livraison_code_postal VARCHAR(255);
ALTER TABLE commande ADD COLUMN livraison_ville VARCHAR(255);
ALTER TABLE commande ADD COLUMN livraison_pays VARCHAR(255);
