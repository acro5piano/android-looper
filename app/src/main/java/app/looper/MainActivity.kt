package app.looper

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContentTransitionScope.SlideDirection
import androidx.compose.animation.core.tween
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.compose.ui.unit.IntOffset
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import app.looper.ui.list.SessionListScreen
import app.looper.ui.list.SessionListViewModel
import app.looper.ui.session.SessionScreen
import app.looper.ui.session.SessionViewModel
import app.looper.ui.theme.LooperTheme
import java.util.UUID

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as LooperApp).container
        setContent {
            LooperTheme {
                val nav = rememberNavController()
                // A plain horizontal slide, like most Android apps (the default is a slow crossfade).
                val slide = tween<IntOffset>(300)
                NavHost(
                    navController = nav,
                    startDestination = "log",
                    enterTransition = { slideIntoContainer(SlideDirection.Start, slide) },
                    exitTransition = { slideOutOfContainer(SlideDirection.Start, slide) { it / 4 } },
                    popEnterTransition = { slideIntoContainer(SlideDirection.End, slide) { it / 4 } },
                    popExitTransition = { slideOutOfContainer(SlideDirection.End, slide) },
                ) {
                    composable("log") {
                        val vm: SessionListViewModel = viewModel(factory = SessionListViewModel.factory(container))
                        SessionListScreen(
                            vm = vm,
                            onOpen = { id -> nav.navigate("session/$id") },
                            onNew = { nav.navigate("session/${UUID.randomUUID()}") },
                        )
                    }
                    composable(
                        "session/{id}",
                        arguments = listOf(navArgument("id") { type = NavType.StringType }),
                    ) { entry ->
                        val id = entry.arguments?.getString("id") ?: return@composable
                        val vm: SessionViewModel = viewModel(factory = SessionViewModel.factory(application, container, id))
                        SessionScreen(vm = vm, onBack = { nav.popBackStack() })
                    }
                }
            }
        }
    }
}
