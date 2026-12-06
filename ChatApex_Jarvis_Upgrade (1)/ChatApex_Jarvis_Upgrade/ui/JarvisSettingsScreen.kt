package com.chatapex.os.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chatapex.os.data.ApiConfigManager

@Composable
fun JarvisSettingsScreen(
    config: ApiConfigManager,
    onBack: () -> Unit
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    var muteBeep by remember { mutableStateOf(config.muteMicBeep) }
    var bgActive by remember { mutableStateOf(config.alwaysActiveBg) }
    var voiceSpeed by remember { mutableFloatStateOf(config.voiceSpeed) }

    var provider by remember { mutableStateOf(config.activeProvider) }
    var groqKey by remember { mutableStateOf(config.groqApiKey) }
    var geminiKey by remember { mutableStateOf(config.geminiApiKey) }
    var openRouterKey by remember { mutableStateOf(config.openRouterApiKey) }
    var modelName by remember { mutableStateOf(config.selectedModel) }
    var savedBanner by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(JarvisBg)
            .padding(18.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.Default.ArrowBack, contentDescription = "Back", tint = JarvisCyan)
            }
            Text(
                text = "SYSTEM CONFIGURATION",
                color = JarvisCyan,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Button(
                onClick = { selectedTab = 0 },
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (selectedTab == 0) JarvisCyan else Color(0xFF10192C),
                    contentColor = if (selectedTab == 0) Color.Black else Color.White
                )
            ) {
                Text("CORE & VOICE", fontWeight = FontWeight.Bold, fontSize = 12.sp)
            }

            Button(
                onClick = { selectedTab = 1 },
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (selectedTab == 1) JarvisCyan else Color(0xFF10192C),
                    contentColor = if (selectedTab == 1) Color.Black else Color.White
                )
            ) {
                Text("API & MODELS", fontWeight = FontWeight.Bold, fontSize = 12.sp)
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (selectedTab == 0) {
                SettingCard(title = "AUDIO & MIC ENGINE") {
                    SettingSwitchRow(
                        label = "Mute Mic Activation Beep",
                        subtitle = "Silences Android STT beep when mic turns on",
                        checked = muteBeep,
                        onCheckedChange = {
                            muteBeep = it
                            config.muteMicBeep = it
                        }
                    )
                    HorizontalDivider(color = Color.White.copy(alpha = 0.08f))
                    SettingSwitchRow(
                        label = "Fast Background Wake-Word",
                        subtitle = "Keep 'Hey Apex' active with low-RAM lock",
                        checked = bgActive,
                        onCheckedChange = {
                            bgActive = it
                            config.alwaysActiveBg = it
                        }
                    )
                }

                SettingCard(title = "VOICE REPLY SPEED (${String.format("%.2fx", voiceSpeed)})") {
                    Slider(
                        value = voiceSpeed,
                        onValueChange = {
                            voiceSpeed = it
                            config.voiceSpeed = it
                        },
                        valueRange = 0.9f..1.5f,
                        colors = SliderDefaults.colors(
                            thumbColor = JarvisCyan,
                            activeTrackColor = JarvisCyan
                        )
                    )
                }
            } else {
                SettingCard(title = "ACTIVE AI PROVIDER") {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("GROQ", "GEMINI", "OPENROUTER").forEach { item ->
                            FilterChip(
                                selected = provider == item,
                                onClick = {
                                    provider = item
                                    config.activeProvider = item
                                    modelName = when (item) {
                                        "GROQ" -> "llama-3.3-70b-versatile"
                                        "GEMINI" -> "gemini-2.5-flash"
                                        else -> "meta-llama/llama-3.3-70b-instruct:free"
                                    }
                                    config.selectedModel = modelName
                                },
                                label = { Text(item, fontSize = 11.sp) }
                            )
                        }
                    }
                }

                SettingCard(title = "API KEYS VAULT") {
                    OutlinedTextField(
                        value = groqKey,
                        onValueChange = { groqKey = it },
                        label = { Text("Groq API Key (Fastest Voice)") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = geminiKey,
                        onValueChange = { geminiKey = it },
                        label = { Text("Google AI Studio (Gemini) Key") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = openRouterKey,
                        onValueChange = { openRouterKey = it },
                        label = { Text("OpenRouter API Key") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = modelName,
                        onValueChange = { modelName = it },
                        label = { Text("Active Model ID") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Spacer(modifier = Modifier.height(14.dp))

                    Button(
                        onClick = {
                            config.groqApiKey = groqKey
                            config.geminiApiKey = geminiKey
                            config.openRouterApiKey = openRouterKey
                            config.selectedModel = modelName
                            savedBanner = true
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = JarvisCyan,
                            contentColor = Color.Black
                        )
                    ) {
                        Text("SAVE API CONFIGURATION", fontWeight = FontWeight.Bold)
                    }

                    if (savedBanner) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.CheckCircle, contentDescription = null, tint = JarvisCyan, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Keys encrypted & stored locally.", color = JarvisCyan, fontSize = 12.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xFF0B1220))
            .border(1.dp, JarvisCyan.copy(alpha = 0.3f), RoundedCornerShape(14.dp))
            .padding(14.dp)
    ) {
        Text(
            text = title,
            color = JarvisCyan,
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold
        )
        Spacer(modifier = Modifier.height(10.dp))
        content()
    }
}

@Composable
private fun SettingSwitchRow(
    label: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(label, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, color = Color.White.copy(alpha = 0.55f), fontSize = 11.sp)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(checkedThumbColor = JarvisCyan)
        )
    }
}
