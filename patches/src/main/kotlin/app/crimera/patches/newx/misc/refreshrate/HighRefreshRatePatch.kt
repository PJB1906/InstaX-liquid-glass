/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.crimera.patches.newx.misc.refreshrate

import app.crimera.bytecode.insertHook
import app.crimera.bytecode.methodReference
import app.crimera.patches.common.scopedMatchAll
import app.crimera.patches.newx.misc.extension.newXExtensionPatch
import app.crimera.patches.newx.misc.extension.newXInitHook
import app.crimera.patches.newx.utils.Constants.COMPATIBILITY_NEW_X
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.fieldAccess
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.patch
import app.morphe.patcher.util.getReference
import app.morphe.patcher.util.p0Register
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference

private const val EXTENSION = "Lapp/morphe/extension/crimera/DisplayRefreshRate;"
private const val LAYOUT_PARAMS = "Landroid/view/WindowManager\$LayoutParams;"

/** NewX only asks for a high rate in parts of the app and resets the window to the default everywhere else. */
private object PreferredModeFingerprint : Fingerprint(
    filters = listOf(
        fieldAccess(opcode = Opcode.IPUT, definingClass = LAYOUT_PARAMS, name = "preferredDisplayModeId"),
        fieldAccess(opcode = Opcode.IPUT, definingClass = LAYOUT_PARAMS, name = "preferredRefreshRate"),
    ),
)

/** Lets the extension replace the values that NewX is about to give to a window. */
private fun keepHighestMode() {
    val matches = PreferredModeFingerprint.scopedMatchAll()
    if (matches.isEmpty()) throw PatchException("NewX refresh rate control not found")
    matches.map { it.method }.distinct().forEach { method ->
        method.instructions.withIndex().filter { (_, instruction) ->
            instruction.opcode == Opcode.IPUT &&
                instruction.getReference<FieldReference>()?.definingClass == LAYOUT_PARAMS
        }.reversed().forEach { (index, instruction) ->
            val value = (instruction as TwoRegisterInstruction).registerA
            val hook = when (instruction.getReference<FieldReference>()!!.name) {
                "preferredDisplayModeId" -> "mode(I)I"
                "preferredRefreshRate" -> "rate(F)F"
                else -> return@forEach
            }
            method.addInstructions(
                index,
                """
                    invoke-static/range { v$value .. v$value }, $EXTENSION->$hook
                    move-result v$value
                """,
            )
        }
    }
}

@Suppress("unused")
val newXHighRefreshRatePatch =
    patch(
        name = "NewX: High refresh rate",
        description = "Asks Android to run the display at its highest refresh rate while the app is open, for example 120 Hz. " +
            "Uses more battery.",
    ) {
        compatibleWith(COMPATIBILITY_NEW_X)
        category("NewX patches")
        dependsOn(newXExtensionPatch)

        execute {
            newXInitHook.fingerprint.method.apply {
                insertHook(0, relocateBranchTargets = false) {
                    invokeStatic(
                        methodReference("$EXTENSION->initialize(Landroid/content/Context;)V"),
                        p0Register,
                    )
                }
            }
            keepHighestMode()
        }
    }
