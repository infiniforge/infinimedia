package com.infinifolder.viewer

import org.infiniforge.fx.api.BuiltinFx
import org.infiniforge.fx.api.FxEffectCategory
import org.infiniforge.fx.api.FxGraph
import org.infiniforge.fx.api.FxGraphValidator
import org.infiniforge.fx.api.FxParameterValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FxPipelineTest {
    @Test fun rainbowLightningKeepsBothBeatStagesAndCyclesHueAtTwoThirdsSpeed() {
        val pipeline = FxEffectPipeline()
        val presets = FxEffectPipeline.builtInPresets()
        val rainbow = presets.single { it.name == "Rainbow Lightning" }
        pipeline.restore(rainbow.snapshot)
        assertEquals(
            listOf("generator:fire", "generator:lightning-beat", "distort:kaleidoscope",
                "color:hue-shift", "generator:lightning-beat"),
            pipeline.currentEffects(),
        )
        assertEquals(1f, pipeline.audioGain())
        assertEquals(false, pipeline.autoGain())
        assertEquals(FxParameterValue.BoolValue(true), pipeline.stageParameters(3)["autoRotate"])
        assertEquals(FxParameterValue.IntValue(120), pipeline.stageParameters(3)["rotationSpeed"])
        FxGraphValidator.validate(pipeline.graph(hasImageSource = false), BuiltinFx.byId)
        assertTrue(pipeline.matchesPreset(rainbow.snapshot))
    }

    @Test fun randomPresetSkipsTheCurrentAndInvalidChoices() {
        val pipeline = FxEffectPipeline()
        val presets = FxEffectPipeline.builtInPresets()
        val invalid = SavedFxPipelinePreset("Invalid", FxPipelineSnapshot(listOf(FxPipelineStageSnapshot("unknown:effect"))))
        val random = kotlin.random.Random(1)
        assertTrue(pipeline.matchesLineArtPreset())
        assertTrue(pipeline.restoreRandomPreset(presets + invalid, random))
        assertTrue(pipeline.matchesPreset(presets.last().snapshot))
        assertTrue(pipeline.restoreRandomPreset(presets + invalid, random))
        assertTrue(pipeline.matchesLineArtPreset())
        assertEquals(false, pipeline.restoreRandomPreset(listOf(presets.first(), invalid), random))
    }

    @Test fun editorCanReplaceAddReorderAndRemoveAnyStage() {
        val pipeline = FxEffectPipeline()
        assertEquals(
            listOf(
                "generator:parametric-curve",
                "generator:oscilloscope",
                "generator:lightning-spectrum",
                "distort:rotozoom",
                "distort:kaleidoscope",
            ),
            pipeline.currentEffects(),
        )
        assertTrue(pipeline.availableFilters().any { it.id == "distort:kaleidoscope" })
        assertTrue(pipeline.availableFilters().any { it.id == "generator:lightning-spectrum" })

        pipeline.replaceStage(1, "display:lcd")
        pipeline.moveStage(2, 0)
        pipeline.addStage("distort:kaleidoscope")
        assertEquals(
            listOf(
                "generator:lightning-spectrum",
                "generator:parametric-curve",
                "display:lcd",
                "distort:rotozoom",
                "distort:kaleidoscope",
                "distort:kaleidoscope",
            ),
            pipeline.currentEffects(),
        )
        assertEquals("display:lcd", pipeline.removeStage(2))
        assertEquals(
            listOf(
                "generator:lightning-spectrum",
                "generator:parametric-curve",
                "distort:rotozoom",
                "distort:kaleidoscope",
                "distort:kaleidoscope",
            ),
            pipeline.currentEffects(),
        )
        pipeline.addStage("generator:fire")
        assertValidGraph(pipeline.graph())
    }

    @Test fun kaleidoscopeConsumesThePreviousChainStageOutput() {
        val pipeline = FxEffectPipeline()
        pipeline.replaceStage(1, "distort:kaleidoscope")
        val graph = pipeline.graph()

        assertEquals(
            "stage_0_generator",
            graph.connections.single { it.toNodeId == "stage_1" && it.inputPort == "image" }.fromNodeId,
        )
        assertEquals("distort:kaleidoscope", graph.nodes.single { it.id == "stage_1" }.effectId)
        assertValidGraph(graph)
    }

    @Test fun lightningIsASelectableChainStageAndBlendsAtItsPosition() {
        val pipeline = FxEffectPipeline()
        pipeline.moveStage(2, 1)
        val graph = pipeline.graph()
        val lightning = graph.nodes.single { it.effectId == "generator:lightning-spectrum" }
        val blendEdge = graph.connections.single { it.fromNodeId == lightning.id && it.inputPort == "overlay" }
        val blend = graph.nodes.single { it.id == blendEdge.toNodeId }

        assertEquals("stage_1_generator", lightning.id)
        assertEquals("stage_1_blend", blend.id)
        assertEquals("composite:blend", blend.effectId)
        assertEquals(
            "stage_0_generator",
            graph.connections.single { it.toNodeId == blend.id && it.inputPort == "base" }.fromNodeId,
        )
        assertEquals("stage_4", graph.outputNodeId)

        pipeline.moveStage(1, 2)
        val moved = pipeline.graph()
        val movedGenerator = moved.nodes.single { it.effectId == "generator:lightning-spectrum" }
        assertEquals("stage_2_generator", movedGenerator.id)
        assertEquals(
            "stage_1_blend",
            moved.connections.single { it.toNodeId == "stage_2_blend" && it.inputPort == "base" }.fromNodeId,
        )

        pipeline.removeStage(2)
        assertTrue(pipeline.graph().nodes.none { it.effectId == "generator:lightning-spectrum" })
        assertValidGraph(pipeline.graph())
    }

    @Test fun emptyChainPassesArtworkThroughWithoutAHiddenLightningGenerator() {
        val pipeline = FxEffectPipeline()
        while (pipeline.currentEffects().isNotEmpty()) pipeline.removeStage(0)
        val graph = pipeline.graph()
        assertEquals(FxGraph.SOURCE_NODE_ID, graph.outputNodeId)
        assertTrue(graph.nodes.isEmpty())
        assertTrue(graph.connections.isEmpty())
        assertEquals(null, graph.lightningOnlyFallback())
        FxGraphValidator.validate(graph, BuiltinFx.byId)
    }

    @Test fun chainRejectsInvalidIdsPositionsAndStopsAtGraphCapacity() {
        val pipeline = FxEffectPipeline()
        try { pipeline.replaceStage(0, "composite:blend"); throw AssertionError("compositor should not be a chain item") }
        catch (_: IllegalArgumentException) { }
        try { pipeline.removeStage(8); throw AssertionError("out-of-range removal should fail") }
        catch (_: IllegalArgumentException) { }

        var reachedGraphCapacity = false
        while (!reachedGraphCapacity) {
            try {
                pipeline.addStage("core:passthrough")
            } catch (_: IllegalArgumentException) {
                reachedGraphCapacity = true
            }
        }
        assertTrue("the editor must allow substantially more than twelve chain items", pipeline.currentEffects().size > 12)
        assertTrue(pipeline.currentEffects().size <= FxEffectPipeline.MAX_STAGES)
        assertValidGraph(pipeline.graph())
        val sizeAtCapacity = pipeline.currentEffects().size
        try { pipeline.addStage("core:passthrough"); throw AssertionError("graph capacity should be enforced") }
        catch (_: IllegalArgumentException) { }
        assertEquals(sizeAtCapacity, pipeline.currentEffects().size)
    }

    @Test fun lightningSpectrumUsesGenericLibraryParametersAndDefaults() {
        val node = FxEffectPipeline().graph().nodes.single { it.effectId == "generator:lightning-spectrum" }
        assertEquals(2.6f, (node.parameters.getValue("gain") as FxParameterValue.FloatValue).value)
        assertEquals(.88f, (node.parameters.getValue("maxHeight") as FxParameterValue.FloatValue).value)
        assertEquals(.14f, (node.parameters.getValue("barGap") as FxParameterValue.FloatValue).value)
        assertEquals(.9f, (node.parameters.getValue("glow") as FxParameterValue.FloatValue).value)
        assertEquals(.04f, (node.parameters.getValue("idleHeight") as FxParameterValue.FloatValue).value)
    }

    @Test fun boltAndBeatCanBeSavedAsSeparateGeneratorStages() {
        val bolt = "generator:lightning-bolt"
        val beat = "generator:lightning-beat"
        val color = FxParameterValue.VectorValue(listOf(.9f, .15f, .03f))
        val pipeline = FxEffectPipeline()
        pipeline.restore(FxPipelineSnapshot(listOf(
            FxPipelineStageSnapshot(beat, mapOf("afterglowColor" to color)),
            FxPipelineStageSnapshot(bolt),
        )))

        val restored = FxEffectPipeline()
        restored.restore(pipeline.snapshot())
        assertEquals(listOf(beat, bolt), restored.currentEffects())
        val graph = restored.graph(hasImageSource = false)
        FxGraphValidator.validate(graph, BuiltinFx.byId)
        assertEquals(beat, graph.lightningOnlyFallback()?.nodes?.single()?.effectId)
        assertEquals(color, graph.nodes.single { it.effectId == beat }.parameters["afterglowColor"])
        assertTrue(graph.connections.any { it.inputPort == "overlay" })
    }

    @Test fun lightningOnlyFallbackIsValidAndUsesTheChainGeneratorsStyle() {
        val graph = FxEffectPipeline().graph()
        val fallback = requireNotNull(graph.lightningOnlyFallback())
        FxGraphValidator.validate(fallback, BuiltinFx.byId)
        assertEquals("generator:lightning-spectrum", fallback.nodes.single().effectId)
        assertEquals("lightning_fallback", fallback.outputNodeId)
        assertEquals(
            graph.nodes.single { it.effectId == "generator:lightning-spectrum" }.parameters,
            fallback.nodes.single().parameters,
        )
    }

    @Test fun lightningEditorParametersReachItsChainGeneratorNode() {
        val pipeline = FxEffectPipeline()
        pipeline.updateLightningSpectrumStyle(
            LightningSpectrumStyle(gain = 3.4f, maxHeight = .72f, barGap = .2f, glow = 1.2f, idleHeight = .08f),
        )
        val node = pipeline.graph().nodes.single { it.effectId == "generator:lightning-spectrum" }
        assertEquals(3.4f, (node.parameters.getValue("gain") as FxParameterValue.FloatValue).value)
        assertEquals(.72f, (node.parameters.getValue("maxHeight") as FxParameterValue.FloatValue).value)
        assertEquals(.2f, (node.parameters.getValue("barGap") as FxParameterValue.FloatValue).value)
        assertEquals(1.2f, (node.parameters.getValue("glow") as FxParameterValue.FloatValue).value)
        assertEquals(.08f, (node.parameters.getValue("idleHeight") as FxParameterValue.FloatValue).value)
    }

    @Test fun effectParametersAreAppliedPerStageAndFollowItemsWhenMoved() {
        val pipeline = FxEffectPipeline()
        pipeline.updateStageParameter(3, "zoom", FxParameterValue.FloatValue(1.7f))
        pipeline.replaceStage(4, "display:crt")
        val apertureValue = BuiltinFx.byId.getValue("display:crt").parameters
            .single { it.name == "mask" }.enumValues.first { it == "aperture" || it == "aperture_grille" }
        pipeline.updateStageParameter(4, "mask", FxParameterValue.EnumValue(apertureValue))

        var graph = pipeline.graph()
        assertEquals(
            1.7f,
            (graph.nodes.single { it.id == "stage_3" }.parameters.getValue("zoom") as FxParameterValue.FloatValue).value,
        )
        assertEquals(
            apertureValue,
            (graph.nodes.single { it.id == "stage_4" }.parameters.getValue("mask") as FxParameterValue.EnumValue).value,
        )

        pipeline.moveStage(4, 3)
        graph = pipeline.graph()
        assertEquals(
            apertureValue,
            (graph.nodes.single { it.id == "stage_3" }.parameters.getValue("mask") as FxParameterValue.EnumValue).value,
        )
        assertEquals(
            1.7f,
            (graph.nodes.single { it.id == "stage_4" }.parameters.getValue("zoom") as FxParameterValue.FloatValue).value,
        )
    }

    @Test fun existingAnalyzerLevelsMapToNormalizedFxMetadata() {
        val metadata = FxAudioMetadataAdapter.snapshot(
            bands = FloatArray(16) { it / 15f },
            vu = floatArrayOf(.3f, .4f, .8f, .6f),
            timestampNanos = 123L,
            bpm = 127f,
            onset = org.infiniforge.fx.api.FxAudioEvent(id = 3L, timestampNanos = 120L, strength = .7f),
        )
        assertEquals(123L, metadata.timestampNanos)
        assertEquals(127f, metadata.bpm!!, .0001f)
        assertEquals(3L, metadata.onsetEvents.single().id)
        assertEquals(kotlin.math.sqrt(.125f), metadata.rms, .0001f)
        assertEquals(.8f, metadata.peak, .0001f)
        assertEquals((0f + 1f / 15f + 2f / 15f + 3f / 15f) / 4f, metadata.lowEnergy, .0001f)
        assertEquals(((4f + 5f + 6f + 7f + 8f + 9f) / 15f) / 6f, metadata.midEnergy, .0001f)
        assertEquals(12.5f / 15f, metadata.highEnergy, .0001f)
    }

    private fun assertValidGraph(graph: FxGraph) {
        FxGraphValidator.validate(graph, BuiltinFx.byId)
        graph.nodes.filter { BuiltinFx.byId.getValue(it.effectId).category == FxEffectCategory.GENERATOR }.forEach { generator ->
            val overlay = graph.connections.singleOrNull { it.fromNodeId == generator.id && it.inputPort == "overlay" }
            if (overlay != null) {
                assertEquals("composite:blend", graph.nodes.single { it.id == overlay.toNodeId }.effectId)
            } else {
                assertTrue(generator.id == graph.outputNodeId || graph.connections.any { it.fromNodeId == generator.id })
            }
        }
    }
}
