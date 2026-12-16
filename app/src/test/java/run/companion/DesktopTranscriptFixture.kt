package run.companion

import java.io.Closeable
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Runs the shipping Windows receiver on loopback, with a temporary store and synthetic credentials. */
internal class DesktopTranscriptFixture(private val directory:File):Closeable {
    private val token=UUID.randomUUID().toString()
    private val launcher=generateSequence(File(System.getProperty("user.dir")).absoluteFile){it.parentFile}
        .map{File(it,"windows-launcher/server.mjs")}.first{it.isFile}
    private val ready=File(directory,"port")
    private val process=ProcessBuilder("node","--input-type=module","-e",
        """
        import {once} from 'node:events';
        import {writeFileSync} from 'node:fs';
        const {server}=await import(process.argv[1]);
        if (!server.listening) await once(server,'listening');
        writeFileSync(process.argv[2],String(server.address().port));
        """.trimIndent(),launcher.toURI().toASCIIString(),ready.absolutePath).apply {
            environment().apply {
                put("PORT","0")
                put("STRIDE_TRANSCRIPT_DIR",directory.absolutePath)
                put("DEVICE_TOKEN",token)
                remove("OPENAI_API_KEY")
                remove("FITBIT_WRITE_TOKEN")
            }
            redirectErrorStream(true)
            redirectOutput(File(directory,"receiver.log"))
        }.start()

    private val endpoint:URL
    init {
        try {
            val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(10)
            var port:Int?=null
            while(port==null && System.nanoTime()<deadline && process.isAlive){
                if(ready.exists())port=ready.readText().trim().toIntOrNull()
                if(port==null)process.waitFor(50,TimeUnit.MILLISECONDS)
            }
            checkNotNull(port){"Local Node receiver did not start: "+File(directory,"receiver.log").readText()}
            endpoint=URL("http://127.0.0.1:$port/research/transcript")
        }catch(t:Throwable){close();throw t}
    }

    fun post(runId:Long,body:String){
        val connection=endpoint.openConnection() as HttpURLConnection
        try {
            connection.requestMethod="POST"
            connection.connectTimeout=3000
            connection.readTimeout=5000
            connection.doOutput=true
            connection.setRequestProperty("Authorization","Bearer $token")
            connection.setRequestProperty("Content-Type","application/json")
            connection.outputStream.use{it.write(body.toByteArray(Charsets.UTF_8))}
            check(connection.responseCode==200){"Receiver returned "+connection.responseCode}
            val response=connection.inputStream.bufferedReader().use{it.readText()}
            check(validDesktopReceipt(response,runId)){"Missing receipt for synthetic run"}
        }finally{connection.disconnect()}
    }

    override fun close(){
        process.destroyForcibly()
        check(process.waitFor(5,TimeUnit.SECONDS)){"Test receiver did not stop"}
    }
}
