package com.infinifolder.viewer

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.infiniforge.fx.api.FxParameterType
import org.infiniforge.fx.api.FxParameterValue

internal data class SavedFxPipelinePreset(
    val name: String,
    val snapshot: FxPipelineSnapshot,
)

/** Stores user-owned visualization recipes in InfiniMedia's private preferences. */
internal class FxPipelinePresetStore(
    context: Context,
    private val pipeline: FxEffectPipeline,
) {
    private val preferences = context.applicationContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    init {
        updateSavedRainbowLightning()
    }

    fun randomizePerTrack(): Boolean = preferences.getBoolean(RANDOMIZE_PER_TRACK_KEY, false)

    fun setRandomizePerTrack(enabled: Boolean) {
        preferences.edit().putBoolean(RANDOMIZE_PER_TRACK_KEY, enabled).apply()
    }

    private fun updateSavedRainbowLightning() {
        if (preferences.getBoolean(RAINBOW_LAYER_ORDER_KEY, false)) return
        val encoded = preferences.getString(PRESETS_KEY, null)
        val edit = preferences.edit().putBoolean(RAINBOW_LAYER_ORDER_KEY, true)
        if (encoded != null && encoded.length <= MAX_STORAGE_CHARS) {
            val presets = runCatching { JSONArray(encoded) }.getOrNull() ?: return
            val currentOrder = FxEffectPipeline.rainbowLightningEffects
            val legacyOrder = currentOrder.take(3) + listOf(currentOrder[4], currentOrder[3])
            for (index in 0 until presets.length()) {
                val preset = presets.optJSONObject(index) ?: continue
                if (!preset.optString("name").equals(FxEffectPipeline.RAINBOW_LIGHTNING_PRESET_NAME, ignoreCase = true)) continue
                val stages = preset.optJSONArray("stages") ?: continue
                val ids = (0 until stages.length()).map { stages.optJSONObject(it)?.optString("effectId") }
                if (ids != legacyOrder) continue
                val hue = stages.getJSONObject(4)
                if (!preferences.getBoolean(RAINBOW_ROTATION_KEY, false)) {
                    val parameters = hue.optJSONObject("parameters") ?: JSONObject().also { hue.put("parameters", it) }
                    parameters.put("autoRotate", true)
                    parameters.put("rotationSpeed", FxEffectPipeline.RAINBOW_ROTATION_SPEED)
                }
                val foreground = stages.getJSONObject(3)
                stages.put(3, hue).put(4, foreground)
                val updated = presets.toString()
                if (updated.length <= MAX_STORAGE_CHARS) edit.putString(PRESETS_KEY, updated)
                break
            }
        }
        edit.apply()
    }

    fun load(): List<SavedFxPipelinePreset> {
        val encoded = preferences.getString(PRESETS_KEY, null) ?: return emptyList()
        if (encoded.length > MAX_STORAGE_CHARS) return emptyList()
        val array = runCatching { JSONArray(encoded) }.getOrNull() ?: return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            runCatching { decode(array.getJSONObject(index)) }.getOrNull()
        }.distinctBy { it.name.lowercase() }.take(MAX_PRESETS)
    }

    fun save(nameInput: String, snapshot: FxPipelineSnapshot) {
        val name = nameInput.trim()
        require(name.isNotEmpty()) { "Enter a name for this preset." }
        require(name.length <= MAX_NAME_LENGTH) { "Preset names can be at most $MAX_NAME_LENGTH characters." }
        require(!name.equals(FxEffectPipeline.LINE_ART_PRESET_NAME, ignoreCase = true)) {
            "That name is reserved for the built-in preset."
        }
        require(!name.equals("Current chain", ignoreCase = true)) {
            "That name is reserved for the active chain."
        }
        require(snapshot.stages.size <= FxPipelinePresetStore.MAX_CHAIN_ITEMS) { "Preset contains too many chain items." }
        require(snapshot.audioGain.isFinite() && snapshot.audioGain in 0f..4f) { "Audio gain must be between 0.0 and 4.0." }

        val presets = load().filterNot { it.name.equals(name, ignoreCase = true) }.toMutableList()
        require(presets.size < MAX_PRESETS) { "You can save up to $MAX_PRESETS presets." }
        presets += SavedFxPipelinePreset(name, snapshot)
        persist(presets)
    }

    fun delete(name: String) {
        persist(load().filterNot { it.name == name })
    }

    private fun persist(presets: List<SavedFxPipelinePreset>) {
        val array = JSONArray()
        presets.forEach { array.put(encode(it)) }
        val encoded = array.toString()
        require(encoded.length <= MAX_STORAGE_CHARS) { "Saved presets exceed the storage limit." }
        preferences.edit().putString(PRESETS_KEY, encoded).apply()
    }

    private fun encode(preset: SavedFxPipelinePreset): JSONObject = JSONObject().apply {
        put("name", preset.name)
        put("audioGain", preset.snapshot.audioGain.toDouble())
        put("autoGain", preset.snapshot.autoGain)
        val savedStages = JSONArray()
        preset.snapshot.stages.forEach { stage ->
            val parameters = JSONObject()
            stage.parameters.forEach { (name, value) -> parameters.put(name, encodeValue(value)) }
            savedStages.put(JSONObject().put("effectId", stage.effectId).put("parameters", parameters))
        }
        put("stages", savedStages)
    }

    private fun decode(json: JSONObject): SavedFxPipelinePreset {
        val name = json.getString("name").trim()
        require(name.isNotEmpty() && name.length <= MAX_NAME_LENGTH)
        val stageArray = json.getJSONArray("stages")
        require(stageArray.length() <= MAX_CHAIN_ITEMS)
        val stages = (0 until stageArray.length()).map { index ->
            val stageJson = stageArray.getJSONObject(index)
            val effectId = stageJson.getString("effectId")
            val descriptor = pipeline.descriptor(effectId) ?: error("Unavailable effect $effectId")
            val storedParameters = stageJson.optJSONObject("parameters") ?: JSONObject()
            val parameters = linkedMapOf<String, FxParameterValue>()
            val keys = storedParameters.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val parameter = descriptor.parameters.firstOrNull { it.name == key }
                    ?: error("Unknown parameter $key on $effectId")
                parameters[key] = decodeValue(parameter.type, storedParameters.get(key))
            }
            FxPipelineStageSnapshot(effectId, parameters)
        }
        val gain = json.optDouble("audioGain", 1.0).toFloat()
        require(gain.isFinite() && gain in 0f..4f)
        return SavedFxPipelinePreset(
            name = name,
            snapshot = FxPipelineSnapshot(stages, gain, json.optBoolean("autoGain", false)),
        )
    }

    private fun encodeValue(value: FxParameterValue): Any = when (value) {
        is FxParameterValue.FloatValue -> value.value.toDouble()
        is FxParameterValue.IntValue -> value.value
        is FxParameterValue.BoolValue -> value.value
        is FxParameterValue.EnumValue -> value.value
        is FxParameterValue.VectorValue -> JSONArray().also { array -> value.values.forEach { array.put(it.toDouble()) } }
    }

    private fun decodeValue(type: FxParameterType, value: Any): FxParameterValue = when (type) {
        FxParameterType.FLOAT -> FxParameterValue.FloatValue((value as Number).toFloat())
        FxParameterType.INT -> FxParameterValue.IntValue((value as Number).toInt())
        FxParameterType.BOOLEAN -> FxParameterValue.BoolValue(value as Boolean)
        FxParameterType.ENUM -> FxParameterValue.EnumValue(value as String)
        FxParameterType.VECTOR -> {
            val array = value as JSONArray
            FxParameterValue.VectorValue((0 until array.length()).map { array.getDouble(it).toFloat() })
        }
    }

    companion object {
        private const val PREFERENCES_NAME = "visualization_presets"
        private const val PRESETS_KEY = "saved_fx_presets_v1"
        private const val RANDOMIZE_PER_TRACK_KEY = "random_preset_per_track"
        private const val RAINBOW_ROTATION_KEY = "rainbow_lightning_rotation_v1"
        private const val RAINBOW_LAYER_ORDER_KEY = "rainbow_lightning_background_hue_v1"
        private const val MAX_PRESETS = 32
        private const val MAX_NAME_LENGTH = 48
        private const val MAX_STORAGE_CHARS = 256_000
        private const val MAX_CHAIN_ITEMS = 64
    }
}
