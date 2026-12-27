/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.crimera.patches.instagram.misc.refreshrate

import app.crimera.patches.instagram.misc.extension.hooks.instagramInitHook
import app.crimera.patches.instagram.misc.extension.sharedExtensionPatch
import app.crimera.patches.instagram.utils.Constants.COMPATIBILITY_INSTAGRAM
import app.morphe.patcher.extensions.InstructionExtensions.addInstruction
import app.morphe.patcher.patch.patch
import app.morphe.util.indexOfFirstInstructionOrThrow
import com.android.tools.smali.dexlib2.Opcode

@Suppress("unused")
val highRefreshRatePatch =
    patch(
        name = "High refresh rate",
        description = "Asks Android to run the display at its highest refresh rate while the app is open, for example 120 Hz. " +
            "Uses more battery.",
    ) {
        dependsOn(sharedExtensionPatch)
        compatibleWith(COMPATIBILITY_INSTAGRAM)

        execute {
            instagramInitHook.fingerprint.method.apply {
                addInstruction(
                    indexOfFirstInstructionOrThrow(Opcode.INVOKE_SUPER) + 1,
                    "invoke-static/range { p0 .. p0 }, " +
                        "Lapp/morphe/extension/crimera/DisplayRefreshRate;->initialize(Landroid/content/Context;)V",
                )
            }
        }
    }
