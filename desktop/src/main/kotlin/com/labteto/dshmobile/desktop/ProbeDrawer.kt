package com.labteto.dshmobile.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** Auto-opens so the offscreen render can check the drawer without a mouse. */
@Composable
internal fun ProbeDrawerAuto() {
    val state = rememberDrawerState(DrawerValue.Closed)
    androidx.compose.runtime.LaunchedEffect(Unit) { state.open() }
    ModalNavigationDrawer(
        drawerState = state,
        drawerContent = {
            ModalDrawerSheet(drawerState = state) {
                Box(Modifier.size(300.dp).background(Color.Red))
            }
        },
    ) {
        Box(Modifier.fillMaxSize().background(Color.White))
    }
}

/** Is Material3's ModalNavigationDrawer able to open programmatically on this desktop stack? */
@Composable
internal fun ProbeDrawer() {
    val state = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    ModalNavigationDrawer(
        drawerState = state,
        drawerContent = {
            ModalDrawerSheet(drawerState = state) {
                Box(Modifier.size(300.dp).background(Color.Red))
            }
        },
    ) {
        Box(Modifier.fillMaxSize().background(Color.White)) {
            Button(
                onClick = { scope.launch { state.open() } },
                modifier = Modifier.offset(20.dp, 20.dp),
            ) { Text("open drawer") }
        }
    }
}
