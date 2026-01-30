package pharmacie.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.math.BigDecimal;
import java.util.NoSuchElementException;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import pharmacie.dao.DispensaireRepository;
import pharmacie.dao.MedicamentRepository;
import pharmacie.dao.LigneRepository;
import pharmacie.dao.CommandeRepository;
import pharmacie.entity.Commande;
import pharmacie.entity.Ligne;

import jakarta.validation.ConstraintViolationException;

import java.time.LocalDate;
import java.util.List;

@SpringBootTest
@Transactional // rollback after each test
 // Ce test est basé sur le jeu de données dans "test_data.sql"
class CreationCommandeTest {
    private static final String ID_PETIT_CLIENT = "0COM";
    private static final String ID_GROS_CLIENT = "2COM";
    private static final BigDecimal REMISE_POUR_GROS_CLIENT = new BigDecimal("0.15");

    @Autowired
    private CommandeService service;
    @Autowired
    private DispensaireRepository daoClient;

    // Repositories supplémentaires nécessaires pour les tests métier
    @Autowired
    private MedicamentRepository medicamentDao;
    @Autowired
    private LigneRepository ligneDao;
    @Autowired
    private CommandeRepository commandeDao;

    // Constantes présentes dans test_data.sql
    private static final int NUM_CMD_ENVOYEE = 99999;
    private static final int NUM_CMD_NON_ENVOYEE = 99998;
    private static final int MED_97 = 97; // indisponible
    private static final int MED_98 = 98; // en commande / stock limité
    private static final int MED_99 = 99; // disponible
    private static final String DISP_2COM = "2COM";

    @Test
    void testCreerCommandePourGrosClient() {
        var commande = service.creerCommande(ID_GROS_CLIENT);
        assertNotNull(commande.getNumero(), "On doit avoir la clé de la commande");
        assertEquals(REMISE_POUR_GROS_CLIENT, commande.getRemise(),
            "Une remise de 15% doit être appliquée pour les gros clients");
    }

    @Test
    void testCreerCommandePourPetitClient() {
        var commande = service.creerCommande(ID_PETIT_CLIENT);
        assertNotNull(commande.getNumero());
        assertEquals(BigDecimal.ZERO, commande.getRemise(),
            "Aucune remise ne doit être appliquée pour les petits clients");
    }

    @Test
    void testCreerCommandeInitialiseAdresseLivraison() {
        var commande = service.creerCommande(ID_PETIT_CLIENT);
        var client = daoClient.findById(ID_PETIT_CLIENT).orElseThrow();
        assertEquals(client.getAdresse(), commande.getAdresseLivraison(),
            "On doit recopier l'adresse du client dans l'adresse de livraison");
    }

    @Test
    void testCreerCommandePourClientInexistant() {
        assertThrows(NoSuchElementException.class, () -> service.creerCommande("INEXISTANT"));
    }

    @Test
    void testCreerCommandeAvecCodeNull() {
        assertThrows(org.springframework.dao.InvalidDataAccessApiUsageException.class, () -> service.creerCommande(null));
    }

    // --- Tests métier pour ajouter/supprimer lignes et expédition ---

    @Test
    void testAjouterLigne_creeNouvelleLigneEtMetAJourMedicament() {
        var medBefore = medicamentDao.findById(MED_99).orElseThrow();
        int unitesCommandeesBefore = medBefore.getUnitesCommandees();

        Ligne ligne = service.ajouterLigne(NUM_CMD_NON_ENVOYEE, MED_99, 10);
        assertNotNull(ligne.getId(), "La ligne doit être persistée et avoir un id");
        assertEquals(10, ligne.getQuantite().intValue());

        var medAfter = medicamentDao.findById(MED_99).orElseThrow();
        assertEquals(unitesCommandeesBefore + 10, medAfter.getUnitesCommandees());

        var found = ligneDao.findByCommandeNumero(NUM_CMD_NON_ENVOYEE).stream()
            .filter(l -> l.getMedicament().getReference().equals(MED_99))
            .findFirst();
        assertTrue(found.isPresent(), "La ligne doit exister dans la commande");
    }

    @Test
    void testAjouterLigne_sommeSiMedicamentDejaPresentDansCommande() {
        // commande 99998 contient déjà une ligne pour MED_98
        var medBefore = medicamentDao.findById(MED_98).orElseThrow();
        int unitesCommandeesBefore = medBefore.getUnitesCommandees();

        // Récupérer la quantité existante dans la commande
        var existing = ligneDao.findByCommandeNumero(NUM_CMD_NON_ENVOYEE).stream()
            .filter(l -> l.getMedicament().getReference().equals(MED_98))
            .findFirst().orElseThrow();
        int quantiteExistante = existing.getQuantite();

        Ligne result = service.ajouterLigne(NUM_CMD_NON_ENVOYEE, MED_98, 4);
        // La quantité doit être additionnée
        var updated = ligneDao.findById(result.getId()).orElseThrow();
        assertEquals(quantiteExistante + 4, updated.getQuantite().intValue());

        var medAfter = medicamentDao.findById(MED_98).orElseThrow();
        assertEquals(unitesCommandeesBefore + 4, medAfter.getUnitesCommandees());
    }

    @Test
    void testAjouterLigne_quantiteNonPositiveLanceConstraintViolation() {
        assertThrows(ConstraintViolationException.class, () ->
            service.ajouterLigne(NUM_CMD_NON_ENVOYEE, MED_99, 0)
        );
    }

    @Test
    void testAjouterLigne_medicamentIndisponibleLanceIllegalState() {
        assertThrows(IllegalStateException.class, () ->
            service.ajouterLigne(NUM_CMD_NON_ENVOYEE, MED_97, 1)
        );
    }

    @Test
    void testAjouterLigne_commandeAlreadySentLanceIllegalState() {
        assertThrows(IllegalStateException.class, () ->
            service.ajouterLigne(NUM_CMD_ENVOYEE, MED_99, 1)
        );
    }

    @Test
    void testAjouterLigne_pasAssezDeStockLanceIllegalState() {
        // MED_98 a un stock limité (26) et unitesCommandees initiales élevées
        assertThrows(IllegalStateException.class, () ->
            service.ajouterLigne(NUM_CMD_NON_ENVOYEE, MED_98, 10)
        );
    }

    @Test
    void testSupprimerLigne_decrementeUnitesCommandeesEtSupprimeLaLigne() {
        // Trouver une ligne existante sur la commande non envoyée
        var lines = ligneDao.findByCommandeNumero(NUM_CMD_NON_ENVOYEE);
        assertFalse(lines.isEmpty());
        Ligne toDelete = lines.get(0);

        var medBefore = medicamentDao.findById(toDelete.getMedicament().getReference()).orElseThrow();
        int unitesCommandeesBefore = medBefore.getUnitesCommandees();
        int qty = toDelete.getQuantite();

        service.supprimerLigne(toDelete.getId());

        assertFalse(ligneDao.findById(toDelete.getId()).isPresent(), "La ligne doit être supprimée");
        var medAfter = medicamentDao.findById(medBefore.getReference()).orElseThrow();
        assertEquals(unitesCommandeesBefore - qty, medAfter.getUnitesCommandees());
    }

    @Test
    void testSupprimerLigne_commandeEnvoyeeLanceIllegalState() {
        // ligne associée à la commande envoyée 99999
        var lines = ligneDao.findByCommandeNumero(NUM_CMD_ENVOYEE);
        assertFalse(lines.isEmpty());
        Ligne l = lines.get(0);
        assertThrows(IllegalStateException.class, () ->
            service.supprimerLigne(l.getId())
        );
    }

    @Test
    void testEnregistreExpedition_decrementeStockEtMarqueCommandeCommeEnvoyee() {
        // préparer une commande non envoyée (99998)
        var cmdBefore = commandeDao.findById(NUM_CMD_NON_ENVOYEE).orElseThrow();
        assertNull(cmdBefore.getEnvoyeele());

        // récupérer l'état des médicaments concernés
        List<Ligne> lignes = ligneDao.findByCommandeNumero(NUM_CMD_NON_ENVOYEE);
        assertFalse(lignes.isEmpty());

        // mémoriser quantités avant
        var mapBefore = new java.util.HashMap<Integer, Integer>();
        var stockBefore = new java.util.HashMap<Integer, Integer>();
        for (var lg : lignes) {
            var m = medicamentDao.findById(lg.getMedicament().getReference()).orElseThrow();
            mapBefore.put(m.getReference(), m.getUnitesCommandees());
            stockBefore.put(m.getReference(), m.getUnitesEnStock());
        }

        Commande updated = service.enregistreExpedition(NUM_CMD_NON_ENVOYEE);
        assertNotNull(updated.getEnvoyeele());
        assertEquals(LocalDate.now(), updated.getEnvoyeele());

        for (var lg : lignes) {
            var m = medicamentDao.findById(lg.getMedicament().getReference()).orElseThrow();
            int beforeCmd = mapBefore.get(m.getReference());
            int beforeStock = stockBefore.get(m.getReference());
            assertEquals(beforeCmd - lg.getQuantite(), m.getUnitesCommandees());
            assertEquals(beforeStock - lg.getQuantite(), m.getUnitesEnStock());
        }
    }

    @Test
    void testEnregistreExpedition_dejaEnvoyeeLanceIllegalState() {
        assertThrows(IllegalStateException.class, () ->
            service.enregistreExpedition(NUM_CMD_ENVOYEE)
        );
    }

    @Test
    void testGetCommandeEnCoursPour_retourneUniquementCommandesNonEnvoyees() {
        var list = service.getCommandeEnCoursPour(DISP_2COM);
        // Dans test_data.sql le dispensaire 2COM a une commande non envoyée (99998)
        assertTrue(list.stream().anyMatch(c -> c.getNumero().equals(NUM_CMD_NON_ENVOYEE)));
        assertTrue(list.stream().noneMatch(c -> c.getNumero().equals(NUM_CMD_ENVOYEE)));
    }

    @Test
    void testGetCommande_existeEtNonExiste() {
        var cmd = service.getCommande(NUM_CMD_NON_ENVOYEE);
        assertEquals(NUM_CMD_NON_ENVOYEE, cmd.getNumero());
        assertThrows(NoSuchElementException.class, () -> service.getCommande(-1));
    }
}


