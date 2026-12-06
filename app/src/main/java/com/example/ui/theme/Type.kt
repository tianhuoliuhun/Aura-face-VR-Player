package com.example.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily

private fun TextStyle.withAppSans(): TextStyle = copy(fontFamily = FontFamily.SansSerif)

// All Material3 typography styles use the system SansSerif font family (zero bundled font overhead).
val Typography =
  Typography().let { base ->
    base.copy(
      displayLarge = base.displayLarge.withAppSans(),
      displayMedium = base.displayMedium.withAppSans(),
      displaySmall = base.displaySmall.withAppSans(),
      headlineLarge = base.headlineLarge.withAppSans(),
      headlineMedium = base.headlineMedium.withAppSans(),
      headlineSmall = base.headlineSmall.withAppSans(),
      titleLarge = base.titleLarge.withAppSans(),
      titleMedium = base.titleMedium.withAppSans(),
      titleSmall = base.titleSmall.withAppSans(),
      bodyLarge = base.bodyLarge.withAppSans(),
      bodyMedium = base.bodyMedium.withAppSans(),
      bodySmall = base.bodySmall.withAppSans(),
      labelLarge = base.labelLarge.withAppSans(),
      labelMedium = base.labelMedium.withAppSans(),
      labelSmall = base.labelSmall.withAppSans()
    )
  }
