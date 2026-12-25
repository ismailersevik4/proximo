package fr.proximo.app.core

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import fr.proximo.app.game.GameDb
import fr.proximo.app.library.Carry
import fr.proximo.app.library.ChatFile
import fr.proximo.app.library.LibRecord
import fr.proximo.app.library.Library
import fr.proximo.app.library.LibraryDb
import fr.proximo.app.mesh.Frame
import fr.proximo.app.mesh.MeshCore
import fr.proximo.app.mesh.Modes
import fr.proximo.app.mesh.Transport
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import kotlin.random.Random

/** Plusieurs téléphones simulés dans le même test : chacun a ses dossiers, ses réglages et ses bases. */
class FakePhone(base: Context, val tag: String) : ContextWrapper(base) {
    private val root = Files.createTempDirectory(base.cacheDir.toPath(), "tel-$tag").toFile()
    override fun getApplicationContext(): Context = this
    override fun getFilesDir() = File(root, "files").also { it.mkdirs() }
    override fun getCacheDir() = File(root, "cache").also { it.mkdirs() }
    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = super.getSharedPreferences("$tag-${root.name}-$name", mode)
    override fun getDatabasePath(name: String) = File(root, "db/$name").also { it.parentFile!!.mkdirs() }
    override fun openOrCreateDatabase(name: String, mode: Int, f: SQLiteDatabase.CursorFactory?) = SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name), f)
    override fun openOrCreateDatabase(name: String, mode: Int, f: SQLiteDatabase.CursorFactory?, e: DatabaseErrorHandler?) = SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name).path, f, e)
    /** Les objets uniques de l'appli (identité, bases, réglages) deviennent ceux de ce téléphone, comme après un démarrage. */
    fun boot(): FakePhone { for (c in listOf(Identity::class.java, Settings::class.java, Db::class.java, LibraryDb::class.java)) c.getDeclaredField("inst").apply { isAccessible = true }.set(null, null); Identity.get(this); return this }
}

class PhonesTest {
    private val base get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val stops = ArrayList<() -> Unit>()
    @After fun stop() { stops.forEach { it() } }

    // =============== sauvegarde ===============
    private fun fill(a: FakePhone): String {
        val me = Identity.get(a); me.name = "Ismaïl"
        val s = Settings.get(a); s.adminKey = "PXADMIN1:essai"; s.stoppedManually = false; s.setDraft("x", "brouillon")
        val db = Db.get(a)
        db.saveContact(Card("00112233445566aa", "Ayşe", ByteArray(32) { 1 }, ByteArray(32) { 2 }, 5, ByteArray(64)), 1)
        db.saveGroup(Group("aabbccddeeff0011", "Boutique", ByteArray(32) { 7 }, me.id, listOf(me.id, "00112233445566aa"), 9))
        val photo = File(Backup.mediaDir(a), "m1.jpg").apply { writeBytes(Random(1).nextBytes(300_000)) }
        db.saveMessage(Message("m1", "00112233445566aa", "00112233445566aa", false, Message.PHOTO, "", photo.absolutePath, 10, Message.DELIVERED, true, "direct"))
        db.saveMessage(Message("m2", "00112233445566aa", me.id, true, Message.TEXT, "çok güzel 👍", null, 11, Message.PENDING, true, ""))
        db.setReaction("00112233445566aa", "m2", "00112233445566aa", "❤️", 12)
        Avatars.save(a, me.id, ByteArray(500) { 3 })
        LibraryDb.get(a).apply {
            saveRecord(LibRecord("p1", "page", "pg", me.id, 1, "{\"x\":1}")); saveRecord(LibRecord("i1", "item", "film", me.id, 1, "{}", "all")); saveRecord(LibRecord("p2", "page", "pg", "quelqu'un", 1, "{}")); setFollow("abc", true)
        }
        GameDb(a).use { it.writableDatabase.execSQL("INSERT INTO games VALUES('g1','chess','00112233445566aa','{}',5)") }
        return me.id
    }
    private fun save(a: FakePhone, pw: String, messages: Boolean) = ByteArrayOutputStream().also { o -> val v = Vault.seal(o, pw); Backup.write(a, v, messages); v.close() }.toByteArray()

    @Test fun compteRepris() {
        val a = FakePhone(base, "a").boot(); val id = fill(a); val file = save(a, "motdepasse", true)
        val b = FakePhone(base, "b").boot(); assertNotEquals(id, Identity.get(b).id)
        assertEquals(id, Backup.stage(b, Vault.open(ByteArrayInputStream(file), "motdepasse")).id)
        assertFalse(Backup.pending(b)); Backup.markGo(b, true); assertTrue(Backup.pending(b))
        assertEquals("Ismaïl", Backup.complete(b)); assertFalse(Backup.pending(b))
        b.boot()
        val me = Identity.get(b); assertEquals(id, me.id); assertEquals("Ismaïl", me.name); assertTrue(me.card().verify())
        val db = Db.get(b)
        assertEquals("Ayşe", db.contact("00112233445566aa")!!.name); assertTrue(db.contact("00112233445566aa")!!.accepted); assertArrayEquals(ByteArray(32) { 1 }, db.contact("00112233445566aa")!!.dhPub)
        assertArrayEquals(ByteArray(32) { 7 }, db.group("aabbccddeeff0011")!!.key); assertEquals(2, db.group("aabbccddeeff0011")!!.members.size)
        val m = db.messages("00112233445566aa"); assertEquals(2, m.size)
        val photo = m.first { it.mid == "m1" }; assertTrue(photo.file!!.startsWith(b.filesDir.path)); assertArrayEquals(Random(1).nextBytes(300_000), File(photo.file!!).readBytes())
        val mine = m.first { it.mid == "m2" }; assertEquals("çok güzel 👍", mine.body); assertEquals(Message.FAILED, mine.status)
        assertEquals(listOf("❤️"), db.reactions("00112233445566aa")["m2"])
        assertArrayEquals(ByteArray(500) { 3 }, Avatars.mine(b))
        val s = Settings.get(b); assertEquals("PXADMIN1:essai", s.adminKey); assertEquals("", s.draft("x")); assertTrue(s.lastBackupAt > 0); assertEquals(0L, s.movedAt)
        val l = LibraryDb.get(b); assertEquals(listOf("p1"), l.records("page").map { it.id }); assertTrue("un fichier de la Bibliothèque ne voyage pas", l.records("item").isEmpty()); assertEquals(setOf("abc"), l.follows())
        assertEquals(1, GameDb(b).use { it.all().size })
    }
    @Test fun sansLesDiscussions() {
        val a = FakePhone(base, "a").boot(); fill(a); val file = save(a, "motdepasse", false)
        assertTrue(file.size < 20_000)
        val b = FakePhone(base, "b").boot(); Backup.stage(b, Vault.open(ByteArrayInputStream(file), "motdepasse")); Backup.markGo(b, false); Backup.complete(b); b.boot()
        assertNotNull(Db.get(b).contact("00112233445566aa")); assertEquals(0, Db.get(b).messages("00112233445566aa").size); assertEquals("un passage par QR n'est pas une sauvegarde", 0L, Settings.get(b).lastBackupAt)
    }
    @Test fun mauvaiseSauvegardeNeChangeRien() {
        val a = FakePhone(base, "a").boot(); fill(a); val file = save(a, "motdepasse", true)
        val b = FakePhone(base, "b").boot(); val before = Identity.get(b).id
        try { Backup.stage(b, Vault.open(ByteArrayInputStream(file), "autrechose")); fail() } catch (e: Vault.WrongKey) {}
        try { Backup.stage(b, Vault.open(ByteArrayInputStream(file.copyOf(file.size - 100)), "motdepasse")); fail("fichier coupé accepté") } catch (e: java.io.IOException) {}
        assertFalse(Backup.pending(b)); b.boot(); assertEquals(before, Identity.get(b).id); assertFalse(Identity.get(b).isReady); assertEquals(0, Db.get(b).contacts().size)
    }
    /** L'appli est coupée au milieu de la mise en place : à la réouverture, tout est refait et complet. */
    @Test fun coupureAuMilieu() {
        val a = FakePhone(base, "a").boot(); val id = fill(a); val file = save(a, "motdepasse", true)
        val b = FakePhone(base, "b").boot(); Backup.stage(b, Vault.open(ByteArrayInputStream(file), "motdepasse")); Backup.markGo(b, false)
        Backup::class.java.getDeclaredMethod("applyData", Context::class.java, Boolean::class.java).apply { isAccessible = true }.invoke(Backup, b, false)
        b.boot(); assertTrue(Backup.pending(b)); assertFalse(Identity.get(b).isReady)
        Backup.complete(b); b.boot()
        assertEquals(id, Identity.get(b).id); assertEquals(2, Db.get(b).messages("00112233445566aa").size); assertTrue(File(Db.get(b).message("m1")!!.file!!).exists())
    }

    // =============== passage par QR code (sans le Wi-Fi, qu'un émulateur n'a pas) ===============
    private fun move(cutAfter: Int?, wrongKey: Boolean = false): Triple<FakePhone, FakePhone, Throwable?> {
        Move.restart = {}
        val a = FakePhone(base, "a").boot(); fill(a); val sa = Settings.get(a)
        val b = FakePhone(base, "b").boot()
        val key = Crypto.random(32); val sv = java.net.ServerSocket(0); var err: Throwable? = null
        // Le nouveau téléphone, vu à travers une prise qui peut casser après un certain nombre d'octets donnés à l'ancien.
        val t = Thread { try { sv.accept().use { s -> kotlinx.coroutines.runBlocking { Move.talk(b, if (cutAfter == null) s else Cut(s, cutAfter), key, "qr", Long.MAX_VALUE) } } } catch (e: Throwable) { err = e } }.also { it.start() }
        // Les réglages et bases « en cours » sont ceux de l'ancien quand il écrit, ceux du nouveau quand il reçoit : on passe donc par a puis b.
        val blob = ByteArrayOutputStream(); a.boot(); val v = Vault.seal(blob, if (wrongKey) Crypto.random(32) else key); Backup.write(a, v, true); v.close(); b.boot()
        var stopped = false
        try { java.net.Socket("127.0.0.1", sv.localPort).use { s ->
            fun tok(w: String) = Crypto.sha256(key, "proximo-move|$w".toByteArray())
            s.soTimeout = 60_000; val o = java.io.DataOutputStream(s.getOutputStream()); val i = java.io.DataInputStream(s.getInputStream())
            o.write(tok("bonjour")); o.writeLong(1000); o.write(blob.toByteArray()); o.flush()
            val x = ByteArray(32); i.readFully(x); assertArrayEquals(tok("pret"), x)
            assertFalse("le nouveau ne prend rien avant le feu vert", Backup.pending(b))
            sa.movedAt = 5; stopped = true; o.write(tok("vas-y")); o.flush(); i.readFully(x); assertArrayEquals(tok("fait"), x)
        } } catch (e: java.io.IOException) { if (cutAfter == null && !wrongKey) throw e }
        t.join(120_000); sv.close(); assertEquals(stopped, sa.movedAt > 0)
        return Triple(a, b, err)
    }
    /** Prise qui casse dès que le nouveau téléphone a écrit plus de [n] octets. */
    private class Cut(val s: java.net.Socket, val n: Int) : java.net.Socket() {
        override fun getInputStream() = s.getInputStream()
        override fun setSoTimeout(t: Int) { s.soTimeout = t }
        override fun getOutputStream() = object : java.io.OutputStream() { var k = 0
            override fun write(b: Int) { if (++k > n) { s.close(); throw java.io.IOException("coupé") }; s.getOutputStream().write(b) } }
    }
    @Test fun qrComplet() { val (a, b, e) = move(null); assertNull(e); a.boot(); val id = Identity.get(a).id; b.boot(); assertEquals(id, Identity.get(b).id); assertEquals(2, Db.get(b).messages("00112233445566aa").size); assertEquals(Move.Step.DONE, Move.state.value.step) }
    @Test fun qrCoupeAvantLeFeuVert() {
        val (_, b, _) = move(10); assertEquals(Move.Step.UNSURE, Move.state.value.step); b.boot(); assertFalse(Identity.get(b).isReady)
        Move.answer(b, false); assertFalse(File(b.filesDir, "restauration").exists()); assertEquals(Move.Step.IDLE, Move.state.value.step)
    }
    @Test fun qrMauvaiseCle() { val (_, b, _) = move(null, wrongKey = true); assertEquals(Move.Step.SHOW, Move.state.value.step); b.boot(); assertFalse(Identity.get(b).isReady); assertFalse(File(b.filesDir, "restauration").exists()) }

    /** Mise à jour depuis la 1.17.5 : la base de la Bibliothèque garde ses fiches et gagne la table des fichiers joints. */
    @Test fun baseDeLaVersionPrecedente() {
        val a = FakePhone(base, "a").boot()
        SQLiteDatabase.openOrCreateDatabase(a.getDatabasePath("library.db"), null).use { d ->
            d.execSQL("CREATE TABLE records(id TEXT PRIMARY KEY, kind TEXT, subject TEXT, author TEXT, t INTEGER, json TEXT, scope TEXT DEFAULT '')"); d.execSQL("INSERT INTO records VALUES('x','page','s','a',1,'{}','')")
            d.execSQL("CREATE TABLE local(cid TEXT PRIMARY KEY, path TEXT, uri TEXT, size INTEGER, pieces INTEGER, bits BLOB, complete INTEGER, added INTEGER, paused INTEGER DEFAULT 0)"); d.execSQL("CREATE TABLE follows(author TEXT PRIMARY KEY, t INTEGER)"); d.version = 2
        }
        val l = LibraryDb.get(a); assertEquals(1, l.records("page").size); assertEquals(0, l.chatFiles().size)
    }

    // =============== fichiers joints ===============
    /** Liaison en mémoire entre téléphones simulés. */
    private class Wire(val fast: Boolean) {
        val cores = java.util.concurrent.ConcurrentHashMap<String, MeshCore>(); val seen = ArrayList<ByteArray>()
        /** null : tout le monde est relié à tout le monde ; sinon, seulement ces paires. */
        @Volatile var links: Set<Set<String>>? = null
        fun linked(a: String, b: String) = a != b && b in cores.keys && links.let { it == null || setOf(a, b) in it }
        inner class T(val id: String) : Transport {
            override val name = if (this@Wire.fast) Modes.WIFI else Modes.BLE
            override fun start() {}
            override fun stop() {}
            override fun setMode(mode: Int) {}
            override fun send(peerId: String, data: ByteArray): Boolean { synchronized(seen) { seen.add(data) }; if (!linked(id, peerId)) return false; cores[peerId]?.onFrame(data, id, name, true); return true }
            override fun connectedPeers() = cores.keys.filter { linked(id, it) }.toSet()
            override fun hasFastLink(peerId: String) = this@Wire.fast && linked(id, peerId)
        }
    }
    private class Phone(val ctx: FakePhone, val id: String, val card: Card, val db: Db, val lib: Library, val core: MeshCore)
    private fun phone(tag: String, w: Wire, again: FakePhone? = null): Phone {
        val c = (again ?: FakePhone(base, tag)).boot(); val me = Identity.get(c); me.name = tag
        val core = MeshCore(c, listOf(w.T(me.id))); val lib = Library(c, core)
        core.handler = { f, from -> lib.handle(f, from) }
        w.cores[me.id] = core; stops.add { lib.stop(); core.stop() }
        return Phone(c, me.id, me.card(), Db.get(c), lib, core)
    }
    private fun waitFor(what: String, ms: Long = 240_000, ok: () -> Boolean) { val end = System.currentTimeMillis() + ms; while (!ok()) { if (System.currentTimeMillis() > end) fail("trop long : $what"); Thread.sleep(50) } }
    private fun msg(p: Phone, mid: String, chat: String, from: String) = p.db.saveMessage(Message(mid, chat, from, from == p.id, Message.FILE, "x", null, 1, Message.DELIVERED, true, ""))

    private fun exchange(fast: Boolean, size: Int) {
        val w = Wire(fast); val a = phone("a", w); val b = phone("b", w); val c = phone("c", w)
        a.db.saveContact(b.card, 1); a.db.saveContact(c.card, 1); b.db.saveContact(a.card, 1); c.db.saveContact(a.card, 1); c.db.saveContact(b.card, 1)
        val content = Random(9).nextBytes(size)
        val own = File(a.ctx.cacheDir, "Vacances.mp4").apply { writeBytes(content) }
        val (f, blob) = a.lib.prepareChatFile(b.id, null, own)
        assertFalse(f.inline); assertTrue(blob.size < 2000); assertFalse("la vidéo filmée est rangée, pas copiée", own.exists())
        val mid = "00".repeat(16)
        msg(a, mid, b.id, a.id); a.lib.attach(f.cid, mid); msg(b, mid, a.id, a.id)
        // C (contact de A, mais pas dans la discussion) a volé la fiche : il ne doit rien obtenir de A.
        msg(c, mid, a.id, a.id); assertTrue(c.lib.onChatFile(blob, mid, a.id, a.id, "a", false))
        for (p in listOf(a, b, c)) p.lib.start()
        c.lib.download(f.cid)
        assertTrue(b.lib.onChatFile(blob, mid, a.id, a.id, "a", true)) // récupéré tout seul
        waitFor("réception par B") { b.lib.db.local(f.cid)?.complete == true }
        assertArrayEquals(content, File(b.lib.db.local(f.cid)!!.path!!).readBytes())
        waitFor("« Récupéré » chez A") { a.lib.chatFile(mid)!!.got == setOf(b.id) }
        assertFalse(c.lib.db.local(f.cid)?.complete == true); assertEquals(0, c.lib.db.local(f.cid)!!.count())
        // Rien n'apparaît dans la Bibliothèque, et rien ne passe en clair.
        assertTrue(a.lib.catalogue().isEmpty() && b.lib.catalogue().isEmpty())
        val clear = content.copyOfRange(5000, 5032)
        synchronized(w.seen) { for (d in w.seen) assertFalse("morceau en clair", contains(d, clear)) }
        // Message supprimé chez B : sa copie s'en va, celle de A reste.
        val path = File(b.lib.db.local(f.cid)!!.path!!)
        b.lib.db.saveChatFile(b.lib.chatFile(mid)!!.copy(added = 0)); b.lib.javaClass.getDeclaredMethod("putChat", ChatFile::class.java).apply { isAccessible = true }.invoke(b.lib, b.lib.chatFile(mid)!!.copy(added = 0))
        b.db.deleteMessage(mid)
        waitFor("ménage chez B") { b.lib.db.local(f.cid) == null && !path.exists() }
        assertNotNull(a.lib.db.local(f.cid))
    }
    private fun contains(d: ByteArray, x: ByteArray): Boolean { outer@ for (i in 0..d.size - x.size) { for (k in x.indices) if (d[i + k] != x[k]) continue@outer; return true }; return false }

    @Test fun grosFichierEnWifi() = exchange(true, 3_300_001)
    @Test fun grosFichierEnBluetooth() = exchange(false, 1_000_003)

    @Test fun petitFichierDansLeMessage() {
        val w = Wire(true); val a = phone("a", w); val b = phone("b", w); a.db.saveContact(b.card, 1); b.db.saveContact(a.card, 1)
        val content = Random(3).nextBytes(12_345); val own = File(a.ctx.cacheDir, "note.gif").apply { writeBytes(content) }
        val (f, blob) = a.lib.prepareChatFile(b.id, null, own)
        assertTrue(f.inline); assertTrue(b.lib.onChatFile(blob, "m", a.id, a.id, "a", true)); assertFalse("en double", b.lib.onChatFile(blob, "m", a.id, a.id, "a", true))
        assertArrayEquals(content, File(b.lib.db.local(f.cid)!!.path!!).readBytes())
        a.lib.attach(f.cid, "m"); assertArrayEquals(blob, a.lib.repack(a.lib.chatFile("m")!!))
        // Fiche abîmée ou menteuse : refusée.
        assertNull(ChatFile.unpack(blob.copyOf(blob.size - 1), "m", "c", "x", "x", 1)); assertNull(ChatFile.unpack(byteArrayOf(5), "m", "c", "x", "x", 1)); assertNull(ChatFile.unpack(ByteArray(0), "m", "c", "x", "x", 1))
        assertEquals("a_b", ChatFile.cleanName("a_b\u202E\n")); assertEquals("..passwd", ChatFile.cleanName("../passwd"))
    }
    // =============== portage par les voisins ===============
    private fun Wire.only(vararg pairs: Pair<Phone, Phone>) {
        links = pairs.map { (a, b) -> setOf(a.id, b.id) }.toSet()
        for ((a, b) in pairs) { a.lib.onPeerAppeared(b.id); b.lib.onPeerAppeared(a.id) }
    }
    private fun carried(p: Phone, cid: String) = p.lib.carrier.row(cid)?.state == Carry.HELD
    private fun film(a: Phone, chat: String, size: Int, seed: Int): Triple<ByteArray, ChatFile, ByteArray> {
        val c = Random(seed).nextBytes(size); val (f, blob) = a.lib.prepareChatFile(chat, null, File(a.ctx.cacheDir, "film$seed.mp4").apply { writeBytes(c) })
        msg(a, "m$seed", chat, a.id); a.lib.attach(f.cid, "m$seed"); return Triple(c, f, blob)
    }
    private fun content(p: Phone, cid: String) = File(p.lib.db.local(cid)!!.path!!).readBytes()

    /** A et B ne se voient jamais : le film passe par C puis D, qui ne peuvent pas l'ouvrir, et l'effacent une fois arrivé. */
    @Test fun portageDeuxInconnus() {
        val w = Wire(true); val a = phone("a", w); val b = phone("b", w); val c = phone("c", w); val d = phone("d", w)
        a.db.saveContact(b.card, 1); b.db.saveContact(a.card, 1)
        w.links = emptySet(); for (p in listOf(a, b, c, d)) p.lib.start()
        val (film, f, blob) = film(a, b.id, 3_300_001, 21)
        msg(b, "m21", a.id, a.id); assertTrue(b.lib.onChatFile(blob, "m21", a.id, a.id, "a", true))
        w.only(a to c); waitFor("C le porte") { carried(c, f.cid) }
        assertEquals(setOf(c.id), a.lib.carrier.row(f.cid)!!.given); assertEquals(1, c.lib.carrier.row(f.cid)!!.hop)
        // Chez le porteur : rien en clair, rien d'affiché, et pas compté dans sa Bibliothèque.
        assertFalse(contains(content(c, f.cid), film.copyOfRange(5000, 5032))); assertTrue(c.lib.catalogue().isEmpty()); assertEquals(0L, c.lib.usedBytes()); assertTrue(c.lib.progress.value.isEmpty())
        w.only(c to d); waitFor("D le porte") { carried(d, f.cid) }; assertEquals(2, d.lib.carrier.row(f.cid)!!.hop)
        assertTrue("jamais plus de 50 porteurs", 1 + c.lib.carrier.row(f.cid)!!.budget + 1 + d.lib.carrier.row(f.cid)!!.budget + a.lib.carrier.row(f.cid)!!.budget <= 50)
        w.only(d to b); waitFor("B l'a reçu") { b.lib.db.local(f.cid)?.complete == true }
        assertArrayEquals(film, content(b, f.cid))
        waitFor("D l'efface") { d.lib.carrier.row(f.cid)?.state == Carry.GONE && d.lib.db.local(f.cid) == null }
        assertEquals(0, d.lib.carrier.dir.listFiles()!!.size)
        // Le reçu remonte : C efface, et A voit « Récupéré ».
        w.only(d to c); waitFor("C l'efface") { c.lib.carrier.row(f.cid)?.state == Carry.GONE }
        w.only(c to a); waitFor("A le sait") { a.lib.chatFile("m21")!!.got == setOf(b.id) }
        assertNotNull("l'original de A reste", a.lib.db.local(f.cid))
        synchronized(w.seen) { val clear = film.copyOfRange(700_000, 700_032); for (x in w.seen) assertFalse("en clair", contains(x, clear)) }
    }
    /** B porte le fichier sans savoir qu'il est pour lui ; le message arrive après. */
    @Test fun portageLeFichierAvantLeMessage() {
        val w = Wire(true); val a = phone("a", w); val b = phone("b", w); val c = phone("c", w)
        val g = Group("aabbccddeeff0012", "G", ByteArray(32), a.id, listOf(a.id, b.id, "00112233445566aa"), 1)
        a.db.saveGroup(g); w.links = emptySet(); for (p in listOf(a, b, c)) p.lib.start()
        val (film, f, blob) = film(a, g.id, 2_000_000, 22)
        w.only(a to c); waitFor("C le porte") { carried(c, f.cid) }
        w.only(c to b); waitFor("B le porte") { carried(b, f.cid) }
        w.links = emptySet()
        b.db.saveGroup(g); msg(b, "m22", g.id, a.id); assertTrue(b.lib.onChatFile(blob, "m22", g.id, a.id, "a", true))
        waitFor("B l'ouvre") { b.lib.db.local(f.cid)?.complete == true && !b.lib.carrier.isCarried(f.cid) }
        assertArrayEquals(film, content(b, f.cid)); assertEquals(0, b.lib.carrier.dir.listFiles()!!.size)
        // Il manque encore un membre du groupe : C continue de le porter.
        w.only(b to c); Thread.sleep(8000); assertTrue(carried(c, f.cid))
    }
    /** Un porteur qui n'a plus le droit d'en créer passe sa place : sa copie part quand le suivant a tout. */
    @Test fun portagePasseLeRelais() {
        val w = Wire(true); val a = phone("a", w); val b = phone("b", w); val c = phone("c", w); val d = phone("d", w)
        a.db.saveContact(b.card, 1); w.links = emptySet(); c.lib.carrier.handoverMs = 0; for (p in listOf(a, b, c, d)) p.lib.start()
        val (_, f, _) = film(a, b.id, 1_200_000, 23)
        w.only(a to c); waitFor("C le porte") { carried(c, f.cid) }
        val r = c.lib.carrier.row(f.cid)!!.copy(budget = 0); c.lib.db.saveCarry(r); c.lib.carrier.javaClass.getDeclaredMethod("put", Carry::class.java).apply { isAccessible = true }.invoke(c.lib.carrier, r)
        w.only(c to d); waitFor("D prend sa place") { carried(d, f.cid) && c.lib.carrier.row(f.cid)!!.state == Carry.GONE }
        assertNull(c.lib.db.local(f.cid)); assertEquals(0, d.lib.carrier.row(f.cid)!!.budget)
        // C l'a déjà porté : D ne peut pas le lui rendre.
        d.lib.carrier.handoverMs = 0; Thread.sleep(9000); assertTrue(carried(d, f.cid))
    }
    /** Batterie faible : le voisin refuse. Porteur qui triche : son fichier n'est jamais accepté. */
    @Test fun portageRefusEtTriche() {
        val w = Wire(true); val a = phone("a", w); val b = phone("b", w); val c = phone("c", w); val d = phone("d", w)
        a.db.saveContact(b.card, 1); b.db.saveContact(a.card, 1); w.links = emptySet(); d.lib.carrier.batteryOk = { false }; for (p in listOf(a, b, c, d)) p.lib.start()
        val (film, f, blob) = film(a, b.id, 1_500_000, 24)
        w.only(a to d); Thread.sleep(12_000); assertNull(d.lib.carrier.row(f.cid)); assertEquals(0L, d.lib.carrier.offered())
        w.only(a to c); waitFor("C le porte") { carried(c, f.cid) }
        java.io.RandomAccessFile(c.lib.db.local(f.cid)!!.path!!, "rw").use { it.seek(300_000); it.write(ByteArray(100)) } // deuxième morceau abîmé
        msg(b, "m24", a.id, a.id); b.lib.onChatFile(blob, "m24", a.id, a.id, "a", true)
        w.only(c to b); waitFor("les bons morceaux") { b.lib.progress.value[f.cid]?.have == f.pieces - 1 }; Thread.sleep(4000)
        assertFalse(b.lib.db.local(f.cid)!!.complete)
        w.only(a to b); waitFor("le reste vient de A") { b.lib.db.local(f.cid)?.complete == true }; assertArrayEquals(film, content(b, f.cid))
    }
    /** L'appli du porteur s'arrête au milieu de la réception, puis repart : il reprend où il en était et livre un fichier intact. */
    @Test fun portageRedemarrage() {
        val w = Wire(true); val a = phone("a", w); val b = phone("b", w); val c = phone("c", w)
        a.db.saveContact(b.card, 1); b.db.saveContact(a.card, 1); w.links = emptySet(); for (p in listOf(a, b, c)) p.lib.start()
        val (film, f, blob) = film(a, b.id, 60_000_000, 25)
        fun got() = c.lib.db.local(f.cid)?.bits?.sumOf { Integer.bitCount(it.toInt() and 255) } ?: 0
        w.only(a to c); waitFor("C a commencé") { got() > 0 }
        w.links = emptySet(); Thread.sleep(4500); c.lib.stop(); c.core.stop(); val before = got(); assertTrue("$before", before in 1 until f.pieces)
        val c2 = phone("c", w, c.ctx); assertEquals(c.id, c2.id); c2.lib.start(); assertTrue(c2.lib.carrier.isCarried(f.cid))
        w.only(a to c2); waitFor("C a tout") { carried(c2, f.cid) }
        msg(b, "m25", a.id, a.id); b.lib.onChatFile(blob, "m25", a.id, a.id, "a", true)
        w.only(c2 to b); waitFor("B l'a reçu") { b.lib.db.local(f.cid)?.complete == true }; assertArrayEquals(Crypto.sha256(film), java.security.MessageDigest.getInstance("SHA-256").also { d -> File(b.lib.db.local(f.cid)!!.path!!).forEachBlock { x, n -> d.update(x, 0, n) } }.digest())
        waitFor("C l'efface") { c2.lib.carrier.row(f.cid)?.state == Carry.GONE }
    }
    @Test fun finDuSos() {
        val p = FakePhone(base, "a").boot(); val db = Db.get(p); val now = System.currentTimeMillis()
        assertNull(db.openSos("moi", now)); db.saveMessage(Message("s1", Db.ALL, "moi", true, Message.SOS, "{}", null, now - 60_000, Message.RELAYED, true, ""))
        assertEquals(now - 60_000, db.openSos("moi", now)); assertNull("vieux de plus de 24 h", db.openSos("moi", now + 25 * 3600_000L))
        assertTrue(db.endSos("moi", now)); assertFalse(db.endSos("moi", now - 5)); assertNull(db.openSos("moi", now)); assertEquals(0L, db.sosEnded("autre"))
        db.saveMessage(Message("s2", Db.ALL, "moi", true, Message.SOS, "{}", null, now + 1000, Message.RELAYED, true, "")); assertEquals("un nouveau SOS repart", now + 1000, db.openSos("moi", now + 2000))
    }

    @Test fun groupeUnMembreRedonne() {
        val w = Wire(true); val a = phone("a", w); val b = phone("b", w); val c = phone("c", w)
        val g = Group("aabbccddeeff0011", "G", ByteArray(32), a.id, listOf(a.id, b.id, c.id), 1)
        for (p in listOf(a, b, c)) p.db.saveGroup(g)
        val content = Random(5).nextBytes(1_500_000); val (f, blob) = a.lib.prepareChatFile(g.id, null, File(a.ctx.cacheDir, "v.mp4").apply { writeBytes(content) })
        msg(a, "m", g.id, a.id); a.lib.attach(f.cid, "m"); msg(b, "m", g.id, a.id); msg(c, "m", g.id, a.id)
        for (p in listOf(a, b, c)) p.lib.start()
        b.lib.onChatFile(blob, "m", g.id, a.id, "a", true); waitFor("B") { b.lib.db.local(f.cid)?.complete == true }
        w.cores.remove(a.id) // l'expéditeur s'en va : C le reçoit de B
        c.lib.onChatFile(blob, "m", g.id, a.id, "a", true); waitFor("C") { c.lib.db.local(f.cid)?.complete == true }
        assertArrayEquals(content, File(c.lib.db.local(f.cid)!!.path!!).readBytes())
    }
}
