package fr.proximo.app.library

import android.util.Log
import fr.proximo.app.core.Crypto
import fr.proximo.app.core.Hex
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Petit serveur web local (127.0.0.1, sur ce téléphone seulement) qui donne au lecteur VLC un fichier de la
 * Bibliothèque, même pendant sa réception : quand le lecteur demande un passage pas encore arrivé, ses morceaux
 * passent en tête des demandes aux voisins et la réponse attend qu'ils arrivent.
 * Une clé au hasard dans l'adresse empêche les autres applis du téléphone de s'en servir.
 */
class LocalStream(private val lib: Library) {
    private val tag = "ProximoFlux"
    private val token = Hex.enc(Crypto.random(12))
    private val exec = Executors.newCachedThreadPool()
    @Volatile private var server: ServerSocket? = null
    /** Contenus pour lesquels le lecteur attend des morceaux (l'écran affiche « Arrivée des morceaux… »). */
    val waiting: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Adresse à donner au lecteur pour ce contenu. */
    @Synchronized fun url(cid: String, ext: String): String {
        val s = server ?: ServerSocket(0, 16, InetAddress.getByName("127.0.0.1")).also { srv ->
            server = srv
            exec.execute { while (!srv.isClosed) { val c = try { srv.accept() } catch (e: Exception) { null } ?: break; exec.execute { serve(c) } } }
        }
        return "http://127.0.0.1:${s.localPort}/$token/$cid.$ext"
    }

    fun stop() { try { server?.close() } catch (_: Exception) {}; server = null; exec.shutdownNow() }

    private fun serve(sock: Socket) {
        try {
            sock.soTimeout = 30_000
            val inp = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.ISO_8859_1))
            val line = inp.readLine() ?: return
            val parts = line.split(" ")
            if (parts.size < 2) return
            var range: String? = null
            while (true) { val h = inp.readLine() ?: break; if (h.isEmpty()) break; if (h.startsWith("Range:", ignoreCase = true)) range = h.substringAfter(':').trim() }
            val out = sock.getOutputStream()
            val path = parts[1].trimStart('/').split("/")
            val cid = path.getOrNull(1)?.substringBefore('.') ?: ""
            if (path.firstOrNull() != token || !LibRecords.HEX32.matches(cid)) { status(out, "404 Not Found"); return }
            val item = lib.itemFor(cid)
            val l = lib.db.local(cid)
            if (item == null || l == null) { status(out, "404 Not Found"); return }
            val size = item.size
            var start = 0L; var end = size - 1
            range?.removePrefix("bytes=")?.split(",")?.firstOrNull()?.let { r ->
                val a = r.substringBefore('-').trim(); val b = r.substringAfter('-', "").trim()
                if (a.isEmpty() && b.isNotEmpty()) { start = maxOf(0, size - (b.toLongOrNull() ?: 0)) }
                else { start = a.toLongOrNull() ?: 0; if (b.isNotEmpty()) end = minOf(size - 1, b.toLongOrNull() ?: end) }
            }
            if (start >= size || start > end) { out.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$size\r\nConnection: close\r\n\r\n".toByteArray()); out.flush(); return }
            val len = end - start + 1
            val head = StringBuilder()
            head.append(if (range != null) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
            head.append("Content-Type: ${item.mime}\r\nAccept-Ranges: bytes\r\nContent-Length: $len\r\n")
            if (range != null) head.append("Content-Range: bytes $start-$end/$size\r\n")
            head.append("Connection: close\r\n\r\n")
            out.write(head.toString().toByteArray())
            if (parts[0] == "HEAD") { out.flush(); return }
            stream(out, cid, item, start, end)
        } catch (e: Exception) { Log.i(tag, "lecteur : ${e.message}") }
        finally { try { sock.close() } catch (_: Exception) {} }
    }

    /** Envoie les octets demandés, morceau par morceau, en attendant ceux qui ne sont pas encore arrivés. */
    private fun stream(out: OutputStream, cid: String, item: LibItem, start: Long, end: Long) {
        val h = lib.openRead(cid) ?: return
        h.use { r ->
            val buf = ByteArray(65_536)
            var pos = start
            while (pos <= end) {
                val piece = (pos / item.pieceSize).toInt()
                if (!lib.want(cid, piece)) {
                    waiting.add(cid)
                    try {
                        val deadline = System.currentTimeMillis() + 180_000
                        while (!lib.hasPiece(cid, piece)) {
                            if (System.currentTimeMillis() > deadline) return
                            lib.want(cid, piece)
                            Thread.sleep(150)
                        }
                    } finally { waiting.remove(cid) }
                }
                val pieceEnd = minOf(end, (piece + 1).toLong() * item.pieceSize - 1)
                while (pos <= pieceEnd) {
                    val n = r.read(pos, buf, 0, minOf(buf.size.toLong(), pieceEnd - pos + 1).toInt())
                    if (n <= 0) return
                    out.write(buf, 0, n)
                    pos += n
                }
            }
            out.flush()
        }
    }

    private fun status(out: OutputStream, s: String) { out.write("HTTP/1.1 $s\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); out.flush() }
}
