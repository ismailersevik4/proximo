package fr.proximo.app.game

/** Une question : la bonne réponse est toujours la première de la liste (elles sont mélangées à l'affichage). */
data class QuizQ(val cat: String, val q: String, val answers: List<String>)

/**
 * Questions du quiz, hors ligne. Les questions de secours suivent les consignes officielles françaises
 * (numéros d'urgence, gestes de premiers secours, signal national d'alerte).
 */
object QuizBank {
    val CATEGORIES = listOf("melange" to "Mélange", "culture" to "Culture générale", "geo" to "Géographie", "sciences" to "Sciences et nature", "secours" to "Survie et premiers secours", "enfants" to "Pour les enfants")
    fun categoryLabel(c: String) = CATEGORIES.firstOrNull { it.first == c }?.second ?: "Mélange"

    private fun q(cat: String, q: String, vararg a: String) = QuizQ(cat, q, a.toList())

    val ALL: List<QuizQ> = listOf(
        // ---------- Culture générale ----------
        q("culture", "Qui a peint la Joconde ?", "Léonard de Vinci", "Michel-Ange", "Raphaël", "Botticelli"),
        q("culture", "En quelle année l'homme a-t-il marché sur la Lune pour la première fois ?", "1969", "1965", "1972", "1959"),
        q("culture", "Combien de joueurs d'une équipe de football sont sur le terrain ?", "11", "10", "9", "12"),
        q("culture", "Qui a écrit « Les Misérables » ?", "Victor Hugo", "Émile Zola", "Alexandre Dumas", "Honoré de Balzac"),
        q("culture", "Combien de jours compte une année bissextile ?", "366", "365", "364", "367"),
        q("culture", "Quelle est la monnaie du Japon ?", "Le yen", "Le won", "Le yuan", "La roupie"),
        q("culture", "Combien de touches a un piano classique ?", "88", "76", "64", "100"),
        q("culture", "Qui a écrit « Le Petit Prince » ?", "Antoine de Saint-Exupéry", "Jules Verne", "Albert Camus", "Marcel Pagnol"),
        q("culture", "Combien de couleurs compte-t-on traditionnellement dans un arc-en-ciel ?", "7", "5", "6", "8"),
        q("culture", "Quelle langue parle-t-on le plus au Brésil ?", "Le portugais", "L'espagnol", "L'anglais", "Le français"),
        q("culture", "Combien de côtés a un hexagone ?", "6", "5", "7", "8"),
        q("culture", "Dans quel pays se trouvent les pyramides de Gizeh ?", "L'Égypte", "Le Mexique", "Le Soudan", "La Jordanie"),
        q("culture", "Combien de minutes y a-t-il dans une journée ?", "1 440", "1 200", "1 600", "2 400"),
        q("culture", "Que fête-t-on en France le 14 juillet ?", "La fête nationale", "L'Armistice", "La fête du Travail", "La Toussaint"),
        q("culture", "Combien de dames chaque joueur a-t-il au tavla ?", "15", "12", "16", "20"),
        q("culture", "Quelle ville est surnommée « la Ville Lumière » ?", "Paris", "Lyon", "Rome", "Londres"),
        q("culture", "Combien de temps dure un match de football, sans les prolongations ?", "90 minutes", "80 minutes", "100 minutes", "120 minutes"),
        q("culture", "Quel animal est un symbole de la France ?", "Le coq", "L'aigle", "Le lion", "L'ours"),
        q("culture", "Quel est le plus long fleuve de France ?", "La Loire", "La Seine", "Le Rhône", "La Garonne"),
        q("culture", "Combien de tuiles compte un jeu d'Okey ?", "106", "104", "96", "112"),
        q("culture", "Combien de cases compte un échiquier ?", "64", "49", "81", "100"),
        q("culture", "Combien d'années dure un siècle ?", "100", "10", "50", "1 000"),

        // ---------- Géographie ----------
        q("geo", "Quelle est la capitale de l'Australie ?", "Canberra", "Sydney", "Melbourne", "Perth"),
        q("geo", "Quelle est la capitale du Canada ?", "Ottawa", "Toronto", "Montréal", "Vancouver"),
        q("geo", "Quelle est la capitale de la Turquie ?", "Ankara", "Istanbul", "Izmir", "Bursa"),
        q("geo", "Quelle est la plus haute montagne des Alpes ?", "Le mont Blanc", "Le Cervin", "Le mont Rose", "Le Grand Paradis"),
        q("geo", "Quelle est la plus haute montagne du monde ?", "L'Everest", "Le K2", "Le Kilimandjaro", "Le mont Blanc"),
        q("geo", "Quel est le plus grand désert chaud du monde ?", "Le Sahara", "Le désert de Gobi", "Le Kalahari", "L'Atacama"),
        q("geo", "Quelle rivière rejoint le Rhône à Lyon ?", "La Saône", "La Loire", "La Seine", "La Garonne"),
        q("geo", "Dans quel pays se trouve Istanbul ?", "La Turquie", "La Grèce", "La Bulgarie", "L'Iran"),
        q("geo", "Quel est le plus grand pays du monde par la superficie ?", "La Russie", "Le Canada", "La Chine", "Les États-Unis"),
        q("geo", "Quel pays a la forme d'une botte ?", "L'Italie", "Le Portugal", "La Grèce", "La Croatie"),
        q("geo", "Quelle mer sépare l'Europe de l'Afrique ?", "La Méditerranée", "La mer Noire", "La mer du Nord", "La mer Rouge"),
        q("geo", "Quelle est la capitale de l'Espagne ?", "Madrid", "Barcelone", "Séville", "Valence"),
        q("geo", "Quelle est la capitale du Maroc ?", "Rabat", "Casablanca", "Marrakech", "Fès"),
        q("geo", "Quelle est la capitale de l'Algérie ?", "Alger", "Oran", "Constantine", "Annaba"),
        q("geo", "Quel est le plus long fleuve d'Afrique ?", "Le Nil", "Le Congo", "Le Niger", "Le Zambèze"),
        q("geo", "Dans quel océan se trouve Madagascar ?", "L'océan Indien", "L'océan Atlantique", "L'océan Pacifique", "L'océan Arctique"),
        q("geo", "Avec combien de pays la France métropolitaine a-t-elle une frontière terrestre ?", "8", "6", "7", "9"),
        q("geo", "Quel est le plus grand pays d'Afrique par la superficie ?", "L'Algérie", "La RD Congo", "Le Soudan", "La Libye"),
        q("geo", "Dans quel pays se trouve le mont Ararat ?", "La Turquie", "L'Arménie", "L'Iran", "La Géorgie"),
        q("geo", "Quelle est la capitale de l'Allemagne ?", "Berlin", "Munich", "Hambourg", "Francfort"),
        q("geo", "Quelle ville est traversée par le Bosphore ?", "Istanbul", "Ankara", "Athènes", "Le Caire"),
        q("geo", "Quel est le plus grand océan ?", "L'océan Pacifique", "L'océan Atlantique", "L'océan Indien", "L'océan Arctique"),

        // ---------- Sciences et nature ----------
        q("sciences", "Quelle est la planète la plus proche du Soleil ?", "Mercure", "Vénus", "Mars", "La Terre"),
        q("sciences", "Quelle est la formule chimique de l'eau ?", "H₂O", "CO₂", "O₂", "NaCl"),
        q("sciences", "Combien d'os compte le squelette d'un adulte ?", "206", "186", "226", "256"),
        q("sciences", "À quelle température l'eau bout-elle au niveau de la mer ?", "100 °C", "90 °C", "80 °C", "120 °C"),
        q("sciences", "Quel gaz les plantes absorbent-elles pour la photosynthèse ?", "Le dioxyde de carbone", "L'oxygène", "L'azote", "L'hélium"),
        q("sciences", "Quel est le plus grand animal du monde ?", "La baleine bleue", "L'éléphant d'Afrique", "Le cachalot", "La girafe"),
        q("sciences", "Combien de pattes a une araignée ?", "8", "6", "10", "12"),
        q("sciences", "Combien de pattes a un insecte ?", "6", "4", "8", "10"),
        q("sciences", "Quelle planète est surnommée la planète rouge ?", "Mars", "Jupiter", "Vénus", "Saturne"),
        q("sciences", "À quelle température l'eau gèle-t-elle ?", "0 °C", "−10 °C", "4 °C", "10 °C"),
        q("sciences", "Quelle est environ la vitesse de la lumière ?", "300 000 km par seconde", "30 000 km par seconde", "3 000 km par seconde", "3 millions de km par seconde"),
        q("sciences", "Quel est l'animal terrestre le plus rapide ?", "Le guépard", "Le lion", "L'antilope", "Le cheval"),
        q("sciences", "Combien de dents a un adulte avec une dentition complète ?", "32", "28", "30", "36"),
        q("sciences", "Quel métal est liquide à température ambiante ?", "Le mercure", "Le plomb", "L'étain", "L'aluminium"),
        q("sciences", "Combien de temps met la Terre pour faire le tour du Soleil ?", "Environ 365 jours", "Environ 30 jours", "24 heures", "Environ 10 ans"),
        q("sciences", "Quel est le symbole chimique du fer ?", "Fe", "Fr", "F", "Ir"),
        q("sciences", "Quelle est la plus grande planète du système solaire ?", "Jupiter", "Saturne", "Neptune", "La Terre"),
        q("sciences", "Comment appelle-t-on un arbre qui perd ses feuilles en hiver ?", "Un arbre à feuilles caduques", "Un arbre à feuilles persistantes", "Un résineux", "Un arbre épineux"),
        q("sciences", "Quel est le gaz le plus présent dans l'air que l'on respire ?", "L'azote", "L'oxygène", "Le dioxyde de carbone", "L'argon"),
        q("sciences", "Quel organe pompe le sang dans le corps ?", "Le cœur", "Le foie", "Les poumons", "L'estomac"),

        // ---------- Survie et premiers secours (France) ----------
        q("secours", "Quel est le numéro d'urgence européen, valable dans toute l'Union européenne ?", "112", "115", "911", "118"),
        q("secours", "Quel numéro appeler pour le SAMU en France ?", "15", "17", "18", "115"),
        q("secours", "Quel numéro appeler pour les pompiers en France ?", "18", "15", "17", "112 seulement"),
        q("secours", "Quel numéro appeler pour la police ou la gendarmerie en France ?", "17", "15", "18", "119"),
        q("secours", "Quel numéro d'urgence, par SMS, est destiné aux personnes sourdes ou malentendantes ?", "114", "115", "119", "116"),
        q("secours", "Une personne est inconsciente mais respire normalement. Dans quelle position la met-on ?", "En position latérale de sécurité", "Assise", "Debout", "Sur le ventre, bras le long du corps"),
        q("secours", "Une personne est inconsciente et ne respire pas. Après avoir appelé les secours, que fait-on ?", "Un massage cardiaque", "On lui donne à boire", "On la secoue fort", "On attend sans rien faire"),
        q("secours", "Au massage cardiaque d'un adulte, à quel rythme appuie-t-on ?", "100 à 120 fois par minute", "30 à 40 fois par minute", "60 à 80 fois par minute", "150 à 180 fois par minute"),
        q("secours", "Que faire d'abord sur une brûlure simple ?", "La refroidir à l'eau tempérée pendant une dizaine de minutes", "Mettre du beurre", "Mettre de la glace directement dessus", "Percer les cloques"),
        q("secours", "Une plaie saigne beaucoup. Que fait-on ?", "On appuie fort directement sur la plaie", "On la laisse à l'air libre", "On met de la glace et on attend", "On fait boire la personne"),
        q("secours", "Le signal national d'alerte (sirène) est un son montant et descendant. Combien de temps dure chaque cycle ?", "1 minute 41 secondes, 3 fois", "30 secondes, 2 fois", "5 minutes sans arrêt", "10 secondes, 10 fois"),
        q("secours", "Quel son annonce la fin de l'alerte ?", "Un son continu de 30 secondes", "Un son montant et descendant de 3 minutes", "Trois coups courts", "Aucun son"),
        q("secours", "Pendant une alerte, que faut-il faire ?", "Se mettre à l'abri dans un bâtiment et écouter la radio", "Aller chercher les enfants à l'école", "Sortir regarder ce qui se passe", "Téléphoner à toute sa famille"),
        q("secours", "Un adulte s'étouffe et ne peut plus parler ni tousser. Que fait-on ?", "Des claques dans le dos, puis des compressions sur le ventre", "On lui donne à boire", "On l'allonge et on attend", "On lui fait lever les bras"),
        q("secours", "Qui a le droit d'utiliser un défibrillateur automatisé externe (DAE) en France ?", "Tout le monde", "Les médecins seulement", "Les pompiers seulement", "Les infirmiers seulement"),
        q("secours", "Pendant un séisme, si on est à l'intérieur, que faut-il faire ?", "S'abriter sous un meuble solide, loin des fenêtres", "Sortir en courant tout de suite", "Prendre l'ascenseur", "Se mettre près des fenêtres"),
        q("secours", "Pendant une inondation, que faut-il éviter absolument ?", "Prendre la voiture dans une zone inondée", "Monter à l'étage", "Couper le gaz et l'électricité", "Écouter la radio"),
        q("secours", "Pour rendre une eau douteuse buvable, combien de temps la faire bouillir au minimum ?", "Au moins 1 minute à gros bouillons", "Quelques secondes", "Jusqu'à ce qu'elle soit tiède", "Ce n'est pas utile"),
        q("secours", "Pendant une coupure de courant, comment garder un congélateur froid le plus longtemps ?", "Le garder fermé", "L'ouvrir souvent pour vérifier", "Le débrancher", "Y mettre de l'eau chaude"),
        q("secours", "Quel nœud fait une boucle fixe qui ne glisse pas ?", "Le nœud de chaise", "Le nœud plat", "La demi-clé", "Le nœud coulant"),

        // ---------- Pour les enfants ----------
        q("enfants", "Combien de pattes a un chat ?", "4", "2", "6", "8"),
        q("enfants", "Quel animal fait « meuh » ?", "La vache", "Le cochon", "Le mouton", "Le chien"),
        q("enfants", "De quelle couleur est une banane mûre ?", "Jaune", "Bleue", "Rouge", "Violette"),
        q("enfants", "Combien font 2 + 3 ?", "5", "4", "6", "7"),
        q("enfants", "Quel animal a une trompe ?", "L'éléphant", "La girafe", "Le zèbre", "Le lion"),
        q("enfants", "Combien y a-t-il de jours dans une semaine ?", "7", "5", "6", "10"),
        q("enfants", "Que fabriquent les abeilles ?", "Du miel", "Du lait", "Du pain", "Du chocolat"),
        q("enfants", "Quelle saison vient après l'hiver ?", "Le printemps", "L'été", "L'automne", "L'hiver encore"),
        q("enfants", "Combien font 10 − 4 ?", "6", "5", "7", "14"),
        q("enfants", "Où vit un poisson ?", "Dans l'eau", "Dans un arbre", "Dans le désert", "Dans un terrier"),
        q("enfants", "Comment s'appelle le petit de la vache ?", "Le veau", "Le poulain", "L'agneau", "Le chaton"),
        q("enfants", "Combien de doigts y a-t-il sur une main ?", "5", "4", "6", "10"),
        q("enfants", "Quel légume orange les lapins adorent-ils ?", "La carotte", "La tomate", "Le poireau", "Le radis"),
        q("enfants", "Combien font 3 × 3 ?", "9", "6", "12", "33"),
        q("enfants", "Combien y a-t-il de mois dans une année ?", "12", "10", "7", "52"),
        q("enfants", "Quelle forme a 3 côtés ?", "Le triangle", "Le carré", "Le cercle", "Le rectangle"),
        q("enfants", "Quel animal pond des œufs ?", "La poule", "Le chien", "Le chat", "La vache"),
        q("enfants", "Qu'utilise-t-on pour se protéger de la pluie ?", "Un parapluie", "Des lunettes de soleil", "Un ventilateur", "Une écharpe"),
        q("enfants", "Comment s'appelle le petit du mouton ?", "L'agneau", "Le veau", "Le poussin", "Le chiot"),
        q("enfants", "De quelle couleur est le ciel par beau temps ?", "Bleu", "Vert", "Rouge", "Marron"),
    )

    /** Les questions d'une partie : les mêmes pour tous les joueurs (même graine), dans le même ordre. */
    fun pick(cat: String, seed: Long, count: Int): List<QuizQ> {
        val pool = if (cat == "melange") ALL else ALL.filter { it.cat == cat }
        return pool.shuffled(java.util.Random(seed)).take(count.coerceAtMost(pool.size))
    }
    /** Réponses mélangées (les mêmes pour tous) ; rend aussi l'index de la bonne. */
    fun shuffled(q: QuizQ, seed: Long, index: Int): Pair<List<String>, Int> {
        val order = q.answers.indices.shuffled(java.util.Random(seed * 31 + index))
        return order.map { q.answers[it] } to order.indexOf(0)
    }
}
