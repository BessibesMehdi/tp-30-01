package pharmacie.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import org.springframework.lang.NonNull;
import org.springframework.stereotype.Service;
import org.springframework.validation.annotation.Validated;
import org.springframework.transaction.annotation.Transactional;

import jakarta.validation.constraints.Positive;
import lombok.extern.slf4j.Slf4j;
import pharmacie.dao.CommandeRepository;
import pharmacie.dao.DispensaireRepository;
import pharmacie.dao.LigneRepository;
import pharmacie.dao.MedicamentRepository;
import pharmacie.entity.Commande;
import pharmacie.entity.Ligne;

@Slf4j
@Service
@Validated // Les annotations de validation sont actives sur les méthodes de ce service
// (ex: @Positive)
public class CommandeService {
    // La couche "Service" utilise la couche "Accès aux données" pour effectuer les traitements
    private final CommandeRepository commandeDao;
    private final DispensaireRepository dispensaireDao;
    private final LigneRepository ligneDao;
    private final MedicamentRepository medicamentDao;

    // @Autowired
    // Spring initialisera automatiquement ces paramètres
    public CommandeService(CommandeRepository commandeDao, DispensaireRepository dispensaireDao, LigneRepository ligneDao, MedicamentRepository medicamentDao) {
        this.commandeDao = commandeDao;
        this.dispensaireDao = dispensaireDao;
        this.ligneDao = ligneDao;
        this.medicamentDao = medicamentDao;
    }

    /**
     * Service métier : Enregistre une nouvelle commande pour un dispensaire connu par sa clé
     * Règles métier :
     * - le dispensaire doit exister
     * - On initialise l'adresse de livraison avec l'adresse du dispensaire
     * - Si le dispensaire a déjà commandé plus de 100 articles, on lui offre une remise de 15%
     *
     * @param dispensaireCode la clé du dispensaire
     * @return la commande créée
     * @throws java.util.NoSuchElementException si le dispensaire n'existe pas
     */
    @Transactional
    public Commande creerCommande(@NonNull String dispensaireCode) {
        log.info("Service : Création d'une commande pour {}", dispensaireCode);
        // On vérifie que le dispensaire existe
        var dispensaire = dispensaireDao.findById(dispensaireCode).orElseThrow();
        // On crée une commande pour ce dispensaire
        var nouvelleCommande = new Commande(dispensaire);
        // On initialise l'adresse de livraison avec l'adresse du dispensaire
        nouvelleCommande.setAdresseLivraison(dispensaire.getAdresse());
        // Si le dispensaire a déjà commandé plus de 100 médicaments, on lui offre une remise de 15%
        // La requête SQL nécessaire est définie dans l'interface DispensaireRepository
        var nbArticles = dispensaireDao.nombreArticlesCommandesPar(dispensaireCode);
        if (nbArticles > 100) {
            nouvelleCommande.setRemise(new BigDecimal("0.15"));
        }
        // On enregistre la commande (génère la clé)
        commandeDao.save(nouvelleCommande);
        return nouvelleCommande;
    }

    /**
     * <pre>
     * Service métier :
     * Enregistre une nouvelle ligne de commande pour une commande connue par sa clé,
     * Incrémente la quantité totale commandée (Medicament.unitesCommandees) avec la quantite à commander
     * Règles métier :
     * - le médicament référencé doit exister et ne pas être indisponible
     * - la commande doit exister
     * - la commande ne doit pas être déjà envoyée (le champ 'envoyeele' doit être null)
     * - la quantité doit être positive
     * - La quantité en stock du médicament ne doit pas être inférieure au total des quantités commandées
     * - Si le médicament est déjà présent dans la commande, les quantités sont additionnées
     * <pre>
     *
     * @param commandeNum la clé de la commande
     * @param medicamentRef  la clé du médicament
     * @param quantite    la quantité commandée (positive)
     * @return la ligne de commande créée
     * @throws java.util.NoSuchElementException                si la commande ou le
     *                                                         médicament n'existe pas
     * @throws IllegalStateException                           si il n'y a pas assez
     *                                                         de stock, si la
     *                                                         commande a déjà été
     *                                                         envoyée, ou si le
     *                                                         médicament est
     *                                                         indisponible
     * @throws jakarta.validation.ConstraintViolationException si la quantité n'est
     *                                                         pas positive
     */
    @Transactional
    public Ligne ajouterLigne(int commandeNum, int medicamentRef, @Positive int quantite) {
        // la validation @Positive est assurée par @Validated au niveau de la classe
        var commande = commandeDao.findById(commandeNum).orElseThrow();
        if (commande.getEnvoyeele() != null) {
            throw new IllegalStateException("La commande a déjà été envoyée");
        }
        var medicament = medicamentDao.findById(medicamentRef).orElseThrow();
        if (medicament.isIndisponible()) {
            throw new IllegalStateException("Le médicament est indisponible");
        }
        // Vérifier qu'il reste assez d'unités en stock pour satisfaire la commande
        int unitesReservees = medicament.getUnitesCommandees();
        int enStock = medicament.getUnitesEnStock();
        if (enStock < unitesReservees + quantite) {
            throw new IllegalStateException("Pas assez de stock pour ce médicament");
        }

        // Si le médicament est déjà présent dans la commande, on additionne les quantités
        var optLigne = ligneDao.findByCommandeAndMedicament(commande, medicament);
        Ligne ligne;
        if (optLigne.isPresent()) {
            ligne = optLigne.get();
            ligne.setQuantite(ligne.getQuantite() + quantite);
        } else {
            ligne = new Ligne(commande, medicament, quantite);
            // ajoute la ligne à la collection de la commande pour cohérence de l'état
            commande.getLignes().add(ligne);
        }

        // Mettre à jour les unités "en commande" du médicament
        medicament.setUnitesCommandees(medicament.getUnitesCommandees() + quantite);
        medicamentDao.save(medicament);

        // Persister la ligne
        return ligneDao.save(ligne);
    }

    /**
     * <pre>
     * Service métier :
     * Supprime une ligne de commande pour une commande connue par sa clé,
     * Décrémente la quantité totale commandée (Medicament.unitesCommandees) de la quantité commandée
     * Règles métier :
     * - la commande ne doit pas être déjà envoyée (le champ 'envoyeele' doit être null)
     * <pre>
     *
     * @param id la clé de la ligne
     * @throws IllegalStateException si la commande a déjà été envoyée
     */
    @Transactional
    public void supprimerLigne(int id) {
        var ligne = ligneDao.findById(id).orElseThrow();
        var commande = ligne.getCommande();
        if (commande.getEnvoyeele() != null) {
            throw new IllegalStateException("La commande a déjà été envoyée");
        }
        var medicament = ligne.getMedicament();
        // Décrémenter les unités en commande
        medicament.setUnitesCommandees(medicament.getUnitesCommandees() - ligne.getQuantite());
        medicamentDao.save(medicament);
        // Supprimer la ligne
        ligneDao.delete(ligne);
    }

    /**
     * Service métier : Enregistre l'expédition d'une commande connue par sa clé
     * Règles métier :
     * - la commande doit exister
     * - la commande ne doit pas être déjà envoyée (le champ 'envoyeele' doit être null)
     * - On renseigne la date d'expédition (envoyeele) avec la date du jour
     * - Pour chaque médicament dans les lignes de la commande :
     * décrémente la quantité en stock (Medicament.unitesEnStock) de la quantité dans la commande
     * décrémente la quantité commandée (Medicament.unitesCommandees) de la quantité dans la commande
     *
     * @param commandeNum la clé de la commande
     * @return la commande mise à jour
     * @throws java.util.NoSuchElementException si la commande n'existe pas
     * @throws IllegalStateException            si la commande a déjà été envoyée
     */
    @Transactional
    public Commande enregistreExpedition(int commandeNum) {
        var commande = commandeDao.findById(commandeNum).orElseThrow();
        if (commande.getEnvoyeele() != null) {
            throw new IllegalStateException("La commande a déjà été envoyée");
        }

        // Vérifier la disponibilité en stock pour toutes les lignes avant d'effectuer les changements
        for (var ligne : commande.getLignes()) {
            var medicament = medicamentDao.findById(ligne.getMedicament().getReference()).orElseThrow();
            if (medicament.getUnitesEnStock() < ligne.getQuantite()) {
                throw new IllegalStateException("Pas assez de stock pour le médicament " + medicament.getReference());
            }
        }

        // Enregistrer la date d'expédition
        commande.setEnvoyeele(LocalDate.now());

        // Mettre à jour les stocks et les unités en commande pour chaque médicament
        for (var ligne : commande.getLignes()) {
            var medicament = medicamentDao.findById(ligne.getMedicament().getReference()).orElseThrow();
            medicament.setUnitesEnStock(medicament.getUnitesEnStock() - ligne.getQuantite());
            medicament.setUnitesCommandees(medicament.getUnitesCommandees() - ligne.getQuantite());
            medicamentDao.save(medicament);
        }

        commandeDao.save(commande);
        return commande;
    }

    /**
     * Service métier : Récupère une commande connue par sa clé
     *
     * @param commandeNum la clé de la commande
     * @return la commande
     * @throws java.util.NoSuchElementException si la commande n'existe pas
     */
    @Transactional
    public Commande getCommande(int commandeNum) {
        return commandeDao.findById(commandeNum).orElseThrow();
    }

    @Transactional
    public List<Commande> getCommandeEnCoursPour(String dispensaireCode) {
        return commandeDao.commandesEnCoursPour(dispensaireCode);
    }
}
