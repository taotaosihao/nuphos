package ai.nuphos.android.ui.screen

import ai.nuphos.android.model.AgentConversation
import ai.nuphos.phonecontrol.R as BallR
import android.content.Context
import androidx.core.content.edit

internal fun screenBotKey(account: String, team: String) = "${account.length}:$account$team"

internal fun screenBots(bots: List<AgentConversation>, team: String) = bots.filter {
    it.isBot && !it.isArchived && (it.teamId == null || it.teamId == team)
}

internal fun Context.screenBotTarget(bot: AgentConversation, team: String) =
    ScreenTarget(getString(BallR.string.ball_bot_target, bot.displayTitle), team, botId = bot.sessionId)

internal class ScreenBotPreference(context: Context, workspace: ScreenChats.Workspace) {
    private val prefs = context.getSharedPreferences("screen_default_bot", Context.MODE_PRIVATE)
    private val key = screenBotKey(workspace.account, workspace.team)

    fun read(): String? = prefs.getString(key, null)

    fun save(id: String?) = prefs.edit {
        if (id == null) remove(key) else putString(key, id)
    }
}
