package com.labteto.dshmobile.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Decisive input probe: three counters, each flipping its own colour when clicked.
 *   row 1: plain Modifier.clickable    (baseline)
 *   row 2: Material3 Surface(onClick)  (what DsButton/DsIconButton are built on)
 *   row 3: Material3 Button(onClick)
 * Positions are fixed so the test can click blind.
 */
@Composable
internal fun ProbeUi6() {
    var c1 by remember { mutableStateOf(false) }
    var c2 by remember { mutableStateOf(false) }
    var c3 by remember { mutableStateOf(false) }
    Box(Modifier.background(Color.White).size(500.dp, 560.dp)) {
        Box(Modifier.offset(20.dp, 80.dp).width(300.dp)
            .background(if (c1) Color.Red else Color.Blue).clickable { c1 = !c1 }.padding(20.dp)) {
            Text("plain clickable", color = Color.White, fontSize = 18.sp)
        }
        Surface(onClick = { c2 = !c2 }, color = if (c2) Color.Red else Color.Green,
            modifier = Modifier.offset(20.dp, 220.dp).width(300.dp)) {
            Text("surface onClick", color = Color.White, fontSize = 18.sp, modifier = Modifier.padding(20.dp))
        }
        Button(onClick = { c3 = !c3 }, modifier = Modifier.offset(20.dp, 360.dp).width(300.dp)) {
            Text(if (c3) "button ON" else "button OFF", fontSize = 18.sp)
        }
    }
}
