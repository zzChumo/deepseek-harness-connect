package androidx.hilt.navigation.compose

import androidx.compose.runtime.Composable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import com.labteto.dshmobile.desktop.DesktopGraph

/**
 * `hiltViewModel()` without Hilt: the same ViewModel class, constructed by the desktop graph from
 * the `@Inject` constructor it already declares. `androidx.lifecycle.viewmodel.compose.viewModel`
 * gives it the per-window ViewModelStore and the lifecycle that Android's Hilt integration would.
 */
@Composable
inline fun <reified VM : ViewModel> hiltViewModel(): VM =
    viewModel(factory = DesktopGraph.viewModelFactory)
