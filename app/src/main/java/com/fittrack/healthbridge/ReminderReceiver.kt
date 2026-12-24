package com.fittrack.healthbridge

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import java.util.Calendar

/** Inexact daily reminders intentionally avoid exact-alarm and background sensor permissions. */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        val name=intent.getStringExtra("name") ?: return
        val stored=context.getSharedPreferences("fittrack_local_v3",Context.MODE_PRIVATE).getString("reminder_"+name,"").orEmpty()
        val time=stored.split(":")
        if(time.size!=2)return
        val hour=time[0].toIntOrNull()?:return
        val minute=time[1].toIntOrNull()?:return
        if(!allowed(context))return
        val habit=if(name.startsWith("Habit: ")) FitTrackHabits.list(context).firstOrNull { it.id==name.removePrefix("Habit: ") && !it.archived } ?: return else null
        if(habit!=null && java.time.LocalDate.now().dayOfWeek.value !in habit.weekdays){schedule(context,name,hour,minute);return}
        val manager=context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL,"FitTrack reminders",NotificationManager.IMPORTANCE_DEFAULT))
        val open=PendingIntent.getActivity(context,0,Intent(context,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        manager.notify(name.hashCode(),Notification.Builder(context,CHANNEL).setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle(habit?.name ?: name).setContentText("Open FitTrack to record your activity").setContentIntent(open).setAutoCancel(true).build())
        schedule(context,name,hour,minute)
    }
    companion object {
        private const val ACTION="com.fittrack.healthbridge.LOCAL_REMINDER"
        private const val CHANNEL="fittrack_daily"
        private fun allowed(c:Context)= (Build.VERSION.SDK_INT<33 || c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED) && c.getSystemService(NotificationManager::class.java).areNotificationsEnabled()
        private fun pending(c:Context,name:String)=PendingIntent.getBroadcast(c,name.hashCode(),Intent(c,ReminderReceiver::class.java).setAction(ACTION).putExtra("name",name),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        fun schedule(c:Context,name:String,hour:Int,minute:Int):Boolean {
            if(!allowed(c)||hour !in 0..23||minute !in 0..59)return false
            val next=Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY,hour);set(Calendar.MINUTE,minute);set(Calendar.SECOND,0);set(Calendar.MILLISECOND,0);if(timeInMillis<=System.currentTimeMillis())add(Calendar.DAY_OF_YEAR,1) }
            c.getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,next.timeInMillis,pending(c,name))
            return true
        }
        fun cancel(c:Context,name:String){c.getSystemService(AlarmManager::class.java).cancel(pending(c,name))}
    }
}
