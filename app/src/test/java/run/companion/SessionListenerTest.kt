package run.companion

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Job
import okhttp3.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class SessionListenerTest {
    @Test fun listeningRequiresOpenSocketAndVerifiedMicrophoneInEitherOrder(){
        MockWebServer().use{server->
            val client=OkHttpClient()
            try{
                for(micFirst in listOf(false,true)){
                    server.enqueue(MockResponse().withWebSocketUpgrade(object:WebSocketListener(){
                        override fun onClosing(webSocket:WebSocket,code:Int,reason:String){webSocket.close(code,null)}
                    }))
                    val session=Job()
                    val opened=CountDownLatch(1)
                    val announced=java.util.concurrent.atomic.AtomicInteger(0)
                    val listener=object:SessionListener(session,listening={announced.incrementAndGet()},disconnected={}){
                        override fun onOpen(webSocket:WebSocket,response:Response){
                            super.onOpen(webSocket,response)
                            opened.countDown()
                        }
                    }
                    if(micFirst)listener.microphoneReady()
                    assertEquals(0,announced.get())
                    val socket=client.newWebSocket(Request.Builder().url(server.url("/voice")).build(),listener)
                    try{
                        assertTrue(opened.await(5,TimeUnit.SECONDS))
                        if(!micFirst){
                            assertEquals(0,announced.get())
                            listener.microphoneReady()
                        }
                        listener.microphoneReady()
                        assertEquals(1,announced.get())
                    }finally{
                        session.cancel()
                        socket.close(1000,"Test completed")
                    }
                }
            }finally{
                client.dispatcher.executorService.shutdown()
                client.connectionPool.evictAll()
            }
        }
    }

    @Test fun remoteCloseCancelsOnlyVoice(){
        MockWebServer().use{server->
            val workout=Job()
            val voice=Job(workout)
            val capture=Job(voice)
            val ended=CountDownLatch(1)
            server.enqueue(MockResponse().withWebSocketUpgrade(object:WebSocketListener(){
                override fun onOpen(webSocket:WebSocket,response:Response){webSocket.close(1000,"Session finished")}
            }))
            val client=OkHttpClient()
            val socket=client.newWebSocket(Request.Builder().url(server.url("/voice")).build(),
                SessionListener(voice){ended.countDown()})
            try{
                assertTrue(ended.await(5,TimeUnit.SECONDS))
                assertTrue(capture.isCancelled)
                assertTrue(workout.isActive)
            }finally{
                socket.cancel()
                workout.cancel()
                client.dispatcher.executorService.shutdown()
                client.connectionPool.evictAll()
            }
        }
    }
}
