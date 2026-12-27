/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.crimera.patches.newx.misc.navbar

import app.crimera.bytecode.insertHook
import app.crimera.bytecode.methodReference
import app.crimera.patches.common.requireExactlyOne
import app.crimera.patches.common.scopedMatchAll
import app.crimera.patches.newx.misc.extension.newXExtensionPatch
import app.crimera.patches.newx.misc.extension.newXInitHook
import app.crimera.patches.newx.misc.featureflags.featureFlagPatch
import app.crimera.patches.newx.utils.Constants.COMPATIBILITY_NEW_X
import app.crimera.patches.newx.utils.Constants.EXTENSION_PACKAGE
import app.crimera.patches.newx.utils.setNewXFeatureFlag
import app.crimera.patches.newx.utils.unsupportedOnMount
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.checkCast
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.literal
import app.morphe.patcher.methodCall
import app.morphe.patcher.patch.Compatibility
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.classDefBy
import app.morphe.patcher.patch.patch
import app.morphe.patcher.util.getReference
import app.morphe.patcher.util.p0Register
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import app.morphe.patcher.util.registersUsed
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.TypeReference

internal const val GLASS_NAV_BAR = "$EXTENSION_PACKAGE/misc/GlassNavBar;"
private const val GLASS_SCOPE = "Lcom/x/ui/common/glass/"
private const val RANGES = "Lkotlin/ranges/RangesKt;"
private const val NUMBER = "Ljava/lang/Number;"

/** How much NewX enlarges the selected icon and, while it is held, the lens behind it. */
private const val ICON_GROWTH = 0.15690005f
private const val LENS_GROWTH = 0.12f

/** As large as the lens can get without being cut off by the bar. */
private const val LENS_GROWTH_ZOOMED = 0.14f

/** Movement of a finger that slides along the bar. Shares its class with unrelated lambdas. */
private object GlassDragFingerprint : Fingerprint(
    name = "invoke",
    parameters = listOf("Ljava/lang/Object;"),
    returnType = "Ljava/lang/Object;",
    filters = listOf(
        checkCast("Lkotlin/jvm/internal/Ref\$BooleanRef;"),
        checkCast(GLASS_SCOPE),
        methodCall(definingClass = "Ljava/lang/Float;", name = "floatValue"),
        methodCall(definingClass = RANGES, name = "coerceAtLeast", parameters = listOf("I", "I")),
        methodCall(definingClass = RANGES, name = "coerceIn", parameters = listOf("F", "F", "F")),
    ),
)

private object GlassIconScaleFingerprint : Fingerprint(
    name = "invoke",
    parameters = emptyList(),
    returnType = "Ljava/lang/Object;",
    filters = listOf(
        checkCast(GLASS_SCOPE),
        literal(ICON_GROWTH.toRawBits()),
    ),
)

private object GlassLensFingerprint : Fingerprint(
    name = "invoke",
    parameters = listOf("Ljava/lang/Object;"),
    returnType = "Ljava/lang/Object;",
    filters = listOf(
        checkCast(GLASS_SCOPE),
        literal(LENS_GROWTH.toRawBits()),
        methodCall(definingClass = "Landroidx/compose/ui/graphics/drawscope/"),
    ),
)

private fun Int.requireFourBit(label: String): Int =
    takeIf { it in 0..15 } ?: throw PatchException("NewX glass $label register v$this does not fit")

/** Ticks whenever the lens reaches another tab. */
private fun installSlideHaptics() {
    val match = requireExactlyOne("NewX glass bar drag handler", GlassDragFingerprint.scopedMatchAll())
    val method = match.method
    val gesture = match.instructionMatches[0].getInstruction<OneRegisterInstruction>().registerA
    val stateIndex = match.instructionMatches[1].index
    val positionResult = match.instructionMatches.last().index + 1

    val code = method.instructions
    // The first integer converted to a float is the tab the gesture started on.
    val startIndex = (stateIndex until positionResult).firstOrNull { code[it].opcode == Opcode.INT_TO_FLOAT }
        ?: throw PatchException("NewX glass bar drag handler has no start tab")
    if (startIndex >= match.instructionMatches[3].index || code[positionResult].opcode != Opcode.MOVE_RESULT) {
        throw PatchException("NewX glass bar drag handler has an unexpected shape")
    }
    val start = (code[startIndex] as TwoRegisterInstruction).registerB.requireFourBit("start tab")
    val position = (code[positionResult] as OneRegisterInstruction).registerA.requireFourBit("position")

    method.addInstructions(positionResult + 1, "invoke-static { v$position }, $GLASS_NAV_BAR->dragTo(F)V")
    method.addInstructions(
        startIndex,
        "invoke-static { v${gesture.requireFourBit("gesture")}, v$start }, " +
            "$GLASS_NAV_BAR->dragFrom(Ljava/lang/Object;I)V",
    )
}

/** Lets the icons under the lens grow while the bar is held, on top of the size of the selected icon. */
private fun installIconZoom() {
    val match = requireExactlyOne("NewX glass bar icon scale", GlassIconScaleFingerprint.scopedMatchAll())
    val method = match.method
    val growthIndex = match.instructionMatches.last().index
    val code = method.instructions
    // Unrelated lambdas share this method, so take the cast that belongs to the branch with the literal.
    val castIndex = (growthIndex downTo 0).first {
        code[it].opcode == Opcode.CHECK_CAST && code[it].getReference<TypeReference>()
            ?.type?.startsWith(GLASS_SCOPE) == true
    }
    val state = (code[castIndex] as OneRegisterInstruction).registerA
    val positionIndex = (castIndex until growthIndex).first {
        code[it].opcode == Opcode.IGET_OBJECT &&
            code[it].getReference<FieldReference>()?.definingClass?.startsWith(GLASS_SCOPE) == true
    }
    val position = code[positionIndex].getReference<FieldReference>()!!
    val readValue = code[positionIndex + 1].getReference<MethodReference>()
        ?: throw PatchException("NewX glass bar position is not read by a call")

    // The gesture state holds two animated values: where the lens is, and how far it is lifted.
    val lift = requireExactlyOne(
        "NewX glass bar lift",
        classDefBy(position.definingClass).fields.filter {
            it.type == position.type && it.name != position.name && !AccessFlags.STATIC.isSet(it.accessFlags)
        },
    )

    val end = (growthIndex until code.size).first { code[it].opcode == Opcode.RETURN_OBJECT }
    val used = (castIndex..end).flatMap { code[it].registersUsed }.toSet()
    val free = (0 until minOf(method.p0Register, 16)).firstOrNull { it !in used }
        ?: throw PatchException("NewX glass bar icon scale has no free register")
    val growth = (code[growthIndex] as OneRegisterInstruction).registerA.requireFourBit("growth")

    method.addInstructions(
        growthIndex + 1,
        """
            invoke-static { v$growth, v$free }, $GLASS_NAV_BAR->iconZoom(FF)F
            move-result v$growth
        """,
    )
    method.addInstructions(
        castIndex + 1,
        """
            iget-object v$free, v${state.requireFourBit("state")}, $lift
            invoke-virtual { v$free }, $readValue
            move-result-object v$free
            check-cast v$free, $NUMBER
            invoke-virtual { v$free }, $NUMBER->floatValue()F
            move-result v$free
        """,
    )
}

private fun MutableMethod.replaceFloat(index: Int, value: Float) {
    val register = (instructions[index] as OneRegisterInstruction).registerA
    replaceInstruction(index, "const v$register, 0x${value.toRawBits().toString(16)}")
}

@Suppress("unused")
val liquidGlassNavBarPatch =
    patch(
        name = "NewX: Liquid glass navigation bar",
        description = "Turns on NewX's floating navigation bar, made of liquid glass that bends the content behind it. " +
            "Adds haptics and a stronger zoom while sliding along it. The glass requires Android 13 or later.",
    ) {
        unsupportedOnMount()
        // The glass bar is an unreleased feature of X, so only the version it was checked on is offered.
        compatibleWith(
            Compatibility(
                name = "NewX",
                packageName = "com.twitter.android",
                apkFileType = COMPATIBILITY_NEW_X.apkFileType,
                appIconColor = COMPATIBILITY_NEW_X.appIconColor,
                targets = COMPATIBILITY_NEW_X.targets.filter { it.version == "12.53.0-prod.01" },
            ),
        )
        category("NewX patches")
        dependsOn(newXExtensionPatch, featureFlagPatch)

        execute {
            setNewXFeatureFlag("android_x_lite_glass_bottom_nav_enabled", enabled = true)
            // Without the recorded content there is nothing the glass could show.
            setNewXFeatureFlag("x_android_performance_skip_haze_source_when_blur_off_enabled", enabled = false)

            // The glass has to find the window of the bar.
            newXInitHook.fingerprint.method.apply {
                insertHook(0, relocateBranchTargets = false) {
                    invokeStatic(
                        methodReference("$EXTENSION_PACKAGE/utils/NewXUtils;->initialize(Landroid/content/Context;)V"),
                        p0Register,
                    )
                }
            }

            installSlideHaptics()
            installIconZoom()

            val lens = requireExactlyOne("NewX glass bar lens", GlassLensFingerprint.scopedMatchAll())
            val growthIndex = lens.instructionMatches[1].index
            lens.method.replaceFloat(growthIndex, LENS_GROWTH_ZOOMED)
            installLiquidGlassMaterial(lens.method, growthIndex)

            val tabData = validateNewXNavBarTabData(
                requireExactlyOne("NewX tabData builder", NewXTabDataFingerprint.scopedMatchAll()),
            )
            resolveTabChangeMethods(tabData).forEach { method ->
                method.addInstructions(0, "invoke-static { }, $GLASS_NAV_BAR->tabChosen()V")
            }
        }
    }
