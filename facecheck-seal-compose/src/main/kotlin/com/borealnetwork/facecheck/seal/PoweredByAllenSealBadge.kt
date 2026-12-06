package com.borealnetwork.facecheck.seal

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Doble-Capa visual seal ("Powered by ALLEN" + tappable "Verified by FaceCheck")
 * for verified launch/loading screens. Renders nothing (`Empty`) when [state] is [SealVerificationState.Hidden].
 */
@Composable
fun PoweredByAllenWithFaceCheckSeal(
    state: SealVerificationState,
    modifier: Modifier = Modifier,
    showVerifiedTrustPill: Boolean = true,
) {
    if (state !is SealVerificationState.Verified) return

    var expanded by remember { mutableStateOf(false) }

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(Color(0xFF0F172A).copy(alpha = 0.88f))
                .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(999.dp))
                .padding(horizontal = 14.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AllenTriangleGlyph(modifier = Modifier.size(width = 18.dp, height = 15.dp))
            Text(
                text = "POWERED BY",
                color = Color(0xFF94A3B8),
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.2.sp,
            )
            Text(
                text = "ALLEN",
                color = Color.White,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.8.sp,
            )
        }

        if (showVerifiedTrustPill) {
            Spacer(modifier = Modifier.height(6.dp))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color(0xFF064E3B).copy(alpha = 0.72f))
                    .border(1.dp, Color(0xFF10B981).copy(alpha = 0.40f), RoundedCornerShape(999.dp))
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 12.dp, vertical = 4.dp),
            ) {
                Text(
                    text = if (state.claims.biometricLink == "facecheck+comperson") {
                        "Verified by FaceCheck · Comperson"
                    } else {
                        "Verified by FaceCheck"
                    },
                    color = Color(0xFF6EE7B7),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        if (expanded) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Ed25519 · ${state.claims.sub} · ${state.claims.billingMode}",
                color = Color(0xFFCBD5E1),
                fontSize = 10.sp,
            )
        }
    }
}

@Composable
private fun AllenTriangleGlyph(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val outer = Path().apply {
            moveTo(w * 0.50f, h * 0.06f)
            lineTo(w * 0.94f, h * 0.90f)
            lineTo(w * 0.06f, h * 0.90f)
            close()
        }
        val inner = Path().apply {
            moveTo(w * 0.50f, h * 0.38f)
            lineTo(w * 0.70f, h * 0.82f)
            lineTo(w * 0.30f, h * 0.82f)
            close()
        }
        drawPath(
            path = outer,
            color = Color.White,
            style = Stroke(width = 2.2f, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
        drawPath(
            path = inner,
            color = Color(0xFF38BDF8),
            style = Stroke(width = 1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}
