package fr.proximo.app.mesh

/** Ce qu'un moyen de transport (Bluetooth, Wi-Fi) rapporte au cœur du maillage. */
interface TransportListener {
    /** Un voisin est visible (annonce reçue ou liaison établie). rssi = 0 si inconnu. */
    fun onPeerSeen(peerId: String, name: String?, transport: String, rssi: Int)
    /** Un voisin n'est plus joignable par ce transport. */
    fun onPeerLost(peerId: String, transport: String)
    /** Une trame complète est arrivée d'un voisin. */
    /** proven = false : la trame vient d'une liaison dont le voisin n'a pas prouvé son identité (mise à jour seulement). */
    fun onFrame(data: ByteArray, peerId: String, transport: String, proven: Boolean = true)
    /** Le transport a changé d'état (allumé/éteint/erreur) : texte court pour l'écran. */
    fun onStatus(transport: String, enabled: Boolean, detail: String)
}

interface Transport {
    val name: String
    /** Transport à gros débit (Wi-Fi direct ou Wi-Fi de secours) : appels, vidéos et gros fichiers y passent. */
    val fast: Boolean get() = name == Modes.WIFI
    fun start()
    fun stop()
    /** Envoie une trame entière à un voisin connecté. Rend false si pas de liaison. */
    fun send(peerId: String, data: ByteArray): Boolean
    /** Voisins avec qui une liaison de données est ouverte ET qui ont prouvé leur identité. */
    fun connectedPeers(): Set<String>
    /** Voisins reliés mais sans preuve d'identité (ancienne version de Proximo) : seules les mises à jour passent. */
    fun limitedPeers(): Set<String> = emptySet()
    /** Change le mode (NORMAL / PORTEE / BATTERIE). */
    fun setMode(mode: Int)
    /** Vrai si une liaison à gros débit (prise Wi-Fi) est ouverte avec ce voisin. */
    fun hasFastLink(peerId: String): Boolean = false
    /** Vrai si une prise Wi-Fi est ouverte avec ce voisin, même sans preuve d'identité (suffit pour lui envoyer une mise à jour). */
    fun hasUpdateLink(peerId: String): Boolean = hasFastLink(peerId)
    /** Octets déjà confiés à ce transport pour ce voisin et pas encore partis (0 = tout est parti). */
    fun backlog(peerId: String): Int = 0
    /** Comme [backlog], morceaux de fichiers compris (pour un transport qui les range à part). */
    fun bulkBacklog(peerId: String): Int = backlog(peerId)
    /** Octets qui partiront avant une nouvelle liste de la Bibliothèque. */
    fun listBacklog(peerId: String): Int = backlog(peerId)
    /** Octets de fichiers qu'on peut confier d'avance à ce transport. */
    val bulkBudget: Int get() = 2_000_000
}

object Modes {
    const val NORMAL = 0
    const val PORTEE = 1
    const val BATTERIE = 2
    const val BLE = "ble"
    const val WIFI = "wifi"
    /** Wi-Fi ordinaire : la même box, ou le partage de connexion d'un des téléphones. */
    const val LAN = "lan"
}
