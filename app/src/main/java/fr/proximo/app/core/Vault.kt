package fr.proximo.app.core

import org.bouncycastle.crypto.generators.SCrypt
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.text.Normalizer
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Coffre chiffré d'une sauvegarde de compte (sans rien d'Android, donc testé pour de vrai).
 *
 * Fichier : [« PXCOMPTE1\n »][mode (1) : 1 = mot de passe, 2 = clé][log2 N (1)][sel (16)] puis des tranches
 * [longueur (4)][AES-256-GCM]. Le nonce de chaque tranche contient son numéro et « c'est la dernière » : une tranche
 * changée, déplacée, retirée, ou un fichier coupé, est toujours refusé. L'en-tête est authentifié avec chaque tranche.
 * Mot de passe : scrypt (N = 32768, r = 8, p = 1, 32 Mo de mémoire), pour rendre les essais à la chaîne très lents.
 */
object Vault {
    class WrongKey : IOException("mot de passe incorrect")
    class Damaged(m: String) : IOException(m)

    val MAGIC = "PXCOMPTE1\n".toByteArray(Charsets.US_ASCII)
    private const val HEAD = 10 + 1 + 1 + 16
    private const val CHUNK = 64 * 1024
    private const val LOG_N = 15
    private const val PASSWORD: Byte = 1
    private const val KEY: Byte = 2
    private val rng = SecureRandom()

    fun seal(out: OutputStream, password: String): OutputStream {
        val h = header(PASSWORD, LOG_N)
        return Out(out, derive(password, h), h)
    }
    fun seal(out: OutputStream, key: ByteArray): OutputStream { val h = header(KEY, 0); return Out(out, key, h) }

    /** Ouvre un coffre fermé par un mot de passe. La lecture lance [WrongKey] (mauvais mot de passe) ou [Damaged]. */
    fun open(inp: InputStream, password: String): InputStream {
        val h = readHeader(inp)
        if (h[10] != PASSWORD) throw Damaged("ce fichier n'est pas une sauvegarde à mot de passe")
        return In(inp, derive(password, h), h)
    }
    fun open(inp: InputStream, key: ByteArray): InputStream {
        val h = readHeader(inp)
        if (h[10] != KEY) throw Damaged("transfert illisible")
        return In(inp, key, h)
    }

    private fun header(mode: Byte, logN: Int) = MAGIC + byteArrayOf(mode, logN.toByte()) + ByteArray(16).also { rng.nextBytes(it) }
    private fun readHeader(inp: InputStream): ByteArray {
        val h = ByteArray(HEAD)
        try { DataInputStream(inp).readFully(h) } catch (_: EOFException) { throw Damaged("ce n'est pas une sauvegarde Proximo") }
        if (!h.copyOf(10).contentEquals(MAGIC)) throw Damaged("ce n'est pas une sauvegarde Proximo")
        return h
    }
    private fun derive(password: String, h: ByteArray): ByteArray {
        val logN = h[11].toInt()
        if (logN !in 14..18) throw Damaged("sauvegarde abîmée")
        // Un « é » peut s'écrire de deux façons selon le clavier : on ramène toujours à la même.
        val p = Normalizer.normalize(password, Normalizer.Form.NFC).toByteArray(Charsets.UTF_8)
        return SCrypt.generate(p, h.copyOfRange(12, 28), 1 shl logN, 8, 1, 32)
    }
    private fun cipher(mode: Int, key: ByteArray, h: ByteArray, n: Long, last: Boolean): Cipher {
        val iv = ByteBuffer.allocate(12).putInt(if (last) 1 else 0).putLong(n).array()
        return Cipher.getInstance("AES/GCM/NoPadding").apply { init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv)); updateAAD(h) }
    }

    private class Out(private val out: OutputStream, private val key: ByteArray, private val h: ByteArray) : OutputStream() {
        private val buf = ByteArray(CHUNK); private var len = 0; private var n = 0L; private var closed = false
        // Chaque sauvegarde a sa propre clé (sel au hasard) ; avec une clé donnée, elle est dérivée du sel pour la même raison.
        private val k = if (h[10] == KEY) Crypto.hkdf(key, h.copyOfRange(12, 28), "proximo-vault".toByteArray()) else key
        init { out.write(h) }
        private fun flushChunk(last: Boolean) {
            val ct = cipher(Cipher.ENCRYPT_MODE, k, h, n++, last).doFinal(buf, 0, len)
            out.write(ByteBuffer.allocate(4).putInt(ct.size).array()); out.write(ct); len = 0
        }
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
        override fun write(b: ByteArray, off: Int, l: Int) {
            var o = off; var left = l
            while (left > 0) {
                if (len == CHUNK) flushChunk(false)
                val m = minOf(left, CHUNK - len); System.arraycopy(b, o, buf, len, m); len += m; o += m; left -= m
            }
        }
        override fun flush() {}
        /** Écrit la dernière tranche. Ne ferme PAS la sortie d'origine (une prise réseau sert encore après). */
        override fun close() { if (!closed) { closed = true; flushChunk(true); out.flush() } }
    }

    private class In(inp: InputStream, key: ByteArray, private val h: ByteArray) : InputStream() {
        private val d = DataInputStream(inp); private var cur = ByteArray(0); private var pos = 0; private var n = 0L; private var end = false
        private val k = if (h[10] == KEY) Crypto.hkdf(key, h.copyOfRange(12, 28), "proximo-vault".toByteArray()) else key
        private fun next(): Boolean {
            if (end) return false
            val size = try { d.readInt() } catch (_: EOFException) { throw Damaged("sauvegarde incomplète") }
            if (size !in 16..CHUNK + 16) throw Damaged("sauvegarde abîmée")
            val ct = ByteArray(size)
            try { d.readFully(ct) } catch (_: EOFException) { throw Damaged("sauvegarde incomplète") }
            fun tryOpen(last: Boolean) = try { cipher(Cipher.DECRYPT_MODE, k, h, n, last).doFinal(ct) } catch (_: java.security.GeneralSecurityException) { null }
            // Une tranche pleine est presque toujours suivie d'une autre ; une tranche courte est la dernière.
            val full = size == CHUNK + 16
            val a = tryOpen(!full)
            val plain = a ?: tryOpen(full) ?: throw if (n == 0L) WrongKey() else Damaged("sauvegarde abîmée")
            end = if (a != null) !full else full
            n++; cur = plain; pos = 0
            return true
        }
        override fun read(): Int { val b = ByteArray(1); return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 0xff }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            while (pos >= cur.size) if (!next()) return -1
            val m = minOf(len, cur.size - pos); System.arraycopy(cur, pos, b, off, m); pos += m
            return m
        }
        override fun close() {}
    }
}
