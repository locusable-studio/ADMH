package com.locusable.admh.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

private val Heading = TextStyle(fontFamily = FontFamily.Default, fontWeight = FontWeight.SemiBold,
    fontSize = 18.sp, lineHeight = 26.sp, letterSpacing = 0.sp)
private val Body = TextStyle(fontFamily = FontFamily.Default, fontWeight = FontWeight.Normal,
    fontSize = 14.sp, lineHeight = 22.sp, letterSpacing = 0.sp)
private val Button = Body.copy(fontWeight = FontWeight.Medium, lineHeight = 20.sp)
private val Supporting = Body.copy(fontSize = 12.sp, lineHeight = 18.sp)

val Typography = Typography(
    displayLarge = Heading,
    displayMedium = Heading,
    displaySmall = Heading,
    headlineLarge = Heading,
    headlineMedium = Heading,
    headlineSmall = Heading,
    titleLarge = Heading,
    titleMedium = Heading,
    titleSmall = Heading,
    bodyLarge = Body,
    bodyMedium = Body,
    bodySmall = Body,
    labelLarge = Button,
    labelMedium = Supporting,
    labelSmall = Supporting,
    displayLargeEmphasized = Heading.copy(fontWeight = FontWeight.Bold),
    displayMediumEmphasized = Heading.copy(fontWeight = FontWeight.Bold),
    displaySmallEmphasized = Heading.copy(fontWeight = FontWeight.Bold),
    headlineLargeEmphasized = Heading.copy(fontWeight = FontWeight.Bold),
    headlineMediumEmphasized = Heading.copy(fontWeight = FontWeight.Bold),
    headlineSmallEmphasized = Heading.copy(fontWeight = FontWeight.Bold),
    titleLargeEmphasized = Heading.copy(fontWeight = FontWeight.Bold),
    titleMediumEmphasized = Heading.copy(fontWeight = FontWeight.Bold),
    titleSmallEmphasized = Heading.copy(fontWeight = FontWeight.Bold),
    bodyLargeEmphasized = Body.copy(fontWeight = FontWeight.Medium),
    bodyMediumEmphasized = Body.copy(fontWeight = FontWeight.Medium),
    bodySmallEmphasized = Body.copy(fontWeight = FontWeight.Medium),
    labelLargeEmphasized = Button.copy(fontWeight = FontWeight.SemiBold),
    labelMediumEmphasized = Supporting.copy(fontWeight = FontWeight.Medium),
    labelSmallEmphasized = Supporting.copy(fontWeight = FontWeight.Medium),
)
