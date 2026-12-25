package com.aegisvault.app.ui.theme

/**
 * Legacy visual-state names from the previous neomorphic design.
 *
 * The flat Material 3 redesign removed the raised/pressed/inset shadow engine
 * that these states used to drive (`neumorphic`, `neumorphicSheen`,
 * `neumorphicWell`, `neumorphicAccent`, `drawNeumorphicRing`, `shimmerBrush`).
 * The enum is retained purely as an API-compatibility shim: existing call sites
 * pass a state (or null) into `NeumSurface`, which now ignores it and paints a
 * flat surface. New code should not reference this type.
 */
enum class NeumState { Raised, Pressed, Inset }
