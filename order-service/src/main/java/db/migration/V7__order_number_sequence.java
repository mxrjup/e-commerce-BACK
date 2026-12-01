package db.migration;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

import java.sql.ResultSet;
import java.sql.Statement;

/**
 * Audit A-02 : le numero de commande vient d'une sequence, et non plus du dernier numero + 1, qui donnait
 * le meme numero a deux commandes simultanees.
 *
 * La sequence repart apres le plus grand numero deja attribue (la partie apres le dernier tiret). En Java
 * plutot qu'en SQL : PostgreSQL et H2 (les tests) n'ont pas la meme fonction pour placer une sequence, mais
 * acceptent tous deux CREATE SEQUENCE ... START WITH.
 * La sequence ne repart pas a 1 chaque annee : CMD-2027-000214 peut suivre CMD-2026-000213.
 */
public class V7__order_number_sequence extends BaseJavaMigration {

    @Override
    public void migrate(Context context) throws Exception {
        long highest = 0;
        try (Statement statement = context.getConnection().createStatement();
             ResultSet numbers = statement.executeQuery("SELECT numero FROM commande")) {
            while (numbers.next()) {
                highest = Math.max(highest, trailingNumber(numbers.getString(1)));
            }
        }
        try (Statement statement = context.getConnection().createStatement()) {
            statement.execute("CREATE SEQUENCE commande_numero_seq START WITH " + (highest + 1));
        }
    }

    /** 42 pour CMD-2026-000042, 0 pour un numero sans chiffres a la fin. */
    static long trailingNumber(String orderNumber) {
        String digits = orderNumber == null ? "" : orderNumber.replaceAll("^.*?(\\d+)$", "$1");
        return digits.matches("\\d+") ? Long.parseLong(digits) : 0;
    }
}
