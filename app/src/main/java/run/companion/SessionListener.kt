package run.companion

import kotlinx.coroutines.Job
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

internal open class SessionListener(
    private val session:Job,
    private val listening:()->Unit={},
    private val disconnected:()->Unit
):WebSocketListener(){
    private var opened=false
    private var hasMic=false
    private var announced=false

    @Synchronized override fun onOpen(webSocket:WebSocket,response:Response){
        opened=true
        checkReady()
    }

    @Synchronized fun microphoneReady(){
        hasMic=true
        checkReady()
    }

    private fun checkReady(){
        if(opened && hasMic && !announced && session.isActive){
            announced=true
            listening()
        }
    }

    private fun endSession(){
        if(session.isActive){
            session.cancel()
            disconnected()
        }
    }

    override fun onClosing(webSocket:WebSocket,code:Int,reason:String){
        webSocket.close(1000,null)
        endSession()
    }

    override fun onClosed(webSocket:WebSocket,code:Int,reason:String)=endSession()

    override fun onFailure(webSocket:WebSocket,t:Throwable,response:Response?)=endSession()
}
