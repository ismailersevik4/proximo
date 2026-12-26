package fr.proximo.app.mesh

import fr.proximo.app.core.Crypto

/**
 * Se retrouver par le Wi-Fi, sans Bluetooth. Chaque téléphone a une clé de rendez-vous, donnée à ses contacts (chiffrée) quand
 * ils sont reliés. Bluetooth éteint ou bloqué, il ouvre un petit Wi-Fi dont le nom et le mot de passe viennent de cette clé :
 * ses contacts savent le reconnaître et le rejoindre sans que personne n'ait rien à accepter. Ensuite, comme partout,
 * chacun prouve son identité avant le moindre message. Pour un inconnu, ce nom ne veut rien dire.
 *
 * Il y a deux noms par clé : le second dit « j'ai quelque chose à donner », pour qu'un contact vienne même s'il n'a rien à envoyer.
 */
object Rendezvous {
    const val PORT = 47475
    private const val ABC = "abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    private fun word(key: ByteArray, what: String, n: Int): String { val b = Crypto.sha256("proximo-rdv-v1|$what|".toByteArray(), key); return String(CharArray(n) { ABC[(b[it].toInt() and 0xff) % ABC.length] }) }
    /** Nom du petit Wi-Fi (même forme que les autres : « DIRECT-xx-Px… »). */
    fun name(key: ByteArray, gives: Boolean): String { val w = word(key, if (gives) "nom1" else "nom0", 12); return "DIRECT-${w.take(2)}-Px${w.drop(2)}" }
    fun pass(key: ByteArray): String = word(key, "passe", 24)

    /** Un contact pas relié en ce moment. [seenAgo] : dernière fois qu'on l'a eu, en ms. [spot] : son petit Wi-Fi est visible (vrai : il a quelque chose à donner). */
    class Friend(val id: String, val wants: Boolean, val seenAgo: Long, val spot: Boolean?, val forced: Boolean = false, val due: Boolean = true, /** Temps depuis la dernière rencontre par ce moyen. */ val metAgo: Long = Long.MAX_VALUE)
    /** Où en est ce téléphone. [balise] : âge de mon petit Wi-Fi ouvert, null s'il ne l'est pas. */
    class State(val me: String, val btOff: Boolean, val btOffFor: Long, val canScan: Boolean, val saver: Boolean, val front: Boolean, val balise: Long?, val baliseGives: Boolean, val baliseForced: Boolean)

    private const val MIN = 60_000L
    private fun lately(f: Friend) = f.seenAgo < 120 * MIN

    /** Le contact à rejoindre maintenant, ou null. Le second élément : à l'aveugle (son Wi-Fi n'a pas été vu). */
    fun join(s: State, l: List<Friend>): Pair<Friend, Boolean>? {
        val seen = l.filter { it.spot != null && it.due && (it.forced || it.wants || (it.spot && it.metAgo > 2 * MIN) || it.metAgo > 30 * MIN) }
            // Deux petits Wi-Fi face à face : le plus grand identifiant va chez l'autre ; s'il n'y arrive pas, l'autre vient au bout de 45 s.
            .filter { s.balise == null || s.me > it.id || s.balise > 45_000 }
        seen.sortedWith(compareByDescending<Friend> { it.forced }.thenByDescending { it.wants }.thenByDescending { it.spot == true }).firstOrNull()?.let { return it to false }
        // Android ne laisse pas toujours voir les Wi-Fi autour (localisation éteinte, appli en arrière-plan) : on essaie alors directement.
        if (s.canScan || (s.balise != null && s.balise < 40_000)) return null
        return l.filter { it.due && (it.forced || (it.wants && lately(it))) }.minByOrNull { it.seenAgo }?.let { it to true }
    }
    /** Faut-il tenir mon petit Wi-Fi ouvert ? [t] : heure, pour l'ouvrir par moments quand rien ne presse. */
    fun host(s: State, l: List<Friend>, t: Long): Boolean = when {
        s.baliseForced -> true
        !s.btOff || l.isEmpty() -> false
        l.any { it.wants && lately(it) } || (s.front && !s.saver) || (!s.saver && s.btOffFor < 15 * MIN) -> true
        // Rien d'urgent : ouvert 40 s sur 2 min (sur 4 min en économie de batterie).
        else -> t % (if (s.saver) 240_000L else 120_000L) < 40_000L
    }
    /** Temps à laisser entre deux recherches des Wi-Fi autour (null : ne rien demander, seulement lire ce qu'Android a déjà vu). */
    fun scanEvery(s: State, l: List<Friend>): Long? {
        val base = when {
            l.any { it.forced || (it.wants && lately(it)) } -> 32_000L
            s.btOff && l.any { lately(it) } -> 45_000L
            l.any { it.seenAgo < 30 * MIN } -> MIN
            l.any { it.wants || it.seenAgo < 24 * 60 * MIN } -> 5 * MIN
            else -> return null
        }
        return if (s.saver) base * 3 else base
    }
}
