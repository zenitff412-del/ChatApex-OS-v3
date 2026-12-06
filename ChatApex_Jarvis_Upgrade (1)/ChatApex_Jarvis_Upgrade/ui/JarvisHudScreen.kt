package com.chatapex.os.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val JarvisBg = Color(0xFF05080F)
val JarvisCyan = Color(0xFF00F0FF)
val JarvisCyanDim = Color(0x2600F0FF)
val JarvisAmber = Color(0xFFFF9E00)

@Composable
fun JarvisHudScreen(
    isListening: Boolean,
    isSpeaking: Boolean,
    rmsDb: Float,
    transcript: String,
    aiReply: String,
    activeModel: String,
    onMicClick: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val infiniteTransition = rememberInfiniteTransition(label = "jarvis_core")
    val outerAngle by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(9000, easing = LinearEasing)),
        label = "outer_ring"
    )
    val innerAngle by infiniteTransition.animateFloat(
        initialValue = 360f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(tween(5000, easing = LinearEasing)),
        label = "inner_ring"
    )

    val activeColor = when {
        isSpeaking -> JarvisAmber
        isListening -> JarvisCyan
        else -> JarvisCyan.copy(alpha = 0.65f)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(JarvisBg)
            .padding(18.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = "CHATAPEX // MARK VII",
                    color = JarvisCyan,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp
                )
                Text(
                    text = "CORE: $activeModel • BG ACTIVE",
                    color = Color.White.copy(alpha = 0.6f),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp
                )
            }

            IconButton(
                onClick = onOpenSettings,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(JarvisCyanDim)
                    .border(1.dp, JarvisCyan.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
            ) {
                Icon(Icons.Default.Settings, contentDescription = "Settings", tint = JarvisCyan)
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(290.dp),
            contentAlignment = Alignment.Center
        ) {
            val pulseRadius = 72f + (rmsDb * 4.5f)

            Canvas(modifier = Modifier.size(260.dp)) {
                val center = Offset(size.width / 2f, size.height / 2f)

                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(activeColor.copy(alpha = 0.25f), Color.Transparent),
                        center = center,
                        radius = size.minDimension / 2f
                    ),
                    radius = size.minDimension / 2f,
                    center = center
                )

                rotate(outerAngle, pivot = center) {
                    for (i in 0 until 4) {
                        drawArc(
                            color = activeColor,
                            startAngle = i * 90f + 10f,
                            sweepAngle = 65f,
                            useCenter = false,
                            style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round)
                        )
                    }
                }

                rotate(innerAngle, pivot = center) {
                    drawCircle(
                        color = activeColor.copy(alpha = 0.7f),
                        radius = size.minDimension * 0.34f,
                        center = center,
                        style = Stroke(width = 2.dp.toPx())
                    )
                }

                drawCircle(
                    color = activeColor.copy(alpha = 0.22f),
                    radius = pulseRadius.dp.toPx().coerceAtMost(size.minDimension * 0.42f),
                    center = center
                )
            }

            Box(
                modifier = Modifier
                    .size(84.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF0A1322))
                    .border(2.dp, activeColor, CircleShape)
                    .clickable { onMicClick() },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Mic,
                    contentDescription = "Activate Voice",
                    tint = activeColor,
                    modifier = Modifier.size(34.dp)
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xFF0B1220))
                .border(1.dp, JarvisCyan.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = when {
                    isListening -> "[ LISTENING // ZERO-BEEP ]"
                    isSpeaking -> "[ VOCALIZING RESPONSE ]"
                    else -> "[ STANDBY // TAP CORE OR SAY 'HEY APEX' ]"
                },
                color = activeColor,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )

            Spacer(modifier = Modifier.height(10.dp))

            if (transcript.isNotBlank()) {
                Text(
                    text = "> $transcript",
                    color = Color.White.copy(alpha = 0.75f),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(8.dp))
            }

            Text(
                text = aiReply.ifBlank { "All systems nominal, sir. Awaiting your command." },
                color = Color.White,
                fontSize = 15.sp,
                textAlign = TextAlign.Center,
                lineHeight = 21.sp
            )
        }
    }
}
