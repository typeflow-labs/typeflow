// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings

import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import helium314.keyboard.latin.R
import helium314.keyboard.latin.utils.Theme
import helium314.keyboard.latin.utils.UncachedInputMethodManagerUtils
import helium314.keyboard.latin.utils.previewDark
import helium314.keyboard.settings.preferences.OneUiFocusCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun WelcomeWizard(
    close: () -> Unit,
    finish: () -> Unit
) {
    val ctx = LocalContext.current
    val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
    fun determineStep(): Int = when {
        !UncachedInputMethodManagerUtils.isThisImeEnabled(ctx, imm) -> 0
        !UncachedInputMethodManagerUtils.isThisImeCurrent(ctx, imm) -> 2
        else -> 3
    }
    var step by rememberSaveable { mutableIntStateOf(determineStep()) }
    val scope = rememberCoroutineScope { Dispatchers.IO }
    LaunchedEffect(step) {
        if (step == 2) {
            scope.launch {
                while (step == 2 && !UncachedInputMethodManagerUtils.isThisImeCurrent(ctx, imm)) {
                    delay(50)
                }
                step = 3
            }
        }
    }
    val appName = stringResource(ctx.applicationInfo.labelRes)
    val accent = Color(0xFF4A82F0)

    @Composable
    fun StepCard(
        stepNumber: Int,
        title: String,
        instruction: String,
        actionText: String,
        icon: Painter,
        secondaryText: String? = null,
        onSecondary: (() -> Unit)? = null,
        onPrimary: () -> Unit
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                for (idx in 1..3) {
                    val active = idx == stepNumber
                    val done = idx < stepNumber
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .background(
                                when {
                                    active -> accent
                                    done -> accent.copy(alpha = 0.25f)
                                    else -> MaterialTheme.colorScheme.surfaceContainerHigh
                                }
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "$idx",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = if (active) Color.White else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (idx < 3) {
                        Box(
                            modifier = Modifier
                                .width(32.dp)
                                .height(2.dp)
                                .background(
                                    if (idx < stepNumber) accent.copy(alpha = 0.45f)
                                    else MaterialTheme.colorScheme.outlineVariant
                                )
                        )
                    }
                }
            }

            OneUiFocusCard {
                Column(
                    modifier = Modifier.padding(22.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = instruction,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(4.dp))
                    Button(
                        onClick = onPrimary,
                        shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = Color.White),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                    ) {
                        Icon(icon, null, Modifier.padding(end = 8.dp).size(20.dp))
                        Text(actionText, fontWeight = FontWeight.SemiBold)
                    }
                    if (secondaryText != null && onSecondary != null) {
                        OutlinedButton(
                            onClick = onSecondary,
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                        ) {
                            Text(secondaryText)
                        }
                    }
                }
            }
        }
    }

    Surface(color = MaterialTheme.colorScheme.background) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 24.dp, vertical = 32.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(24.dp)
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = appName,
                        style = MaterialTheme.typography.headlineLarge,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Быстрый и чистый офлайн-ввод на русском и английском",
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (step == 0) {
                    ModernKeyboardPreviewCard()
                    Button(
                        onClick = { step = 1 },
                        shape = RoundedCornerShape(18.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = Color.White),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.setup_start_action),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                } else {
                    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
                        step = determineStep()
                    }
                    when (step) {
                        1 -> StepCard(
                            stepNumber = 1,
                            title = stringResource(R.string.setup_step1_title, appName),
                            instruction = stringResource(R.string.setup_step1_instruction, appName),
                            actionText = stringResource(R.string.setup_step1_action),
                            icon = painterResource(R.drawable.ic_setup_key),
                            onPrimary = {
                                val intent = Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)
                                    .addCategory(Intent.CATEGORY_DEFAULT)
                                launcher.launch(intent)
                            }
                        )
                        2 -> StepCard(
                            stepNumber = 2,
                            title = stringResource(R.string.setup_step2_title, appName),
                            instruction = stringResource(R.string.setup_step2_instruction, appName),
                            actionText = stringResource(R.string.setup_step2_action),
                            icon = painterResource(R.drawable.ic_setup_select),
                            secondaryText = stringResource(R.string.setup_step3_action),
                            onSecondary = close,
                            onPrimary = imm::showInputMethodPicker
                        )
                        else -> StepCard(
                            stepNumber = 3,
                            title = stringResource(R.string.setup_step3_title),
                            instruction = stringResource(R.string.setup_step3_instruction, appName),
                            actionText = stringResource(R.string.setup_finish_action),
                            icon = painterResource(R.drawable.ic_setup_check),
                            secondaryText = stringResource(R.string.setup_step3_action),
                            onSecondary = close,
                            onPrimary = finish
                        )
                    }
                }
            }
        }
    }
}

/** Crisp minimal Compose schematic of the modern TypeFlow keyboard (replaces legacy 2013 AOSP PNG). */
@Composable
private fun ModernKeyboardPreviewCard() {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.4f
    val boardBg = if (isDark) Color(0xFF16171B) else Color(0xFFECEEF3)
    val keyBg = if (isDark) Color(0xFF2B2C31) else Color(0xFFFFFFFF)
    val funcBg = if (isDark) Color(0xFF1F2025) else Color(0xFFD8DCE6)
    val keyText = if (isDark) Color(0xFFF5F6FA) else Color(0xFF16181F)
    val borderCol = if (isDark) Color.White.copy(alpha = 0.08f) else Color(0x18141E3C)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(boardBg)
            .border(0.8.dp, borderCol, RoundedCornerShape(22.dp))
            .padding(14.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 2.dp),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                listOf("привет", "как дела", "спасибо").forEachIndexed { idx, word ->
                    Text(
                        text = word,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (idx == 1) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (idx == 1) keyText else keyText.copy(alpha = 0.65f)
                    )
                }
            }
            val rows = listOf(
                listOf("Й", "Ц", "У", "К", "Е", "Н", "Г", "Ш", "Щ", "З"),
                listOf("Ф", "Ы", "В", "А", "П", "Р", "О", "Л", "Д", "Ж")
            )
            rows.forEach { row ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    row.forEach { ch ->
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(32.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(keyBg),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(ch, style = MaterialTheme.typography.labelMedium, color = keyText)
                        }
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Box(
                    modifier = Modifier
                        .weight(1.2f)
                        .height(32.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(funcBg),
                    contentAlignment = Alignment.Center
                ) {
                    Text("!#1", style = MaterialTheme.typography.labelSmall, color = keyText)
                }
                Box(
                    modifier = Modifier
                        .weight(4.5f)
                        .height(32.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(keyBg),
                    contentAlignment = Alignment.Center
                ) {
                    Text("Русский · English", style = MaterialTheme.typography.labelSmall, color = keyText.copy(alpha = 0.72f))
                }
                Box(
                    modifier = Modifier
                        .weight(1.3f)
                        .height(32.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(funcBg),
                    contentAlignment = Alignment.Center
                ) {
                    Text("↵", style = MaterialTheme.typography.labelMedium, color = keyText)
                }
            }
        }
    }
}

@Preview
@Composable
private fun Preview() {
    Theme(previewDark) {
        Surface {
            WelcomeWizard({}) {}
        }
    }
}
