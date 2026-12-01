package com.ecommerce.order.repository;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.springframework.stereotype.Component;

/**
 * Le compteur des numeros de commande : une sequence de la base (migration V7).
 *
 * Audit A-02 : le numero etait calcule en lisant le dernier puis en ajoutant 1. Deux commandes passees
 * au meme moment lisaient le meme dernier numero, et la seconde echouait sur la contrainte d'unicite
 * (8 commandes sur 10 en echec lors de l'audit). Une sequence donne un numero different a chaque appel,
 * meme en parallele, sans verrou.
 */
@Component
public class OrderNumberSequence {

    static final String SEQUENCE = "commande_numero_seq";

    @PersistenceContext
    private EntityManager entityManager;

    /** Le prochain numero. La syntaxe vient du dialecte : PostgreSQL en production, H2 dans les tests. */
    public long next() {
        String sql = entityManager.getEntityManagerFactory().unwrap(SessionFactoryImplementor.class)
            .getJdbcServices().getDialect().getSequenceSupport().getSequenceNextValString(SEQUENCE);
        return ((Number) entityManager.createNativeQuery(sql).getSingleResult()).longValue();
    }
}
