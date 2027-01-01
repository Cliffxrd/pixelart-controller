package com.pixelart.controller.data

import android.content.Context
import android.graphics.Color
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class PixelPreset(
    val id: String,
    val name: String,
    val description: String,
    val width: Int,
    val height: Int,
    val pixels: Map<String, Int>,
)

data class SavedDesign(
    val name: String,
    val width: Int,
    val height: Int,
    val pixels: Map<String, Int>,
)

/** Local-only persistence backed by app-private filesDir and SharedPreferences. */
class DesignRepository(private val context: Context) {

    private val prefs = context.getSharedPreferences("pixelart_prefs", Context.MODE_PRIVATE)
    private val designsFile = File(context.filesDir, "saved_designs.json")

    fun saveLastDevice(address: String, name: String?) {
        prefs.edit()
            .putString("last_address", address)
            .putString("last_name", name)
            .apply()
    }

    fun getLastDevice(): Pair<String, String?>? {
        val addr = prefs.getString("last_address", null) ?: return null
        return addr to prefs.getString("last_name", null)
    }

    fun loadPresets(): List<PixelPreset> {
        return try {
            val raw = context.assets.open("presets/presets_64x16.json").bufferedReader().use { it.readText() }
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val pxObj = obj.getJSONObject("pixels")
                    val pxMap = mutableMapOf<String, Int>()
                    val keys = pxObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val hex = pxObj.getString(k).removePrefix("#")
                        pxMap[k] = Color.parseColor("#$hex")
                    }
                    add(
                        PixelPreset(
                            id = obj.getString("id"),
                            name = obj.getString("name"),
                            description = obj.optString("description", ""),
                            width = obj.optInt("width", 64),
                            height = obj.optInt("height", 16),
                            pixels = pxMap,
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun loadSavedDesigns(): List<SavedDesign> {
        if (!designsFile.isFile) return emptyList()
        return try {
            val arr = JSONArray(designsFile.readText())
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val pxObj = obj.getJSONObject("pixels")
                    val pxMap = mutableMapOf<String, Int>()
                    val keys = pxObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        pxMap[k] = Color.parseColor("#" + pxObj.getString(k).removePrefix("#"))
                    }
                    add(
                        SavedDesign(
                            name = obj.getString("name"),
                            width = obj.optInt("width", 64),
                            height = obj.optInt("height", 16),
                            pixels = pxMap,
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun saveDesign(design: SavedDesign): List<SavedDesign> {
        val updated = loadSavedDesigns().filterNot { it.name == design.name } + design
        writeDesigns(updated)
        return updated
    }

    fun deleteDesign(name: String): List<SavedDesign> {
        val updated = loadSavedDesigns().filterNot { it.name == name }
        writeDesigns(updated)
        return updated
    }

    private fun writeDesigns(designs: List<SavedDesign>) {
        val arr = JSONArray()
        for (d in designs) {
            val pxObj = JSONObject()
            for ((k, colorInt) in d.pixels) {
                pxObj.put(k, "%06X".format(colorInt and 0xFFFFFF))
            }
            arr.put(
                JSONObject()
                    .put("name", d.name)
                    .put("width", d.width)
                    .put("height", d.height)
                    .put("pixels", pxObj)
            )
        }
        designsFile.writeText(arr.toString())
    }
}
