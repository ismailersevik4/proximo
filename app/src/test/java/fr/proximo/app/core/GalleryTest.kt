package fr.proximo.app.core

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import fr.proximo.app.library.ChatFile
import fr.proximo.app.library.LibLocal
import fr.proximo.app.library.LibraryDb
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Galerie Proximo, enregistrement automatique et avertissement avant suppression. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class GalleryTest {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()
    private val ami = "00112233445566aa"; private val groupe = "aabbccddeeff0011"
    @Before fun clean() { for (c in listOf(Identity::class.java, Settings::class.java, Db::class.java, LibraryDb::class.java)) c.getDeclaredField("inst").apply { isAccessible = true }.set(null, null); Identity.get(ctx).name = "Moi" }

    private fun msg(mid: String, chat: String, kind: String, file: File?, t: Long, mine: Boolean = false, body: String = "") =
        Db.get(ctx).saveMessage(Message(mid, chat, if (mine) Identity.get(ctx).id else ami, mine, kind, body, file?.absolutePath, t, Message.DELIVERED, true, "", "Ayşe", if (mine) 0 else t))
    private fun media(name: String, n: Int) = File(Backup.mediaDir(ctx), name).apply { writeBytes(ByteArray(n) { 7 }) }
    private fun joint(cid: String, mid: String, chat: String, mime: String, size: Long, mine: Boolean, path: File?, uri: String? = null, complete: Boolean = true, got: Set<String> = emptySet()) {
        val l = LibraryDb.get(ctx)
        l.saveChatFile(ChatFile(cid, mid, chat, mine, "fichier-$mid", mime, size, 262144, ChatFile.piecesFor(size), ByteArray(32), 5, null, false, ami, "Ayşe", 1, got))
        l.saveLocal(LibLocal(cid, path?.absolutePath, uri, size, 1, ByteArray(1), complete, 1, false))
    }
    private fun fill() {
        val db = Db.get(ctx)
        db.saveContact(Card(ami, "Ayşe", ByteArray(32) { 1 }, ByteArray(32) { 2 }, 5, ByteArray(64)), 1)
        db.saveGroup(Group(groupe, "Boutique", ByteArray(32), Identity.get(ctx).id, listOf(Identity.get(ctx).id, ami, "1111111111111111"), 9))
        msg("m1", ami, Message.PHOTO, media("m1.jpg", 100), 10); msg("m2", ami, Message.PHOTO, media("m2.gif", 200), 20); msg("m3", Db.ALL, Message.VIDEO, media("m3.mp4", 300), 30, body = "12")
        msg("m4", ami, Message.TEXT, null, 40, body = "bonjour"); msg("m5", ami, Message.PHOTO, File(Backup.mediaDir(ctx), "disparue.jpg"), 50)
        msg("f1", ami, Message.FILE, null, 60); joint("c1".repeat(16), "f1", ami, "video/mp4", 5_000_000, false, media("f1.mp4", 5000))
        msg("f2", ami, Message.FILE, null, 70); joint("c2".repeat(16), "f2", ami, "application/pdf", 10, false, media("f2.pdf", 10))
        msg("f3", ami, Message.FILE, null, 80); joint("c3".repeat(16), "f3", ami, "video/mp4", 9_000_000, false, media("f3.part", 10), complete = false)
        msg("f4", groupe, Message.FILE, null, 90, mine = true); joint("c4".repeat(16), "f4", groupe, "image/png", 2_000_000, true, null, "content://photos/4", got = setOf(ami))
    }
    @Test fun contenuDeLaGalerie() {
        fill()
        val all = Gallery.list(ctx)
        assertEquals("ni texte, ni PDF, ni vidéo incomplète, ni fichier disparu", listOf("f4", "f1", "m3", "m2", "m1"), all.map { it.mid })
        assertEquals(listOf("f1", "m2", "m1"), Gallery.list(ctx, ami).map { it.mid })
        assertEquals(listOf(MediaItem.PHOTO, MediaItem.VIDEO, MediaItem.VIDEO, MediaItem.GIF, MediaItem.PHOTO), all.map { it.kind })
        assertEquals("mon original resté dans ma galerie ne prend pas de place", 0L, all[0].taken); assertEquals(100L, all[4].taken)
        assertEquals(12, all[2].secs); assertEquals("image/gif", all[3].mime); assertTrue(all[3].name.endsWith(".gif"))
        Db.get(ctx).deleteMessage("m1"); assertNull(Gallery.one(ctx, "m1")); assertFalse(File(Backup.mediaDir(ctx), "m1.jpg").exists())
    }
    @Test fun avertissementAvantDEffacer() {
        fill()
        assertEquals("un membre du groupe ne l'a pas encore", 1, Gallery.notFetched(ctx, groupe)); assertEquals(0, Gallery.notFetched(ctx, groupe, setOf("autre")))
        assertEquals("rien à moi chez Ayşe", 0, Gallery.notFetched(ctx, ami)); assertEquals(0, Gallery.notFetched(ctx, Db.ALL))
        LibraryDb.get(ctx).let { l -> l.saveChatFile(l.chatFiles().first { it.mid == "f4" }.copy(got = setOf(ami, "1111111111111111"))) }
        assertEquals(0, Gallery.notFetched(ctx, groupe))
    }
    @Test fun ceQuiSEnregistreToutSeul() {
        val s = Settings.get(ctx)
        fun m(size: Long, kind: Int = MediaItem.PHOTO, chat: String = ami, mine: Boolean = false) = MediaItem("x", chat, ami, "", mine, 1, kind, "a", "image/jpeg", size, "/x", null, null, 0, null)
        assertFalse("éteint au départ", s.autoSave); assertFalse(Saver.wanted(s, m(10), true)); assertEquals(100, s.autoSaveMb)
        s.autoSave = true
        assertTrue(Saver.wanted(s, m(100_000_000), true)); assertFalse(Saver.wanted(s, m(100_000_001), true))
        assertFalse("inconnu", Saver.wanted(s, m(10), false)); assertFalse("Tout le monde", Saver.wanted(s, m(10, chat = Db.ALL), true)); assertFalse("envoyé par moi", Saver.wanted(s, m(10, mine = true), true))
        s.autoSaveMb = 200; assertTrue(Saver.wanted(s, m(150_000_000, MediaItem.VIDEO), true)); s.autoSaveMb = -1; assertTrue(Saver.wanted(s, m(9_000_000_000, MediaItem.VIDEO), true))
        s.autoSaveVideos = false; assertFalse(Saver.wanted(s, m(10, MediaItem.VIDEO), true)); assertTrue(Saver.wanted(s, m(10, MediaItem.GIF), true)); s.autoSavePhotos = false; assertFalse(Saver.wanted(s, m(10), true))
    }
    @Test @Config(sdk = [28]) fun copieAvantAndroid10() {
        fill()
        val g = Gallery.one(ctx, "m1")!!
        Saver.toGallery(ctx, g); Saver.toGallery(ctx, g)
        @Suppress("DEPRECATION") val dir = File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DCIM), "Proximo")
        assertEquals("la deuxième copie n'écrase pas la première", 2, dir.listFiles()!!.size); assertTrue(dir.listFiles()!!.all { it.length() == 100L }); assertTrue(File(g.path!!).exists())
    }
}
