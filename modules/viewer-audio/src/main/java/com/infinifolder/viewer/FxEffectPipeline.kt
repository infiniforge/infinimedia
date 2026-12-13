package com.infinifolder.viewer

import org.infiniforge.fx.api.BuiltinFx
import org.infiniforge.fx.api.FxConnection
import org.infiniforge.fx.api.FxEffectCategory
import org.infiniforge.fx.api.FxEffectDescriptor
import org.infiniforge.fx.api.FxGraph
import org.infiniforge.fx.api.FxGraphValidator
import org.infiniforge.fx.api.FxNode
import org.infiniforge.fx.api.FxParameterValue

internal data class FxPipelineStageSnapshot(
    val effectId: String,
    val parameters: Map<String, FxParameterValue> = emptyMap(),
)

internal data class FxPipelineSnapshot(
    val stages: List<FxPipelineStageSnapshot>,
    val audioGain: Float = 1f,
    val autoGain: Boolean = false,
)

/** App-owned, ordered image-effect chain. Generator stages blend over the current image. */
internal class FxEffectPipeline {
    private data class Stage(
        var effectId: String,
        val parameters: MutableMap<String, FxParameterValue> = mutableMapOf(),
    )

    private val imageGenerator = FxEffectDescriptor(
        id = IMAGE_GENERATOR_ID,
        version = 1,
        title = "Image generator · current artwork",
        description = "Draws the current visual bitmap over the preceding chain output. Width 1.0 fills the output width; smaller values use that fraction while preserving the image aspect ratio.",
        category = FxEffectCategory.GENERATOR,
        inputPorts = emptyList(),
        parameters = listOf(
            org.infiniforge.fx.api.FxParameterDescriptor(
                name = "widthScale",
                type = org.infiniforge.fx.api.FxParameterType.FLOAT,
                defaultValue = FxParameterValue.FloatValue(1f),
                minimum = .1f,
                maximum = 1f,
                units = "output width",
                description = "Image width as a fraction of the output width; height follows the bitmap aspect ratio.",
            ),
        ),
    )
    private val appDescriptors = BuiltinFx.descriptors.map { descriptor ->
        if (descriptor.id == "distort:rotozoom") descriptor.copy(
            title = "Rotozoom",
            description = "Rotates and zooms the image produced by the preceding chain item.",
        ) else descriptor
    }
    private val descriptorsById = appDescriptors.associateBy { it.id } + (IMAGE_GENERATOR_ID to imageGenerator)
    private val selectableEffects = appDescriptors.filter { descriptor ->
        descriptor.category != FxEffectCategory.COMPOSITOR
    } + imageGenerator
    private val selectableIds = selectableEffects.mapTo(HashSet()) { it.id }
    private var lightningStyle = LightningSpectrumStyle()
    private val stages = mutableListOf(
        Stage("generator:parametric-curve"),
        Stage("generator:oscilloscope"),
        lightningStage(),
        Stage("distort:rotozoom"),
        Stage("distort:kaleidoscope"),
    )
    private var audioGain = 1f
    private var autoGain = false
    private var graphRevision = 0L

    @Synchronized
    fun availableFilters(): List<FxEffectDescriptor> = selectableEffects

    @Synchronized
    fun currentEffects(): List<String> = stages.map { it.effectId }

    @Synchronized
    fun snapshot(): FxPipelineSnapshot = FxPipelineSnapshot(
        stages = stages.map { stage -> FxPipelineStageSnapshot(stage.effectId, parameterValues(stage)) },
        audioGain = audioGain,
        autoGain = autoGain,
    )

    @Synchronized
    fun restore(snapshot: FxPipelineSnapshot) {
        require(snapshot.audioGain.isFinite() && snapshot.audioGain in 0f..4f) {
            "Audio gain must be between 0.0 and 4.0"
        }
        require(snapshot.stages.size <= FxGraph.MAX_NODES) { "Preset contains too many chain items" }
        val restored = snapshot.stages.map { saved ->
            require(saved.effectId in selectableIds) { "Preset contains an unavailable effect: ${saved.effectId}" }
            val descriptor = descriptorsById.getValue(saved.effectId)
            val values = descriptor.parameters.associate { parameter ->
                parameter.name to (saved.parameters[parameter.name] ?: parameter.defaultValue)
            } + saved.parameters.filterKeys { key -> descriptor.parameters.none { it.name == key } }
            Stage(saved.effectId, FxGraphValidator.validateParameters(descriptor, values).toMutableMap())
        }.toMutableList()
        val previousStages = stages.toList()
        val previousGain = audioGain
        val previousAutoGain = autoGain
        stages.clear()
        stages.addAll(restored)
        audioGain = snapshot.audioGain
        autoGain = snapshot.autoGain
        try {
            requireGraphCapacity()
        } catch (failure: RuntimeException) {
            stages.clear()
            stages.addAll(previousStages)
            audioGain = previousGain
            autoGain = previousAutoGain
            throw failure
        }
        stages.firstOrNull { it.effectId == "generator:lightning-spectrum" }?.let { lightning ->
            lightningStyle = parameterValues(lightning).toLightningSpectrumStyle()
        }
        graphRevision++
    }

    @Synchronized
    fun setAudioGain(value: Float) {
        require(value.isFinite() && value in 0f..4f) { "Audio gain must be between 0.0 and 4.0" }
        audioGain = value
    }

    @Synchronized
    fun audioGain(): Float = audioGain

    @Synchronized
    fun setAutoGain(enabled: Boolean) {
        autoGain = enabled
    }

    @Synchronized
    fun autoGain(): Boolean = autoGain

    @Synchronized
    fun descriptor(effectId: String): FxEffectDescriptor? = descriptorsById[effectId]

    @Synchronized
    fun useLineArtPreset() = restore(lineArtPreset())

    fun matchesLineArtPreset(): Boolean = matchesPreset(lineArtPreset())

    @Synchronized
    fun matchesPreset(preset: FxPipelineSnapshot): Boolean {
        if (stages.size != preset.stages.size || audioGain != preset.audioGain || autoGain != preset.autoGain) return false
        return stages.zip(preset.stages).all { (stage, saved) ->
            stage.effectId == saved.effectId &&
                parameterValues(stage) == runCatching {
                    FxGraphValidator.validateParameters(descriptorsById.getValue(stage.effectId), saved.parameters)
                }.getOrNull()
        }
    }

    @Synchronized
    fun restoreRandomPreset(presets: List<SavedFxPipelinePreset>, random: kotlin.random.Random = kotlin.random.Random.Default): Boolean =
        presets.distinctBy { it.snapshot }.shuffled(random).asSequence()
            .filterNot { matchesPreset(it.snapshot) }
            .any { runCatching { restore(it.snapshot) }.isSuccess }

    @Synchronized
    fun replaceStage(index: Int, effectId: String) {
        require(index in stages.indices) { "Effect-chain item $index does not exist" }
        require(effectId in selectableIds) { "Effect $effectId is not available as an image-chain effect" }
        val previous = stages[index]
        stages[index] = createStage(effectId)
        try {
            requireGraphCapacity()
        } catch (failure: RuntimeException) {
            stages[index] = previous
            throw failure
        }
        graphRevision++
    }

    @Synchronized
    fun addStage(effectId: String): Int = insertStage(stages.size, effectId)

    @Synchronized
    fun insertStage(index: Int, effectId: String): Int {
        require(index in 0..stages.size) { "Effect-chain position is out of range" }
        require(effectId in selectableIds) { "Effect $effectId is not available as an image-chain effect" }
        val stage = createStage(effectId)
        stages.add(index, stage)
        try {
            requireGraphCapacity()
        } catch (failure: RuntimeException) {
            stages.removeAt(index)
            throw failure
        }
        graphRevision++
        return index
    }

    @Synchronized
    fun removeStage(index: Int): String {
        require(index in stages.indices) { "Effect-chain item $index does not exist" }
        graphRevision++
        return stages.removeAt(index).effectId
    }

    @Synchronized
    fun moveStage(fromIndex: Int, toIndex: Int) {
        require(fromIndex in stages.indices && toIndex in stages.indices) { "Effect-chain position is out of range" }
        if (fromIndex == toIndex) return
        val stage = stages.removeAt(fromIndex)
        stages.add(toIndex, stage)
        try {
            requireGraphCapacity()
        } catch (failure: RuntimeException) {
            stages.removeAt(toIndex)
            stages.add(fromIndex, stage)
            throw failure
        }
        graphRevision++
    }

    @Synchronized
    fun stageParameters(index: Int): Map<String, FxParameterValue> {
        require(index in stages.indices) { "Effect-chain item $index does not exist" }
        return parameterValues(stages[index])
    }

    @Synchronized
    fun updateStageParameter(index: Int, name: String, value: FxParameterValue) {
        require(index in stages.indices) { "Effect-chain item $index does not exist" }
        val stage = stages[index]
        val descriptor = descriptorsById.getValue(stage.effectId)
        val validated = FxGraphValidator.validateParameters(descriptor, parameterValues(stage) + (name to value))
        stage.parameters[name] = validated.getValue(name)
        if (stage.effectId == IMAGE_GENERATOR_ID && name == "widthScale") {
            val sharedWidthScale = validated.getValue(name)
            stages.filter { it.effectId == IMAGE_GENERATOR_ID }.forEach { imageStage ->
                imageStage.parameters[name] = sharedWidthScale
            }
        }
        if (stage.effectId == "generator:lightning-spectrum") {
            lightningStyle = validated.toLightningSpectrumStyle()
        }
        graphRevision++
    }

    @Synchronized
    fun imageGeneratorWidthScale(): Float {
        val stage = stages.firstOrNull { it.effectId == IMAGE_GENERATOR_ID } ?: return 1f
        return (parameterValues(stage).getValue("widthScale") as FxParameterValue.FloatValue).value
    }

    @Synchronized
    fun lightningSpectrumStyle(): LightningSpectrumStyle {
        val stage = stages.firstOrNull { it.effectId == "generator:lightning-spectrum" }
        return stage?.let(::parameterValues)?.toLightningSpectrumStyle() ?: lightningStyle
    }

    @Synchronized
    fun updateLightningSpectrumStyle(value: LightningSpectrumStyle) {
        lightningStyle = value
        stages.filter { it.effectId == "generator:lightning-spectrum" }.forEach { stage ->
            stage.parameters.putAll(value.toParameters())
        }
        graphRevision++
    }

    @Synchronized
    fun graph(hasImageSource: Boolean = true): FxGraph {
        val nodes = mutableListOf<FxNode>()
        val connections = mutableListOf<FxConnection>()
        var current = FxGraph.SOURCE_NODE_ID
        var hasCurrentOutput = false
        stages.forEachIndexed { index, stage ->
            val effectId = stage.effectId
            if (effectId == IMAGE_GENERATOR_ID && !hasImageSource) return@forEachIndexed
            val descriptor = descriptorsById.getValue(effectId)
            if (descriptor.category == FxEffectCategory.GENERATOR) {
                val generator = "stage_${index}_generator"
                if (effectId == IMAGE_GENERATOR_ID) {
                    // The current bitmap is read only by this explicit image-generator stage.
                    nodes += FxNode(generator, "core:passthrough")
                    connections += FxConnection(FxGraph.SOURCE_NODE_ID, generator, "image")
                } else {
                    nodes += FxNode(generator, effectId, parameterValues(stage))
                }
                if (!hasCurrentOutput) {
                    current = generator
                    hasCurrentOutput = true
                } else {
                    val blend = "stage_${index}_blend"
                    nodes += FxNode(blend, "composite:blend")
                    connections += FxConnection(current, blend, "base")
                    connections += FxConnection(generator, blend, "overlay")
                    current = blend
                }
            } else {
                // Filters consume a prior chain result. Album art enters only through
                // generator:image, never as the implicit source of the first filter.
                if (!hasCurrentOutput) return@forEachIndexed
                val node = "stage_$index"
                nodes += FxNode(node, effectId, parameterValues(stage))
                connections += FxConnection(current, node, "image")
                current = node
            }
        }
        return FxGraph(
            name = "infinimedia-fx-$graphRevision",
            nodes = nodes,
            connections = connections,
            outputNodeId = current,
        )
    }

    private fun createStage(effectId: String): Stage = when (effectId) {
        "generator:lightning-spectrum" -> lightningStage()
        IMAGE_GENERATOR_ID -> {
            val widthScale = stages.firstOrNull { it.effectId == IMAGE_GENERATOR_ID }
                ?.let(::parameterValues)?.get("widthScale")
            Stage(
                effectId = effectId,
                parameters = widthScale?.let { mutableMapOf("widthScale" to it) } ?: mutableMapOf(),
            )
        }
        else -> Stage(effectId)
    }

    private fun requireGraphCapacity() {
        require(stages.size <= FxGraph.MAX_NODES) {
            "This chain exceeds libinfinifx's bounded ${FxGraph.MAX_NODES}-item graph capacity."
        }
        val candidate = graph()
        require(candidate.nodes.size <= FxGraph.MAX_NODES && candidate.connections.size <= FxGraph.MAX_CONNECTIONS) {
            "This chain exceeds libinfinifx capacity (${FxGraph.MAX_NODES} nodes and ${FxGraph.MAX_CONNECTIONS} connections). Remove an item or simplify the chain."
        }
    }

    private fun lightningStage() = Stage(
        effectId = "generator:lightning-spectrum",
        parameters = lightningStyle.toParameters().toMutableMap(),
    )

    private fun parameterValues(stage: Stage): Map<String, FxParameterValue> {
        val descriptor = descriptorsById.getValue(stage.effectId)
        return descriptor.parameters.associate { parameter ->
            parameter.name to (stage.parameters[parameter.name] ?: parameter.defaultValue)
        }
    }

    private fun LightningSpectrumStyle.toParameters() = mapOf(
        "gain" to FxParameterValue.FloatValue(gain),
        "maxHeight" to FxParameterValue.FloatValue(maxHeight),
        "barGap" to FxParameterValue.FloatValue(barGap),
        "glow" to FxParameterValue.FloatValue(glow),
        "idleHeight" to FxParameterValue.FloatValue(idleHeight),
    )

    private fun Map<String, FxParameterValue>.toLightningSpectrumStyle() = LightningSpectrumStyle(
        gain = (getValue("gain") as FxParameterValue.FloatValue).value,
        maxHeight = (getValue("maxHeight") as FxParameterValue.FloatValue).value,
        barGap = (getValue("barGap") as FxParameterValue.FloatValue).value,
        glow = (getValue("glow") as FxParameterValue.FloatValue).value,
        idleHeight = (getValue("idleHeight") as FxParameterValue.FloatValue).value,
    )

    companion object {
        const val LINE_ART_PRESET_NAME = "Audio Line Art"

        fun lineArtPreset() = FxPipelineSnapshot(
            stages = listOf(
                FxPipelineStageSnapshot("generator:parametric-curve"),
                FxPipelineStageSnapshot("generator:oscilloscope"),
                FxPipelineStageSnapshot("generator:lightning-spectrum"),
                FxPipelineStageSnapshot("distort:rotozoom"),
                FxPipelineStageSnapshot("distort:kaleidoscope"),
            ),
            audioGain = 1f,
            autoGain = false,
        )

        const val RAINBOW_LIGHTNING_PRESET_NAME = "Rainbow Lightning"
        const val RAINBOW_ROTATION_SPEED = 120
        val rainbowLightningEffects = listOf(
            "generator:fire",
            "generator:lightning-beat",
            "distort:kaleidoscope",
            "color:hue-shift",
            "generator:lightning-beat",
        )

        fun builtInPresets(): List<SavedFxPipelinePreset> = listOf(
            SavedFxPipelinePreset(LINE_ART_PRESET_NAME, lineArtPreset()),
            SavedFxPipelinePreset(
                RAINBOW_LIGHTNING_PRESET_NAME,
                FxPipelineSnapshot(rainbowLightningEffects.map { id ->
                    if (id == "color:hue-shift") FxPipelineStageSnapshot(id, mapOf(
                        "autoRotate" to FxParameterValue.BoolValue(true),
                        "rotationSpeed" to FxParameterValue.IntValue(RAINBOW_ROTATION_SPEED),
                    )) else FxPipelineStageSnapshot(id)
                }),
            ),
        )

        /** Legacy source compatibility; actual capacity follows FxGraph node/connection bounds. */
        const val MAX_STAGES = FxGraph.MAX_NODES
        const val IMAGE_GENERATOR_ID = "generator:image"
    }
}

internal data class LightningSpectrumStyle(
    val gain: Float = 2.6f,
    val maxHeight: Float = .88f,
    val barGap: Float = .14f,
    val glow: Float = .9f,
    val idleHeight: Float = .04f,
)

/** A narrow recovery graph keeps the first lightning generator available if the chain fails. */
internal fun FxGraph.lightningOnlyFallback(): FxGraph? {
    val lightning = nodes.firstOrNull {
        it.effectId == "generator:lightning-spectrum" || it.effectId == "generator:lightning-bolt" ||
            it.effectId == "generator:lightning-beat"
    } ?: return null
    return FxGraph(
        name = "infinimedia-lightning-fallback",
        nodes = listOf(lightning.copy(id = "lightning_fallback")),
        connections = emptyList(),
        outputNodeId = "lightning_fallback",
    )
}
