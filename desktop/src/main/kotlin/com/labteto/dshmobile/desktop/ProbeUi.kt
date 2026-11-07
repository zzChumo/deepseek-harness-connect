package com.labteto.dshmobile.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Debug-only probe: is the desktop port receiving and routing pointer input at all? */
@Composable
internal fun ProbeUi() {
    var clicks by remember { mutableStateOf(0) }
    Box(
        Modifier.fillMaxSize().background(Color.White).pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                clicks++
            }
        },
        contentAlignment = Alignment.Center,
    ) {
        Box {
            ColumnProbe(clicks) { clicks++ }
        }
    }
}

@Composable
private fun ColumnProbe(clicks: Int, bump: () -> Unit) {
    androidx.compose.foundation.layout.Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.padding(24.dp),
    ) {
        Text("pointer clicks = $clicks", fontSize = 40.sp, color = Color.Black)
        Button(onClick = bump, modifier = Modifier.padding(top = 24.dp)) {
            Text("button", fontSize = 24.sp)
        }
        Box(
            Modifier.padding(top = 24.dp).background(Color.Red).clickable { bump() }
                .padding(24.dp)
        ) {
            Text("clickable box", color = Color.White, fontSize = 20.sp)
        }
    }
}

/** AppRoot plus a click counter badge drawn on top: does input reach this composition at all? */
@Composable
internal fun ProbeBadgeOverApp() {
    var n by remember { mutableStateOf(0) }
    Box {
        com.labteto.dshmobile.ui.AppRoot()
        Box(
            Modifier
                .background(Color.Red)
                .clickable { n++ }
                .padding(horizontal = 16.dp, vertical = 10.dp)
        ) {
            Text("x$n", color = Color.White, fontSize = 18.sp)
        }
    }
}

/** Logs every pointer-down's position: is Compose seeing the right coordinates? */
@Composable
internal fun ProbeEventLogger() {
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.White)
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    println("PROBE-DOWN position=" + down.position + " type=" + down.type)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Text("click anywhere", fontSize = 30.sp, color = Color.Black)
    }
}
