package run.companion

import org.json.JSONObject

/** Hands-free authority is limited to the latest direct request. Quoted records never count. */
internal fun voiceIntent(name:String,args:JSONObject,transcript:String):Boolean {
    val text=transcript.lowercase().replace('’','\'').trim()
    fun has(pattern:String)=Regex("""\b(?:$pattern)\b""").containsMatchIn(text)
    if(text.isBlank() || has("don't|do not|never|not yet|no need|cancel that|don't want|should i|what if|pretend|hypothetically|did you|why did|not asking|how (?:do|can) i|without|instead of starting|stop asking"))return false
    return when(name){
        "control_workout" -> {
            val target="(?:a |the |my |this |our |another |new |gps |current |outdoor |walking |running )*(?:workout|run|walk|activity|tracking|recording|exercise|session|jog)"
            val verb=when(args.optString("action").lowercase()){
                "start" -> "start|begin|record|track"
                "resume" -> "resume|unpause|continue|restart"
                "pause" -> "pause"
                "finish" -> "finish|end|stop|save and finish"
                else -> return false
            }
            val clean=text.trimEnd('.','?','!',' ', ',')
            !has("when|later|tomorrow|in [0-9]+|before|after|if") &&
                (has("(?:$verb) +$target") || clean.matches(Regex("""(?:please )?(?:$verb)(?: now| please)?""")))
        }
        "add_goal" -> has("goal|target|resolution|habit|objective") && has("create|make|add|set|save|log|record|start|new|my goal is")
        "set_training_target" -> has("set|change|make|adjust|add|update|aim|target|goal") && has("weekly|monthly|yearly|week|month|year")
        "set_run_display" -> has("show|change|replace|swap|switch|reset|display|put|move|customize|rearrange|hide|restore|see") && has("screen|dashboard|distance|percent|completion|progress|pace|time|metric|layout|display|duration|%|kilometers|miles")
        "log_meal" -> has("log|save|record|track|add|had|ate|drank|eaten")
        "log_effort" -> has("effort|felt|rate|out of|exertion")
        "remember" -> has("remember|keep in mind|save|make a note")
        "check_in" -> has("check in|done|completed|finished|missed|skipped|did it|managed|couldn't")
        "training_program" -> has("plan|training|schedule|program") && has("create|build|make|start|set|add|save|replace")
        "start_pacing" -> has("start pacing")
        "stop_pacing" -> has("stop pacing|stop race guidance|cancel pacing")
        "set_run_alert","cancel_run_alert" -> true // ProactiveAlerts verifies the requested operation.
        else -> false
    }
}
