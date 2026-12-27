package com.example.tripexecutor.ui

import androidx.compose.runtime.*
import com.example.tripexecutor.provider.RouteResult
import kotlinx.coroutines.Job

/** Only a separately identified driving fallback can be read in reverse.
 * Leave the verified price and its expiry available to the taxi tab alone. */
internal fun CloudApproach.drivingOption():CloudApproach? {
    if(key.mode!="打车" || proof?.carTime!=true)return null
    return copy(key=key.copy(mode="驾车"),advice=null,proof=proof.copy(carTime=false,reference=null))
}

/** A transit response may include an independent taxi quote. A price alone
 * is not a duration and a driving line is not a dedicated taxi estimate. */
internal class SegmentChoices(private val routes:Map<String,CloudApproach>,private val now:Long) {
    private val taxi=routes["打车"]
    private val transit=routes["公交"]
    // Only an explicitly tagged driving fallback proves the reverse
    // comparison. A metered-taxi estimate never creates a driving route.
    private val directDrive=routes["驾车"]
    private val fallbackDrive=taxi?.drivingOption()
    private fun CloudApproach.live()=proof?.expired(now)==false && line.checkedAt<=now
    // Prefer a current estimate. A previous receipt is still useful when
    // neither the taxi nor its independent driving comparison is current.
    private val driving=directDrive?.takeIf{it.live()} ?: fallbackDrive?.takeIf{it.live()}
        ?: directDrive ?: fallbackDrive
    private val embedded=transit?.proof?.taxi?.takeIf{it.fresh(now)}
    private val useEmbedded=embedded?.metres!=null && embedded.duration!=null &&
        (taxi==null || taxi.proof==null || taxi.proof.carTime || taxi.proof.expired(now) || embedded.checkedAt>taxi.line.checkedAt)
    private val taxiBasis=if(useEmbedded)transit else taxi?.takeIf{it.live()}
        ?: directDrive?.takeIf{it.live()} ?: taxi ?: directDrive
    val carTime=!useEmbedded && (taxiBasis==null || taxiBasis.key.mode=="驾车" || taxiBasis.proof?.carTime==true)
    val price=if(taxiBasis!=null)listOfNotNull(taxiBasis,taxi,transit,routes["驾车"]).firstNotNullOfOrNull{leg->
        leg.proof?.taxi?.takeIf{it.note!=null && it.fresh(now) &&
            leg.key.from==taxiBasis.key.from && leg.key.to==taxiBasis.key.to}
    }else embedded?.takeIf{it.note!=null}

    private val taxiRoute:CloudApproach?=taxiBasis?.let{base->
        val proof=base.proof ?: return@let null
        val key=base.key.copy(mode="打车")
        if(useEmbedded && embedded!=null){
            // Keep a quote independently of any bus shape, transfer, ticket
            // deadline or arrival time attached to the enclosing response.
            val seconds=requireNotNull(embedded.seconds)
            val line=RouteResult(emptyList(),requireNotNull(embedded.duration),requireNotNull(embedded.metres),
                true,embedded.source,embedded.checkedAt)
            base.copy(key=key,line=line,references=emptyList(),advice=null,assumption=null,pickups=emptyList(),
                avoidsSteps=false,proof=proof.copy(validUntil=embedded.validUntil,seconds=seconds,parts=emptyList(),
                    walking=null,arrival=proof.departure?.plusSeconds(seconds.toLong()),latest=null,reserve=0,safety=0,
                    night=false,deadline=false,reference=null,dated=false,carTime=false,taxi=price ?: embedded,
                    transitFare=null))
        }else if(base.key.mode=="驾车"){
            base.copy(key=key,advice=null,proof=proof.copy(carTime=true,taxi=price ?: proof.taxi))
        }else if(price!=null && proof.taxi!=price)base.copy(proof=proof.copy(taxi=price)) else base
    }
    val nextExpiry=routes.values.flatMap{listOfNotNull(it.proof?.validUntil,it.proof?.taxi?.validUntil)}
        .filter{it>now}.minOrNull()

    fun measured(mode:String)=when(mode){
        "打车" -> taxiRoute
        "驾车" -> driving
        else -> routes[mode]
    }
    fun expired(mode:String)=measured(mode)?.proof?.expired(now)==true
    fun needsLookup(mode:String):Boolean {
        if(mode=="打车" && useEmbedded)return false
        val proof=(if(mode=="驾车")driving else routes[mode])?.proof ?: return true
        return proof.expired(now) || mode=="打车" && proof.taxi!=null && !proof.taxi.fresh(now)
    }

    fun results(local:Map<String,RouteResult>):Map<String,RouteResult> {
        val known=(local+routes.mapValues{it.value.line}).toMutableMap()
        if(driving!=null)known["驾车"]=driving.line
        (taxiRoute?.line ?: known["驾车"])?.let{known["打车"]=it}
        return known
    }
}

/** Only call from a click, never from an effect. A failed automatic
 * comparison can be retried explicitly, without retrying on every tap. */
internal class SegmentQuery {
    var running by mutableStateOf(false)
        private set
    var failure by mutableStateOf<Pair<String,String>?>(null)
        private set
    private val attempts=mutableMapOf<String,Long>()
    private val refreshed=mutableMapOf<String,Long>()
    private var task:Job?=null

    fun request(vm:MainViewModel,plan:SegmentPlan,mode:String,refresh:Boolean) {
        if(running || !plan.view.link.allows(mode) || !vm.cloud.resources.canCompare(plan))return
        val now=android.os.SystemClock.elapsedRealtime()
        if(!refresh && attempts[mode]?.let{now-it<30_000L}==true)return
        if(refresh && refreshed[mode]?.let{now-it<15_000L}==true){
            vm.report("刚刚已刷新这段"+mode+"交通")
            return
        }
        attempts[mode]=now
        running=true
        failure=null
        task=vm.cloud.launchWork(onError={failure=mode to it}){
            try {
                vm.cloud.resources.compare(plan,mode,refresh)
                attempts.remove(mode)
                if(refresh)refreshed[mode]=android.os.SystemClock.elapsedRealtime()
            }finally { running=false }
        }
    }

    fun cancel(){task?.cancel()}
}
