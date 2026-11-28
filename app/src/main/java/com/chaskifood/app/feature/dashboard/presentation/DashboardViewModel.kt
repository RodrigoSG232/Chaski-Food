package com.chaskifood.app.feature.dashboard.presentation

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.chaskifood.app.core.access.data.SharedAccessContext
import com.chaskifood.app.core.access.domain.*
import com.chaskifood.app.feature.cart.data.CartSessionSource
import com.chaskifood.app.feature.dashboard.domain.*
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

/** [failure] distinguishes why nothing is shown; private data is dropped (data=null) on any failure or denial. */
enum class DashboardFailure { UNAVAILABLE, LIMIT_EXCEEDED, INCONSISTENT }
data class DashboardUiState(val loading:Boolean=true,val view:DashboardView=DashboardView.SALES,val days:Int=7,
    val storeId:String?=null,val stores:List<DashboardStore> = emptyList(),val data:DashboardViewData?=null,
    val message:String?=null,val denied:Boolean=false,val failure:DashboardFailure?=null)

@HiltViewModel
internal class DashboardViewModel @Inject constructor(private val repository:DashboardRepository,
    private val access:SharedAccessContext,private val sessions:CartSessionSource,
    savedState:SavedStateHandle):ViewModel() {
    private val businessId:String?=savedState["businessId"]
    private val mutable=MutableStateFlow(DashboardUiState())
    val state=mutable.asStateFlow()
    private var context:DashboardContext?=null
    private var job:Job?=null
    init {
        if(businessId==null || !businessId.matches(Regex("[A-Za-z0-9_-]{1,128}"))) {
            mutable.value=DashboardUiState(loading=false,denied=true,message="Negocio inválido.")
        } else viewModelScope.launch {
            combine(access.states,sessions.sessions){_,_->currentContext()}.distinctUntilChanged().collect{next->
                job?.cancel();context=next
                if(next==null)mutable.value=DashboardUiState(loading=false,denied=true,
                    message="No hay autorización vigente para consultar este dashboard.")
                else {mutable.value=DashboardUiState(view=mutable.value.view,days=mutable.value.days);fetch(next)}
            }
        }
    }
    private fun currentContext():DashboardContext? {
        val id=businessId?:return null
        val session=sessions.current();val uid=session.uid?:return null
        val current=access.currentState();val resolved=current.resolution as? AccessResolution.Resolved?:return null
        val revision=current.serverRevision?:return null
        if(resolved.identity.session.uid!=uid || current.origin.session!=resolved.identity.session)return null
        val permitted=resolved.capabilities.grants.any{it.capability==AccessCapability.READ_BUSINESS_METRICS && when(val scope=it.scope){
            is AccessScope.Business->scope.businessId==id
            is AccessScope.Store->scope.businessId==id
            else->false
        }}
        return if(permitted)DashboardContext(uid,session.generation,id,revision,current.origin)else null
    }
    fun selectDays(days:Int){if(days !in setOf(7,30,90)||days==mutable.value.days)return
        mutable.value=mutable.value.copy(days=days);refresh()}
    fun selectView(view:DashboardView){if(view==mutable.value.view)return
        mutable.value=mutable.value.copy(view=view);refresh()}
    fun selectStore(storeId:String?){if(storeId==mutable.value.storeId)return
        if(storeId!=null && mutable.value.stores.none{it.storeId==storeId})return
        mutable.value=mutable.value.copy(storeId=storeId);refresh()}
    fun refresh(){context?.let{fetch(it)}}
    private fun fetch(expected:DashboardContext){
        job?.cancel()
        val view=mutable.value.view;val days=mutable.value.days;val store=mutable.value.storeId
        mutable.value=mutable.value.copy(loading=true,data=null,message=null,denied=false,failure=null)
        job=viewModelScope.launch {
            val result=try{repository.read(expected,view,days,store)}catch(e:CancellationException){throw e}
                catch(_:Exception){DashboardResult.Unavailable}
            // A late answer for another tab, period, store or session is discarded (the job is also cancelled).
            val now=mutable.value
            if(context!=expected || currentContext()!=expected || now.view!=view || now.days!=days || now.storeId!=store)return@launch
            mutable.value=when(result){
                is DashboardResult.Loaded->now.copy(loading=false,data=result.data,stores=result.data.header.stores)
                DashboardResult.Denied,DashboardResult.Stale->DashboardUiState(loading=false,view=view,days=days,
                    denied=true,message="La autorización cambió. Vuelve a comprobar tu acceso.")
                DashboardResult.LimitExceeded->now.copy(loading=false,failure=DashboardFailure.LIMIT_EXCEEDED,
                    message="Hay demasiados pedidos en este periodo. No mostramos cifras incompletas: elige un periodo más corto o un solo local.")
                DashboardResult.Inconsistent->now.copy(loading=false,failure=DashboardFailure.INCONSISTENT,
                    message="Encontramos datos de pedidos que no cumplen las reglas. No se muestran cifras parciales.")
                DashboardResult.Unavailable->now.copy(loading=false,failure=DashboardFailure.UNAVAILABLE,
                    message="No pudimos cargar los indicadores. Revisa tu conexión e inténtalo nuevamente.")
            }
        }
    }
}
