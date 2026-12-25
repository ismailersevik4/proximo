package fr.proximo.app.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.random.Random

class VaultTest {
    private fun seal(data: ByteArray, pw: String) = ByteArrayOutputStream().also { o -> Vault.seal(o, pw).use { it.write(data) } }.toByteArray()
    private fun open(b: ByteArray, pw: String) = Vault.open(ByteArrayInputStream(b), pw).readBytes()

    @Test fun allerRetour() {
        // Tailles autour des limites de tranche (64 Ko), dont le fichier vide et les tranches exactement pleines.
        for (n in listOf(0, 1, 1000, 65535, 65536, 65537, 131072, 400_000)) { val d = Random(n).nextBytes(n); assertArrayEquals("taille $n", d, open(seal(d, "motdepasse"), "motdepasse")) }
    }
    @Test fun accentsEcritsDeDeuxFacons() { assertEquals("ok", String(open(seal("ok".toByteArray(), "\u00e9t\u00e9 2026"), "e\u0301te\u0301 2026"))) }
    @Test fun mauvaisMotDePasse() { try { open(seal(ByteArray(100), "bonmotdepasse"), "mauvais"); fail() } catch (e: Vault.WrongKey) {} }
    @Test fun fichierQuiNestPasUneSauvegarde() { try { open("bonjour tout le monde, ceci est un texte".toByteArray(), "x"); fail() } catch (e: Vault.Damaged) {}; try { open(ByteArray(0), "x"); fail() } catch (e: Vault.Damaged) {} }
    @Test fun fichierCoupe() {
        val s = seal(Random(1).nextBytes(200_000), "motdepasse")
        for (cut in listOf(s.size - 1, s.size - 5000, 28 + 4 + 65552, 28 + 2 * (4 + 65552))) try { open(s.copyOf(cut), "motdepasse"); fail("coupé à $cut accepté") } catch (e: Vault.Damaged) {}
    }
    @Test fun unSeulOctetChange() {
        val s = seal(Random(2).nextBytes(150_000), "motdepasse")
        for (i in listOf(12, 27, 40, 70_000, s.size - 1)) { val c = s.copyOf(); c[i] = (c[i].toInt() xor 1).toByte(); try { open(c, "motdepasse"); fail("octet $i changé accepté") } catch (e: java.io.IOException) {} }
    }
    @Test fun tranchesEchangees() {
        val s = seal(Random(3).nextBytes(200_000), "motdepasse"); val t = 4 + 65552; val c = s.copyOf()
        System.arraycopy(s, 28, c, 28 + t, t); System.arraycopy(s, 28 + t, c, 28, t)
        try { open(c, "motdepasse"); fail() } catch (e: java.io.IOException) {}
    }
    @Test fun parCle() {
        val key = Random(4).nextBytes(32); val d = Random(5).nextBytes(99_999)
        val o = ByteArrayOutputStream(); Vault.seal(o, key).use { it.write(d) }
        // La suite de la prise réseau n'est pas avalée par le coffre.
        o.write("SUITE".toByteArray())
        val i = ByteArrayInputStream(o.toByteArray())
        assertArrayEquals(d, Vault.open(i, key).readBytes()); assertEquals("SUITE", String(i.readBytes()))
        try { Vault.open(ByteArrayInputStream(o.toByteArray()), Random(6).nextBytes(32)).readBytes(); fail() } catch (e: Vault.WrongKey) {}
        assertTrue(o.size() > d.size)
    }
}
