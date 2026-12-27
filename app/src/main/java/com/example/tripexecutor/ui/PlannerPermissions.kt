package com.example.tripexecutor.ui

import android.content.Context
import androidx.compose.runtime.*
import com.example.tripexecutor.provider.autoRoutesEnabled
import com.example.tripexecutor.provider.publicInfoEnabled

/** One instance per open send dialog. Positive choices are staged until
 * Studio accepts a valid request. Withdrawing access is immediate, including
 * the fallback preference used by earlier versions of the app. */
internal class PlannerPermissions(private val ctx:Context,private val onRevoke:()->Unit) {
    private val prefs=ctx.getSharedPreferences("layers04",0)
    private var allowResearch=false
    private var allowRoutes=false
    var online by mutableStateOf(ctx.publicInfoEnabled())
        private set
    var routes by mutableStateOf(ctx.autoRoutesEnabled())
        private set

    fun research(checked:Boolean){
        if(online==checked)return
        online=checked
        allowResearch=checked
        if(!checked){
            // Route permission is independent in Map settings. Discard any
            // pending enable; do not grant it by re-checking the parent.
            allowRoutes=false
            routes=ctx.autoRoutesEnabled()
            prefs.edit().putBoolean("research",false).apply()
            onRevoke()
        }
    }

    fun routing(checked:Boolean){
        if(routes==checked || checked && !online)return
        routes=checked
        allowRoutes=checked
        if(!checked)prefs.edit().putBoolean("routes61",false).apply()
    }

    fun scope():Pair<Boolean,Boolean>{
        val search=online && (allowResearch || ctx.publicInfoEnabled())
        return search to (search && routes && (allowRoutes || ctx.autoRoutesEnabled()))
    }

    fun approve(){
        // A dialog that was merely opened must never restore a permission
        // revoked elsewhere while the app was in the background.
        if(!online || !allowResearch && !ctx.publicInfoEnabled())return
        if(!allowResearch && !allowRoutes)return
        val edit=prefs.edit()
        if(allowResearch)edit.putBoolean("research",true)
        if(allowRoutes && routes)edit.putBoolean("routes61",true)
        allowResearch=false
        allowRoutes=false
        edit.apply()
    }
}
