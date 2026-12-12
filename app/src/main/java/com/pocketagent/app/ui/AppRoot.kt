package com.pocketagent.app.ui

import android.net.Uri
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import com.pocketagent.app.ui.components.AppBackground
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.pocketagent.app.PocketAgentApp
import com.pocketagent.app.R
import com.pocketagent.app.ui.screens.*

object Routes {
    fun project(name: String, tab: Int = 0) = "project/${Uri.encode(name)}?tab=$tab"
    fun chat(id: Long) = "chat/$id"
    fun editor(project: String, path: String) = "editor/${Uri.encode(project)}?path=${Uri.encode(path)}"
    fun provider(id: String) = "provider/${Uri.encode(id)}"
    fun prs(project: String) = "prs/${Uri.encode(project)}"
    fun pr(project: String, number: Int) = "pr/${Uri.encode(project)}/$number"
}

@Composable
fun AppRoot(openChat: Long? = null, onOpened: () -> Unit = {}) {
    val nav = rememberNavController()
    androidx.compose.runtime.LaunchedEffect(openChat) { if (openChat != null && openChat > 0) { nav.navigate(Routes.chat(openChat)); onOpened() } }
    val app = PocketAgentApp.instance
    val confirmQueue by app.agent.confirmQueue.collectAsStateWithLifecycle()

    val start = remember { if (app.settings.state.value.onboardingDone) "home" else "onboarding" }
    AppBackground {
    NavHost(nav, startDestination = start,
        enterTransition = { fadeIn(tween(280)) + slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Start, tween(320)) { it / 6 } },
        exitTransition = { fadeOut(tween(200)) },
        popEnterTransition = { fadeIn(tween(260)) },
        popExitTransition = { fadeOut(tween(200)) + slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.End, tween(300)) { it / 6 } },
    ) {
        composable("onboarding") {
            OnboardingScreen(nav) {
                app.settings.update { it.copy(onboardingDone = true) }
                nav.navigate("home") { popUpTo("onboarding") { inclusive = true } }
            }
        }
        composable("home") { MainScreen(nav) }
        composable("settings/advanced") { AdvancedSettingsScreen(nav) }
        composable("permissions") { PermissionsScreen(nav) }
        composable("accounts") { AccountsScreen(nav) }
        composable("appearance") { AppearanceScreen(nav) }
        composable("security") { SecurityScreen(nav) }
        composable("execution") { ExecutionScreen(nav) }
        composable("background") { BackgroundScreen(nav) }
        composable("project/{name}?tab={tab}", arguments = listOf(navArgument("name") { type = NavType.StringType },
            navArgument("tab") { type = NavType.IntType; defaultValue = 0 })) {
            ProjectScreen(nav, it.arguments!!.getString("name")!!, it.arguments!!.getInt("tab"))
        }
        composable("chat/{id}", arguments = listOf(navArgument("id") { type = NavType.LongType })) {
            ChatScreen(nav, it.arguments!!.getLong("id"))
        }
        composable("editor/{project}?path={path}", arguments = listOf(
            navArgument("project") { type = NavType.StringType },
            navArgument("path") { type = NavType.StringType; defaultValue = "" })) {
            CodeEditorScreen(nav, it.arguments!!.getString("project")!!, it.arguments!!.getString("path")!!)
        }
        composable("editor-classic/{project}?path={path}", arguments = listOf(
            navArgument("project") { type = NavType.StringType },
            navArgument("path") { type = NavType.StringType; defaultValue = "" })) {
            EditorScreen(nav, it.arguments!!.getString("project")!!, it.arguments!!.getString("path")!!)
        }
        composable("preview/{project}", arguments = listOf(navArgument("project") { type = NavType.StringType })) {
            PreviewScreen(nav, it.arguments!!.getString("project")!!)
        }
        composable("usage") { UsageScreen(nav) }
        composable("providers") { ProvidersScreen(nav) }
        composable("provider/{id}", arguments = listOf(navArgument("id") { type = NavType.StringType })) {
            ProviderEditScreen(nav, it.arguments!!.getString("id")!!)
        }
        composable("github") { GitHubScreen(nav) }
        composable("settings") { SettingsHubScreen(nav) }
        composable("mcp") { McpScreen(nav) }
        composable("skills?project={project}", arguments = listOf(navArgument("project") { type = NavType.StringType; defaultValue = "" })) {
            SkillsScreen(nav, it.arguments!!.getString("project")!!.ifBlank { null })
        }
        composable("memory?project={project}", arguments = listOf(navArgument("project") { type = NavType.StringType; defaultValue = "" })) {
            MemoryScreen(nav, it.arguments!!.getString("project")!!.ifBlank { null })
        }
        composable("secrets") { SecretsScreen(nav) }
        composable("termux") { ExecutionScreen(nav) }
        composable("crashes") { CrashLogsScreen(nav) }
        composable("tasks") { TasksScreen(nav) }
        // v1.4 batch 3
        composable("schedules") { ScheduledTasksScreen(nav) }
        composable("prs/{project}", arguments = listOf(navArgument("project") { type = NavType.StringType })) {
            PullRequestsScreen(nav, it.arguments!!.getString("project")!!)
        }
        composable("pr/{project}/{number}", arguments = listOf(navArgument("project") { type = NavType.StringType }, navArgument("number") { type = NavType.IntType })) {
            PullRequestScreen(nav, it.arguments!!.getString("project")!!, it.arguments!!.getInt("number"))
        }
        composable("rules?project={project}", arguments = listOf(navArgument("project") { type = NavType.StringType; defaultValue = "" })) {
            RulesScreen(nav, it.arguments!!.getString("project")!!.ifBlank { null })
        }
    }

    }
    // v1.2 hotfix: approvals of the chat on screen are inline cards there; others get the same card in a dialog
    val visibleChat by app.agent.visibleChat.collectAsStateWithLifecycle()
    // v1.3.4: approvals are a queue (several chats can wait); Back on the dialog answers "deny" (UI-08)
    confirmQueue.firstOrNull { it.chatId == null || it.chatId != visibleChat }?.let { c ->
        androidx.compose.ui.window.Dialog(onDismissRequest = { app.agent.answerConfirm(false, c) }) {
            com.pocketagent.app.ui.components.ConfirmRequestCard(c)
        }
    }
    // v1.3.4 (SEC-17): the encrypted key store could not be read; nothing is overwritten until the user resets it
    val secureProblem by app.secure.problem.collectAsStateWithLifecycle()
    var secureDismissed by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    secureProblem?.takeIf { !secureDismissed }?.let { why ->
        var confirmReset by remember { androidx.compose.runtime.mutableStateOf(false) }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { secureDismissed = true },
            title = { androidx.compose.material3.Text(androidx.compose.ui.res.stringResource(com.pocketagent.app.R.string.secure_problem_title)) },
            text = { androidx.compose.material3.Text(androidx.compose.ui.res.stringResource(if (confirmReset) com.pocketagent.app.R.string.secure_reset_confirm else com.pocketagent.app.R.string.secure_problem_body) + "\n\n" + why) },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    if (!confirmReset) confirmReset = true else { app.secure.reset(); secureDismissed = true }
                }) { androidx.compose.material3.Text(androidx.compose.ui.res.stringResource(com.pocketagent.app.R.string.secure_reset)) }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { secureDismissed = true }) { androidx.compose.material3.Text(androidx.compose.ui.res.stringResource(com.pocketagent.app.R.string.secure_later)) }
            })
    }
    // v1.2 hotfix: after a crash, offer the saved report once (copy / share)
    var crashFile by androidx.compose.runtime.remember {
        val seen = app.settings.state.value.crashSeenAt
        val files = app.crashDir.listFiles()?.toList().orEmpty()
        val e = com.pocketagent.app.util.CrashReports.unseen(files.map { com.pocketagent.app.util.CrashReports.Entry(it.name, it.lastModified()) }, seen)
        androidx.compose.runtime.mutableStateOf(e?.let { x -> files.first { it.name == x.name } })
    }
    crashFile?.let { f ->
        com.pocketagent.app.ui.components.CrashNotice(f) {
            app.settings.update { it.copy(crashSeenAt = maxOf(it.crashSeenAt, f.lastModified())) }
            crashFile = null
        }
    }
}
