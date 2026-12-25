package fr.proximo.app.core

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject

/** Copie d'une table ligne par ligne (une ligne = un objet JSON), pour la sauvegarde du compte. */
object SqlDump {
    fun dump(db: SQLiteDatabase, sql: String, vararg args: String, row: (JSONObject) -> Unit) {
        db.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) {
                val o = JSONObject()
                for (i in 0 until c.columnCount) when (c.getType(i)) {
                    Cursor.FIELD_TYPE_INTEGER -> o.put(c.getColumnName(i), c.getLong(i))
                    Cursor.FIELD_TYPE_FLOAT -> o.put(c.getColumnName(i), c.getDouble(i))
                    Cursor.FIELD_TYPE_STRING -> o.put(c.getColumnName(i), c.getString(i))
                    Cursor.FIELD_TYPE_BLOB -> o.put(c.getColumnName(i), JSONObject().put("\$b", B64.enc(c.getBlob(i))))
                }
                row(o)
            }
        }
    }
    /** Remet une ligne ; une colonne inconnue de cette version est ignorée, une colonne absente garde sa valeur par défaut. */
    fun load(db: SQLiteDatabase, table: String, o: JSONObject) {
        val cv = ContentValues()
        for (k in columns(db, table)) {
            if (!o.has(k)) continue
            when (val v = o.get(k)) {
                is JSONObject -> cv.put(k, B64.dec(v.getString("\$b")))
                is Int -> cv.put(k, v); is Long -> cv.put(k, v); is Double -> cv.put(k, v)
                JSONObject.NULL -> cv.putNull(k)
                else -> cv.put(k, v.toString())
            }
        }
        if (cv.size() > 0) db.insertWithOnConflict(table, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }
    private fun columns(db: SQLiteDatabase, table: String): List<String> {
        val l = ArrayList<String>()
        db.rawQuery("PRAGMA table_info($table)", null).use { c -> while (c.moveToNext()) l.add(c.getString(1)) }
        return l
    }
}
