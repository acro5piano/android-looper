package app.guitarlooper

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import app.guitarlooper.ui.log.PracticeLogScreen
import app.guitarlooper.ui.log.PracticeLogViewModel
import app.guitarlooper.ui.session.SessionScreen
import app.guitarlooper.ui.session.SessionViewModel
import app.guitarlooper.ui.theme.LooperTheme
import java.util.UUID

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as LooperApp).container
        setContent {
            LooperTheme {
                val nav = rememberNavController()
                NavHost(navController = nav, startDestination = "log") {
                    composable("log") {
                        val vm: PracticeLogViewModel = viewModel(factory = PracticeLogViewModel.factory(container))
                        PracticeLogScreen(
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
