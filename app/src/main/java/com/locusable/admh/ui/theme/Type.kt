package com.locusable.admh.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.sp

private val Heading = TextStyle(fontFamily = FontFamily.Default, fontWeight = FontWeight.SemiBold,
    fontSize = 18.sp, lineHeight = 26.sp, letterSpacing = 0.sp, lineBreak = LineBreak.Heading)
private val PageTitle = Heading.copy(fontSize = 21.sp, lineHeight = 28.sp, letterSpacing = (-0.2).sp)
private val EntryTitle = Heading.copy(fontSize = 17.sp, lineHeight = 25.sp)
private val ContentTitle = Heading.copy(fontSize = 16.sp, lineHeight = 24.sp)
private val Subheading = Heading.copy(fontSize = 15.sp, lineHeight = 22.sp)
private val Body = TextStyle(fontFamily = FontFamily.Default, fontWeight = FontWeight.Normal,
    fontSize = 15.sp, lineHeight = 24.sp, letterSpacing = 0.sp)
private val Button = Body.copy(fontSize=14.sp, fontWeight = FontWeight.Medium, lineHeight = 20.sp)
private val Supporting = Body.copy(fontSize = 13.sp, lineHeight = 21.sp)
private val Metadata = Supporting.copy(fontSize = 12.sp, lineHeight = 18.sp)

val Typography = Typography(
    displayLarge = PageTitle,
    displayMedium = PageTitle,
    displaySmall = PageTitle,
    headlineLarge = PageTitle.copy(fontSize = 26.sp, lineHeight = 34.sp, letterSpacing = (-0.5).sp),
    headlineMedium = PageTitle.copy(fontSize=28.sp,lineHeight=39.sp,letterSpacing=(-0.6).sp),
    headlineSmall = PageTitle,
    titleLarge = EntryTitle,
    titleMedium = ContentTitle,
    titleSmall = Subheading,
    bodyLarge = Body,
    bodyMedium = Body,
    bodySmall = Supporting,
    labelLarge = Button,
    labelMedium = Supporting,
    labelSmall = Metadata,
    displayLargeEmphasized = PageTitle.copy(fontWeight = FontWeight.Bold),
    displayMediumEmphasized = PageTitle.copy(fontWeight = FontWeight.Bold),
    displaySmallEmphasized = PageTitle.copy(fontWeight = FontWeight.Bold),
    headlineLargeEmphasized = PageTitle.copy(fontWeight = FontWeight.Bold, fontSize = 26.sp, lineHeight = 34.sp),
    headlineMediumEmphasized = PageTitle.copy(fontWeight = FontWeight.Bold),
    headlineSmallEmphasized = PageTitle.copy(fontWeight = FontWeight.Bold),
    titleLargeEmphasized = EntryTitle.copy(fontWeight = FontWeight.Bold),
    titleMediumEmphasized = ContentTitle.copy(fontWeight = FontWeight.Bold),
    titleSmallEmphasized = Subheading.copy(fontWeight = FontWeight.Bold),
    bodyLargeEmphasized = Body.copy(fontWeight = FontWeight.Medium),
    bodyMediumEmphasized = Body.copy(fontWeight = FontWeight.Medium),
    bodySmallEmphasized = Body.copy(fontWeight = FontWeight.Medium),
    labelLargeEmphasized = Button.copy(fontWeight = FontWeight.SemiBold),
    labelMediumEmphasized = Supporting.copy(fontWeight = FontWeight.Medium),
    labelSmallEmphasized = Metadata.copy(fontWeight = FontWeight.Medium),
)
