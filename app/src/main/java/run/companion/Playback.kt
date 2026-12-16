package run.companion

/** Realtime listener events are serialized on a single socket. */
internal class Playback {
    private var id=""
    private var cueStart:Long?=null
    private var suppressed=false
    private var lastSpeech=Long.MIN_VALUE
    private var first=true

    fun created(response:String,started:Long?){
        id=response
        cueStart=started
        suppressed=started!=null && started<=lastSpeech
        first=true
    }
    fun interrupt(now:Long){
        lastSpeech=now
        suppressed=true
    }
    fun done(response:String){
        if(response==id)id=""
    }
    fun allow(response:String,now:Long):Boolean{
        if(response.isEmpty() || response!=id || suppressed)return false
        val start=cueStart
        if(first && start!=null && now-start !in 0L until 30_000L){
            suppressed=true
            return false
        }
        first=false
        return true
    }
}
