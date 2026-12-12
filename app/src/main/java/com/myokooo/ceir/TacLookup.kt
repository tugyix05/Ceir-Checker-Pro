package com.myokooo.ceir

import android.content.Context
import org.json.JSONObject
import java.util.Locale

object TacLookup {
    data class Info(val brand: String, val model: String)
    @Volatile private var map: Map<String, Info>? = null

    @Synchronized
    fun lookup(context: Context, imei: String): Info? {
        if (map == null) {
            try {
                val json = context.assets.open("tac.json").bufferedReader().use { it.readText() }
                val root = JSONObject(json)
                val m = HashMap<String, Info>(root.length())
                val keys = root.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val e = root.optJSONObject(k) ?: continue
                    m[k.lowercase(Locale.US)] = Info(e.optString("brand"), e.optString("model"))
                }
                map = m
            } catch (e: Exception) {
                map = emptyMap()
            }
        }
        val tac = imei.filter { it.isDigit() }.take(8).lowercase(Locale.US)
        return map?.get(tac)
    }
}
