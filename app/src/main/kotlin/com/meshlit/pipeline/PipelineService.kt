package com.meshlit.pipeline
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.*
import androidx.core.app.NotificationCompat
import com.meshlit.MainActivity
import kotlinx.coroutines.*
import org.koin.core.context.GlobalContext
class PipelineService:Service() {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main)
    private var intentionalStop=false
    private val host get()=GlobalContext.get().get<PipelineHost>()

    /**
     * Keeps the Wi-Fi radio awake while this device is serving model
     * layers to a coordinator.
     *
     * Without it, the radio sleeps between the coordinator's shard
     * requests, and a worker that has been paired but idle for a
     * moment drops off the cluster. The lock is a
     * `WIFI_MODE_FULL_HIGH_PERF` lock, which is the right level for
     * a sustained LAN transfer; it is released as soon as the service
     * is destroyed.
     */
    private var wifiLock:WifiManager.WifiLock?=null

    override fun onCreate(){super.onCreate()
        if(Build.VERSION.SDK_INT>=26) getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("meshlit-pipeline","Layer pipeline",NotificationManager.IMPORTANCE_LOW))
        val open=PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE)
        val stop=PendingIntent.getService(this,1,Intent(this,PipelineService::class.java).setAction("stop"),PendingIntent.FLAG_IMMUTABLE)
        val notice=NotificationCompat.Builder(this,"meshlit-pipeline").setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Meshlit layer runtime active").setContentText("Approved devices can compute model layers")
            .setContentIntent(open).setOngoing(true).addAction(0,"Stop",stop).build()
        if(Build.VERSION.SDK_INT>=34) startForeground(708,notice,ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(708,notice)
        acquireWifiLock()
    }

    /** Acquires the Wi-Fi lock, tolerating devices that refuse it. */
    private fun acquireWifiLock(){
        if(wifiLock!=null) return
        wifiLock=runCatching{
            val manager=getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return@runCatching null
            manager.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF,"meshlit-pipeline").apply{
                setReferenceCounted(false);acquire()
            }
        }.getOrNull()
    }

    /** Releases the Wi-Fi lock. Safe to call when it was never taken. */
    private fun releaseWifiLock(){
        wifiLock?.let{ lock->runCatching{ if(lock.isHeld) lock.release() } }
        wifiLock=null
    }

    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        if(intent?.action=="stop-if-idle" && !host.active()) intentionalStop=stopSelfResult(startId)
        if(intent?.action=="stop") scope.launch{host.stopAll();if(!host.active()) intentionalStop=stopSelfResult(startId)}
        return START_NOT_STICKY
    }
    override fun onDestroy(){
        releaseWifiLock()
        scope.cancel()
        if(!intentionalStop){host.serviceDestroyed();if(host.active()) CoroutineScope(SupervisorJob()+Dispatchers.IO).launch{host.stopAll()}}
        super.onDestroy()
    }
    override fun onBind(intent:Intent?):IBinder?=null
}
