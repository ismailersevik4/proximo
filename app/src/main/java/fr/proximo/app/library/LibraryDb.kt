package fr.proximo.app.library

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * Une fiche du réseau (signée) : un fichier partagé, une décision de modération ou un signalement.
 * kind : "item" (fichier), "mod" (décision du super admin ou d'un modérateur), "rep" (signalement).
 * subject : identifiant du contenu (fichier, signalement) ou du téléphone visé (blocage, modérateur).
 */
data class LibRecord(val id: String, val kind: String, val subject: String, val author: String, val time: Long, val json: String,
    /** Portée d'un fichier (« all », « c », « p ») ; vide pour les autres fiches. */
    val scope: String = "")

/** Une fiche sans son contenu (pour choisir quoi envoyer à un voisin sans tout charger). */
data class LibRecordHead(val id: String, val kind: String, val subject: String, val author: String, val scope: String)

/** Ce que ce téléphone a d'un fichier : son original partagé (uri) ou sa copie reçue (path), et les morceaux déjà là. */
data class LibLocal(
    val cid: String,
    /** Fichier reçu ou en cours de réception (stockage de l'appli). */
    val path: String?,
    /** Mon fichier d'origine (je l'ai ajouté moi-même) : on le lit là où il est, sans le recopier. */
    val uri: String?,
    val size: Long,
    val pieces: Int,
    val bits: ByteArray,
    val complete: Boolean,
    val added: Long,
    /** Réception en pause (l'utilisateur l'a arrêtée). */
    val paused: Boolean,
) {
    val own: Boolean get() = uri != null
    fun has(i: Int): Boolean = complete || (i in 0 until pieces && (bits.getOrNull(i / 8)?.toInt() ?: 0) and (1 shl (i % 8)) != 0)
    fun count(): Int = if (complete) pieces else (0 until pieces).count { has(it) }
}

/** Base à part de la Bibliothèque (library.db) : la messagerie et sa base ne changent pas. */
class LibraryDb private constructor(ctx: Context) : SQLiteOpenHelper(ctx, "library.db", null, 4) {
    val changes = MutableStateFlow(0L)
    fun bump() { changes.update { it + 1 } }
    /** Change seulement quand les fiches changent (pas à chaque fichier reçu) : les caches du catalogue s'appuient dessus. */
    private val tick = java.util.concurrent.atomic.AtomicLong()
    val recordTick: Long get() = tick.get()
    private fun bumpRecords() { tick.incrementAndGet(); bump() }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE records(id TEXT PRIMARY KEY, kind TEXT, subject TEXT, author TEXT, t INTEGER, json TEXT, scope TEXT DEFAULT '')")
        db.execSQL("CREATE INDEX idx_rec_kind ON records(kind, subject)")
        db.execSQL("CREATE TABLE local(cid TEXT PRIMARY KEY, path TEXT, uri TEXT, size INTEGER, pieces INTEGER, bits BLOB, complete INTEGER, added INTEGER, paused INTEGER DEFAULT 0)")
        db.execSQL("CREATE TABLE follows(author TEXT PRIMARY KEY, t INTEGER)")
        db.execSQL(CHATFILES); db.execSQL(CARRY); db.execSQL(RECEIPTS)
    }
    override fun onUpgrade(db: SQLiteDatabase, o: Int, n: Int) {
        if (o < 2) db.execSQL("CREATE TABLE IF NOT EXISTS follows(author TEXT PRIMARY KEY, t INTEGER)")
        if (o < 3) db.execSQL(CHATFILES)
        if (o < 4) { db.execSQL(CARRY); db.execSQL(RECEIPTS) }
    }

    // ---------- fichiers portés pour les autres ----------
    fun carries(): List<Carry> = q("SELECT cid, size, psize, root, lroot, dones, hop, budget, until, since, state, given, moveto FROM carry") { c ->
        fun set(i: Int) = (c.getString(i) ?: "").split(',').filter { it.isNotEmpty() }
        Carry(c.getString(0), c.getLong(1), c.getInt(2), c.getString(3), c.getString(4), set(5), c.getInt(6), c.getInt(7), c.getLong(8), c.getLong(9), c.getInt(10), set(11).toSet(), c.getString(12) ?: "")
    }
    fun saveCarry(c: Carry) {
        val cv = ContentValues().apply {
            put("cid", c.cid); put("size", c.size); put("psize", c.pieceSize); put("root", c.root); put("lroot", c.lroot); put("dones", c.dones.joinToString(",")); put("hop", c.hop); put("budget", c.budget)
            put("until", c.until); put("since", c.since); put("state", c.state); put("given", c.given.joinToString(",")); put("moveto", c.moveTo)
        }
        writableDatabase.insertWithOnConflict("carry", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }
    fun removeCarry(cid: String) { writableDatabase.delete("carry", "cid=?", arrayOf(cid)) }
    /** Reçus connus, du plus récent au plus ancien (3 000 au plus, 10 jours). */
    fun receipts(): List<Pair<String, ByteArray>> = q("SELECT cid, r FROM receipts ORDER BY t DESC") { it.getString(0) to it.getBlob(1) }
    fun saveReceipt(cid: String, r: ByteArray) {
        val now = System.currentTimeMillis()
        writableDatabase.execSQL("INSERT INTO receipts VALUES(?,?,?)", arrayOf<Any>(cid, r, now))
        writableDatabase.execSQL("DELETE FROM receipts WHERE t<? OR rowid NOT IN (SELECT rowid FROM receipts ORDER BY t DESC LIMIT 3000)", arrayOf<Any>(now - 10L * 24 * 3600_000))
    }

    // ---------- fichiers joints aux discussions ----------
    fun chatFiles(): List<ChatFile> = q("SELECT cid, mid, chat, mine, name, mime, size, psize, pieces, ckey, secs, thumb, inl, author, aname, added, got FROM chatfiles") { c ->
        ChatFile(c.getString(0), c.getString(1), c.getString(2), c.getInt(3) == 1, c.getString(4), c.getString(5), c.getLong(6), c.getInt(7), c.getInt(8), fr.proximo.app.core.B64.dec(c.getString(9)), c.getInt(10), c.getBlob(11),
            c.getInt(12) == 1, c.getString(13), c.getString(14) ?: "", c.getLong(15), (c.getString(16) ?: "").split(',').filter { it.isNotEmpty() }.toSet())
    }
    fun saveChatFile(f: ChatFile) {
        val cv = ContentValues().apply {
            put("cid", f.cid); put("mid", f.mid); put("chat", f.chat); put("mine", if (f.mine) 1 else 0); put("name", f.name); put("mime", f.mime); put("size", f.size); put("psize", f.pieceSize); put("pieces", f.pieces)
            put("ckey", fr.proximo.app.core.B64.enc(f.key)); put("secs", f.secs); put("thumb", f.thumb); put("inl", if (f.inline) 1 else 0); put("author", f.author); put("aname", f.authorName); put("added", f.added); put("got", f.got.joinToString(","))
        }
        writableDatabase.insertWithOnConflict("chatfiles", null, cv, SQLiteDatabase.CONFLICT_REPLACE); bump()
    }
    fun removeChatFile(cid: String) { writableDatabase.delete("chatfiles", "cid=?", arrayOf(cid)); bump() }

    // ---------- versions (pages, articles, commentaires) ----------
    /** (identifiant, heure) des versions d'une fiche de cet auteur. */
    fun versions(kind: String, subject: String, author: String): List<Pair<String, Long>> =
        q("SELECT id, t FROM records WHERE kind=? AND subject=? AND author=?", kind, subject, author) { it.getString(0) to it.getLong(1) }

    // ---------- abonnements aux pages ----------
    fun follows(): Set<String> = q("SELECT author FROM follows") { it.getString(0) }.toSet()
    fun setFollow(author: String, on: Boolean) {
        if (on) writableDatabase.execSQL("INSERT OR REPLACE INTO follows VALUES(?,?)", arrayOf<Any>(author, System.currentTimeMillis()))
        else writableDatabase.delete("follows", "author=?", arrayOf(author))
        bump()
    }

    // ---------- fiches ----------
    fun hasRecord(id: String): Boolean = q("SELECT 1 FROM records WHERE id=?", id) { 1 }.isNotEmpty()
    fun saveRecord(r: LibRecord): Boolean {
        val cv = ContentValues().apply { put("id", r.id); put("kind", r.kind); put("subject", r.subject); put("author", r.author); put("t", r.time); put("json", r.json); put("scope", r.scope) }
        val ok = writableDatabase.insertWithOnConflict("records", null, cv, SQLiteDatabase.CONFLICT_IGNORE) != -1L
        if (ok) bumpRecords()
        return ok
    }
    fun records(kind: String): List<LibRecord> = q("SELECT * FROM records WHERE kind=? ORDER BY t DESC", kind) { read(it) }
    fun record(id: String): LibRecord? = q("SELECT * FROM records WHERE id=?", id) { read(it) }.firstOrNull()
    fun heads(): List<LibRecordHead> = q("SELECT id, kind, subject, author, scope FROM records ORDER BY t DESC") { LibRecordHead(it.getString(0), it.getString(1), it.getString(2), it.getString(3), it.getString(4) ?: "") }
    fun json(id: String): String? = q("SELECT json FROM records WHERE id=?", id) { it.getString(0) }.firstOrNull()
    /** Taille totale de ces fiches. */
    fun jsonBytes(ids: List<String>): Long = ids.chunked(500).sumOf { c -> q("SELECT SUM(LENGTH(json)) FROM records WHERE id IN (${c.joinToString(",") { "?" }})", *c.toTypedArray()) { it.getLong(0) }.firstOrNull() ?: 0L }
    fun recordCount(): Int = q("SELECT COUNT(*) FROM records") { it.getInt(0) }.firstOrNull() ?: 0
    fun removeRecord(id: String) { if (writableDatabase.delete("records", "id=?", arrayOf(id)) > 0) bumpRecords() }
    /**
     * Signalements de plus de 60 jours retirés. Au-delà de 20 000 fiches partent, dans l'ordre : les annonces et points
     * supprimés par leur auteur (ceux dont la date de fin est passée sont déjà enlevés juste avant par le Quartier),
     * puis les signalements, puis les fiches les plus vieilles. Jamais les décisions de modération, les retraits, ni mes propres fiches.
     */
    fun purge(now: Long, myId: String = "") {
        var gone = writableDatabase.delete("records", "kind='rep' AND t<?", arrayOf((now - 60L * 24 * 3600_000).toString()))
        val n = recordCount()
        if (n > MAX_RECORDS) gone += writableDatabase.compileStatement("DELETE FROM records WHERE id IN (SELECT id FROM records WHERE kind NOT IN ('mod','del') AND author!=? " +
            "ORDER BY (kind IN ('ad','poi') AND json LIKE '%\\\"del\\\":true%') DESC, (kind='rep') DESC, t ASC LIMIT ${n - MAX_RECORDS})").use { st -> st.bindString(1, myId); st.executeUpdateDelete() }
        if (gone > 0) bumpRecords()
    }
    private fun read(c: Cursor) = LibRecord(c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getLong(4), c.getString(5), c.getString(6) ?: "")

    // ---------- fichiers sur ce téléphone ----------
    fun locals(): List<LibLocal> = q("SELECT * FROM local ORDER BY added DESC") { readLocal(it) }
    fun local(cid: String): LibLocal? = q("SELECT * FROM local WHERE cid=?", cid) { readLocal(it) }.firstOrNull()
    fun saveLocal(l: LibLocal) {
        val cv = ContentValues().apply {
            put("cid", l.cid); put("path", l.path); put("uri", l.uri); put("size", l.size); put("pieces", l.pieces); put("bits", l.bits)
            put("complete", if (l.complete) 1 else 0); put("added", l.added); put("paused", if (l.paused) 1 else 0)
        }
        writableDatabase.insertWithOnConflict("local", null, cv, SQLiteDatabase.CONFLICT_REPLACE); bump()
    }
    /** Sauvegarde des morceaux reçus sans prévenir l'écran à chaque morceau (la progression passe par un autre canal). */
    fun saveBits(cid: String, bits: ByteArray) { writableDatabase.execSQL("UPDATE local SET bits=? WHERE cid=?", arrayOf<Any>(bits, cid)) }
    fun removeLocal(cid: String) { writableDatabase.delete("local", "cid=?", arrayOf(cid)); bump() }
    private fun readLocal(c: Cursor) = LibLocal(c.getString(0), c.getString(1), c.getString(2), c.getLong(3), c.getInt(4), c.getBlob(5) ?: ByteArray(0), c.getInt(6) == 1, c.getLong(7), c.getInt(8) == 1)

    private fun <T> q(sql: String, vararg args: String, read: (Cursor) -> T): List<T> {
        val out = ArrayList<T>()
        readableDatabase.rawQuery(sql, args).use { c -> while (c.moveToNext()) out.add(read(c)) }
        return out
    }

    companion object {
        const val MAX_RECORDS = 20_000
        private const val CARRY = "CREATE TABLE IF NOT EXISTS carry(cid TEXT PRIMARY KEY, size INTEGER, psize INTEGER, root TEXT, lroot TEXT, dones TEXT, hop INTEGER, budget INTEGER, until INTEGER, since INTEGER, state INTEGER, given TEXT, moveto TEXT)"
        private const val RECEIPTS = "CREATE TABLE IF NOT EXISTS receipts(cid TEXT, r BLOB, t INTEGER)"
        private const val CHATFILES = "CREATE TABLE IF NOT EXISTS chatfiles(cid TEXT PRIMARY KEY, mid TEXT, chat TEXT, mine INTEGER, name TEXT, mime TEXT, size INTEGER, psize INTEGER, pieces INTEGER, ckey TEXT, secs INTEGER, thumb BLOB, inl INTEGER, author TEXT, aname TEXT, added INTEGER, got TEXT)"
        @Volatile private var inst: LibraryDb? = null
        fun get(ctx: Context): LibraryDb = inst ?: synchronized(this) { inst ?: LibraryDb(ctx.applicationContext).also { inst = it } }
    }
}
