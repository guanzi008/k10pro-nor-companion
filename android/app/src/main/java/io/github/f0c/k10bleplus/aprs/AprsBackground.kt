// SPDX-License-Identifier: MIT
package io.github.f0c.k10bleplus.aprs

import android.app.*
import android.content.*
import android.os.*
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import io.github.f0c.k10bleplus.MainActivity
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The service and the activity retain one radio session, never two BLE clients. */
class WorkbenchApp : Application(), ViewModelStoreOwner {
    override val viewModelStore=ViewModelStore()
    var visible=false
    var keeping=false
    fun releaseIfIdle(){
        if(!visible && !keeping)viewModelStore.clear()
    }
}

class AprsBackground : Service() {
    private val app get()=application as WorkbenchApp
    private var wake:PowerManager.WakeLock?=null
    private val handler=Handler(Looper.getMainLooper())
    private val renew=object:Runnable{
        override fun run(){
            if(!app.keeping)return
            wake?.acquire(15*60_000L)
            handler.postDelayed(this,10*60_000L)
        }
    }
    override fun onBind(intent:Intent?)=null
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        if(intent?.action=="stop"){
            app.keeping=false
            getSharedPreferences("k10_store_prefs",MODE_PRIVATE).edit().putBoolean("background",false).apply()
            stopSelf()
            return START_NOT_STICKY
        }
        val manager=getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("aprs","APRS 接收与转发",NotificationManager.IMPORTANCE_LOW))
        val open=PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_IMMUTABLE)
        val stop=PendingIntent.getService(this,1,Intent(this,AprsBackground::class.java).setAction("stop"),PendingIntent.FLAG_IMMUTABLE)
        val notification=Notification.Builder(this,"aprs").setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("K10 Pro · APRS 后台运行")
            .setContentText("保持手台连接，按 TNC 设置接收和转发").setContentIntent(open)
            .addAction(Notification.Action.Builder(null,"停止后台运行",stop).build())
            .setOngoing(true).build()
        try {
            startForeground(73,notification)
            app.keeping=true
            if(wake==null)wake=getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"K10Pro:AprsLink").apply {
                    setReferenceCounted(false)
                    handler.post(renew)
                }
        }catch(e:RuntimeException){
            getSharedPreferences("k10_store_prefs",MODE_PRIVATE).edit().putBoolean("background",false).apply()
            stopSelf()
        }
        return START_NOT_STICKY
    }
    override fun onDestroy(){
        handler.removeCallbacks(renew)
        if(wake?.isHeld==true)wake?.release()
        app.keeping=false
        app.releaseIfIdle()
        super.onDestroy()
    }
}

object LoginSecret {
    private const val ALIAS="K10AprsLogin"
    private fun key():SecretKey {
        val store=KeyStore.getInstance("AndroidKeyStore").apply {load(null)}
        (store.getKey(ALIAS,null) as? SecretKey)?.let{return it}
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }
    fun save(prefs:SharedPreferences,pass:String){
        if(pass.isEmpty()){prefs.edit().remove("aprs_secret").apply();return}
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,key())
        prefs.edit().putString("aprs_secret",Base64.encodeToString(cipher.iv+cipher.doFinal(pass.toByteArray()),Base64.NO_WRAP)).apply()
    }
    fun read(prefs:SharedPreferences):String=runCatching{
        val data=Base64.decode(prefs.getString("aprs_secret",null)?:return "",Base64.NO_WRAP)
        Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.DECRYPT_MODE,key(),GCMParameterSpec(128,data,0,12))
            String(doFinal(data,12,data.size-12))
        }
    }.getOrDefault("")
}
