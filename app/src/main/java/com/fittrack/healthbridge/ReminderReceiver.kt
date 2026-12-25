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
import android.net.Uri
import android.os.Build
import java.util.Calendar
import java.util.Locale
import java.util.UUID

/** Inexact daily reminders intentionally avoid exact-alarm and background sensor permissions.
 * Stable keys identify activities/habits/custom reminders, never their display labels. */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when(intent.action){
            Intent.ACTION_BOOT_COMPLETED,Intent.ACTION_MY_PACKAGE_REPLACED,Intent.ACTION_TIME_CHANGED,Intent.ACTION_TIMEZONE_CHANGED->{
                rescheduleConfigured(context);return
            }
            ACTION->Unit
            else->return
        }
        val key=intent.getStringExtra("name")?:return
        val store=prefs(context)
        val time=parseTime(store.getString(timeKey(key),"").orEmpty())?:return
        if(!notificationsAllowed(context))return
        val habit=if(key.startsWith(HABIT_PREFIX))FitTrackHabits.list(context).firstOrNull{it.id==key.removePrefix(HABIT_PREFIX)&&!it.archived}?:return else null
        if(habit!=null){
            // Habit settings are authoritative; an obsolete alarm cannot notify.
            if(parseTime(habit.reminder)!=time)return
            val date=java.time.LocalDate.now()
            if(date.isBefore(habit.created)||date.dayOfWeek.value !in habit.weekdays){
                schedule(context,key,time.first,time.second);return
            }
        }
        val custom=isCustomKey(key)
        val title=when{
            habit!=null->habit.name
            custom->store.getString(titleKey(key),"").orEmpty().takeIf(::validCustomTitle)?:return
            else->activities.firstOrNull{it.key==key}?.notificationTitle?:return
        }
        val manager=context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL,"FitTrack reminders",NotificationManager.IMPORTANCE_DEFAULT))
        val open=PendingIntent.getActivity(context,0,Intent(context,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        // Notification tags and broadcast data distinguish even equal Java hash codes.
        runCatching{manager.notify(key,0,Notification.Builder(context,CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle(title)
            .setContentText(if(custom)"Your FitTrack reminder is due" else "Open FitTrack to record your activity")
            .setContentIntent(open).setAutoCancel(true).build())}
        schedule(context,key,time.first,time.second)
    }
    companion object {
        private const val ACTION="com.fittrack.healthbridge.LOCAL_REMINDER"
        private const val CHANNEL="fittrack_daily"
        private const val HABIT_PREFIX="Habit: "
        private const val CUSTOM_PREFIX="Custom: "
        data class ActivityChoice(val key:String,val label:String,val icon:String,val description:String,val notificationTitle:String=label)
        data class CustomReminder(val key:String,val title:String,val time:String)
        // Retain all original storage keys. New entries have keys unique to their activity.
        val activities=listOf(
            ActivityChoice("Water","Water","water","Review hydration"),
            ActivityChoice("Workout","Workout","shoe","Record activity"),
            ActivityChoice("Weigh-in","Weight","measure","Log weight","Weigh-in"),
            ActivityChoice("Habit check","Habit check","check_box","Complete daily habits"),
            ActivityChoice("Meal logging","Meal logging","bowl","Log a meal"),
            ActivityChoice("Sleep log","Sleep","moon_star","Record sleep duration","Sleep log"),
            ActivityChoice("Steps","Steps","shoe","Review daily steps"),
            ActivityChoice("Protein","Protein","nutrition","Review protein intake"),
            ActivityChoice("Calories","Calories","flame","Review calorie intake")
        )
        private fun prefs(c:Context)=c.getSharedPreferences("fittrack_local_v3",Context.MODE_PRIVATE)
        fun habitKey(id:String)=HABIT_PREFIX+id
        fun newCustomKey()=CUSTOM_PREFIX+UUID.randomUUID().toString()
        internal fun timeKey(key:String)="reminder_"+key
        internal fun titleKey(key:String)="reminder_title_"+key
        fun isCustomKey(key:String):Boolean=key.startsWith(CUSTOM_PREFIX)&&runCatching{UUID.fromString(key.removePrefix(CUSTOM_PREFIX))}.isSuccess
        fun validCustomTitle(name:String):Boolean=name.isNotBlank()&&name==name.trim()&&name.length<=64&&name.none{it.isISOControl()}
        fun parseTime(time:String):Pair<Int,Int>?{
            val parts=time.split(":")
            val h=parts.getOrNull(0)?.toIntOrNull()?:return null
            val m=parts.getOrNull(1)?.toIntOrNull()?:return null
            return if(parts.size==2&&h in 0..23&&m in 0..59)h to m else null
        }
        fun timeText(hour:Int,minute:Int)="%02d:%02d".format(Locale.US,hour,minute)
        fun customReminders(c:Context):List<CustomReminder>{
            val store=prefs(c)
            return store.all.keys.asSequence().filter{it.startsWith("reminder_"+CUSTOM_PREFIX)}
                .map{it.removePrefix("reminder_")}.filter(::isCustomKey).mapNotNull{key->
                    val title=store.getString(titleKey(key),"").orEmpty()
                    val time=store.getString(timeKey(key),"").orEmpty()
                    if(validCustomTitle(title)&&parseTime(time)!=null)CustomReminder(key,title,time) else null
                }.sortedWith(compareBy<CustomReminder>{it.title.lowercase(Locale.ROOT)}.thenBy{it.key}).toList()
        }
        fun notificationsAllowed(c:Context):Boolean{
            if(Build.VERSION.SDK_INT>=33&&c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)return false
            val manager=c.getSystemService(NotificationManager::class.java)
            return manager.areNotificationsEnabled()&&manager.getNotificationChannel(CHANNEL)?.importance!=NotificationManager.IMPORTANCE_NONE
        }
        private fun intent(c:Context,key:String)=Intent(c,ReminderReceiver::class.java).setAction(ACTION)
            .setData(Uri.Builder().scheme("fittrack-reminder").authority("daily").appendPath(key).build()).putExtra("name",key)
        private fun pending(c:Context,key:String,create:Boolean)=PendingIntent.getBroadcast(c,0,intent(c,key),PendingIntent.FLAG_IMMUTABLE or (if(create)PendingIntent.FLAG_UPDATE_CURRENT else PendingIntent.FLAG_NO_CREATE))
        // Older builds used only a hash request code with no Intent data.
        private fun cancelLegacy(c:Context,key:String){
            val old=PendingIntent.getBroadcast(c,key.hashCode(),Intent(c,ReminderReceiver::class.java).setAction(ACTION),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE)
            if(old!=null){c.getSystemService(AlarmManager::class.java).cancel(old);old.cancel()}
        }
        fun schedule(c:Context,key:String,hour:Int,minute:Int):Boolean{
            if(Demo.enabled(c)||!notificationsAllowed(c)||hour !in 0..23||minute !in 0..59)return false
            return runCatching{
                val next=Calendar.getInstance().apply{
                    set(Calendar.HOUR_OF_DAY,hour);set(Calendar.MINUTE,minute);set(Calendar.SECOND,0);set(Calendar.MILLISECOND,0)
                    if(timeInMillis<=System.currentTimeMillis())add(Calendar.DAY_OF_YEAR,1)
                }
                cancelLegacy(c,key)
                val alarm=pending(c,key,true)?:error("Could not create reminder")
                c.getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,next.timeInMillis,alarm)
                true
            }.getOrDefault(false)
        }
        fun cancel(c:Context,key:String){
            if(Demo.enabled(c))return
            cancelLegacy(c,key)
            pending(c,key,false)?.let{alarm->c.getSystemService(AlarmManager::class.java).cancel(alarm);alarm.cancel()}
            c.getSystemService(NotificationManager::class.java).cancel(key,0)
        }
        /** Persist only successful schedules. Habit reminder time is the same field
         * already edited from Add/Edit Habit; the receiver uses its matching key. */
        fun configure(c:Context,key:String,hour:Int,minute:Int,customTitle:String?=null):Boolean{
            val sample=Demo.enabled(c)
            val habit=if(key.startsWith(HABIT_PREFIX))FitTrackHabits.list(c).firstOrNull{it.id==key.removePrefix(HABIT_PREFIX)&&!it.archived}?:return false else null
            val custom=isCustomKey(key)
            val title=if(custom)(customTitle?:prefs(c).getString(titleKey(key),"").orEmpty()).takeIf(::validCustomTitle)?:return false else null
            if(habit==null&&!custom&&activities.none{it.key==key})return false
            if(hour !in 0..23||minute !in 0..59)return false
            if(custom&&title!=null&&customReminders(c).any{it.key!=key&&it.title.equals(title,ignoreCase=true)})return false
            // A demo Activity writes only preview_v1_* stores, never an OS alarm.
            if(!sample&&!schedule(c,key,hour,minute))return false
            val time=timeText(hour,minute)
            if(habit!=null)FitTrackHabits.save(c,habit.copy(reminder=time))
            prefs(c).edit().putString(timeKey(key),time).apply{
                if(title!=null)putString(titleKey(key),title)
            }.apply()
            return true
        }
        fun disable(c:Context,key:String){
            if(!Demo.enabled(c))cancel(c,key)
            if(key.startsWith(HABIT_PREFIX)){
                FitTrackHabits.list(c).firstOrNull{it.id==key.removePrefix(HABIT_PREFIX)}?.let{FitTrackHabits.save(c,it.copy(reminder=""))}
            }
            prefs(c).edit().remove(timeKey(key)).remove(titleKey(key)).apply()
        }
        /** Boot/update/timezone and one foreground process start repair persisted
         * alarms without repeatedly shifting an already scheduled day on resume. */
        @Volatile private var restored=false
        @Synchronized fun rescheduleIfNeeded(c:Context){
            if(Demo.enabled(c))return
            if(!notificationsAllowed(c)){restored=false;return}
            if(!restored){rescheduleConfigured(c);restored=true}
        }
        private fun rescheduleConfigured(c:Context){
            if(Demo.enabled(c)||!notificationsAllowed(c))return
            val store=prefs(c)
            activities.forEach{a->parseTime(store.getString(timeKey(a.key),"").orEmpty())?.let{schedule(c,a.key,it.first,it.second)}}
            customReminders(c).forEach{a->parseTime(a.time)?.let{schedule(c,a.key,it.first,it.second)}}
            FitTrackHabits.list(c).forEach{h->
                val key=habitKey(h.id)
                val time=parseTime(h.reminder)
                if(!h.archived&&time!=null){
                    if(schedule(c,key,time.first,time.second))store.edit().putString(timeKey(key),timeText(time.first,time.second)).apply()
                }else if(store.contains(timeKey(key))){cancel(c,key);store.edit().remove(timeKey(key)).apply()}
            }
        }
    }
}
