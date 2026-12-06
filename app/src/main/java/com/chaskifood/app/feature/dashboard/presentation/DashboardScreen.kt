package com.chaskifood.app.feature.dashboard.presentation

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.chaskifood.app.feature.dashboard.domain.*
import com.chaskifood.app.ui.theme.ChaskiPrimary
import com.github.mikephil.charting.compose.BarChart
import com.github.mikephil.charting.compose.LineChart
import com.github.mikephil.charting.compose.PieChart
import com.github.mikephil.charting.data.*
import com.patrykandpatrick.vico.compose.cartesian.CartesianChartHost
import com.patrykandpatrick.vico.compose.cartesian.axis.rememberBottom
import com.patrykandpatrick.vico.compose.cartesian.axis.rememberStart
import com.patrykandpatrick.vico.compose.cartesian.layer.rememberColumnCartesianLayer
import com.patrykandpatrick.vico.compose.cartesian.rememberCartesianChart
import com.patrykandpatrick.vico.core.cartesian.axis.HorizontalAxis
import com.patrykandpatrick.vico.core.cartesian.axis.VerticalAxis
import com.patrykandpatrick.vico.core.cartesian.data.CartesianChartModelProducer
import com.patrykandpatrick.vico.core.cartesian.data.CartesianValueFormatter
import com.patrykandpatrick.vico.core.cartesian.data.columnSeries
import java.util.Locale

/** HU28 (Pencil XmisW/A5qr8/qHpBu/FCvok/xwFPt): three navigable dashboards sharing period and store. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DashboardScreen(onBack:()->Unit,viewModel:DashboardViewModel=hiltViewModel(),
                             onAssistant:(Int,String?)->Unit={_,_->}) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    Scaffold(topBar={TopAppBar(title={Text("Indicadores")},navigationIcon={
        IconButton(onClick=onBack){Icon(Icons.AutoMirrored.Filled.ArrowBack,"Volver")}
    })}){padding->
        DashboardContent(state,Modifier.padding(padding),viewModel::selectView,viewModel::selectDays,viewModel::selectStore,viewModel::refresh,
            onAssistant={onAssistant(state.days,state.storeId)})
    }
}

private val DashboardView.label get() = when(this){
    DashboardView.SALES->"Ventas"; DashboardView.OPERATIONS->"Operación"; DashboardView.PRODUCTS->"Productos" }

@Composable
internal fun DashboardContent(state:DashboardUiState,modifier:Modifier,onView:(DashboardView)->Unit,onDays:(Int)->Unit,
                              onStore:(String?)->Unit,onRetry:()->Unit,onAssistant:()->Unit={}) {
    Column(modifier.fillMaxSize()) {
        TabRow(selectedTabIndex=state.view.ordinal) {
            DashboardView.entries.forEach{view->Tab(selected=state.view==view,onClick={onView(view)},text={Text(view.label)})}
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),verticalArrangement=Arrangement.spacedBy(16.dp)) {
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                listOf(7,30,90).forEach{days->FilterChip(selected=state.days==days,onClick={onDays(days)},label={Text("$days días")})}
            }
            if(state.stores.isNotEmpty())Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                FilterChip(selected=state.storeId==null,onClick={onStore(null)},label={Text("Todos los locales autorizados")})
                state.stores.forEach{store->FilterChip(selected=state.storeId==store.storeId,onClick={onStore(store.storeId)},label={Text(store.name)})}
            }
            Text("Días calendario de Lima, incluido hoy.",style=MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick=onAssistant,enabled=state.data!=null && !state.loading && !state.denied,
                modifier=Modifier.fillMaxWidth()) {
                Icon(Icons.Filled.Insights,contentDescription=null)
                Spacer(Modifier.width(8.dp))
                Text("Consultar indicadores con IA")
            }
            when {
                state.loading->CircularProgressIndicator()
                state.denied->Notice("No tienes acceso a estos indicadores",state.message?:"Solo el propietario o un responsable de sus locales puede verlos.")
                state.failure!=null->{
                    Notice(when(state.failure){DashboardFailure.LIMIT_EXCEEDED->"Demasiados pedidos para este periodo"
                        DashboardFailure.INCONSISTENT->"No pudimos calcular los indicadores"; else->"Sin conexión"},state.message.orEmpty())
                    if(state.failure==DashboardFailure.LIMIT_EXCEEDED && state.days>7)OutlinedButton(onClick={onDays(7)}){Text("Ver últimos 7 días")}
                    else OutlinedButton(onClick=onRetry){Text("Reintentar")}
                }
                else->when(val data=state.data){
                    is SalesData->SalesDashboard(data)
                    is OperationsData->OperationsDashboard(data)
                    is ProductsData->ProductsDashboard(data)
                    null->Unit
                }
            }
        }
    }
}

// ---------- D1 · Ventas e ingresos ----------
@Composable private fun SalesDashboard(data:SalesData) {
    if(!data.hasAnyActivity){Notice("Aún no hay ventas en estos ${data.header.days} días","Cuando tus pedidos se entreguen y se cobren aparecerán aquí.");return}
    val chartColor=ChaskiPrimary.toArgb()
    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        Kpi("Ventas",money(data.salesMinor),Modifier.weight(1f))
        Kpi("Pedidos con venta",data.salesOrders.toString(),Modifier.weight(1f))
        Kpi("Ticket promedio",data.averageTicketMinor?.let(::money)?:"—",Modifier.weight(1f))
    }
    Section("Ventas por día") {
        val line=remember(data.series,chartColor){LineData(LineDataSet(data.series.mapIndexed{i,d->Entry(i.toFloat(),d.salesMinor/100f)},
            "Ventas (S/)").apply{color=chartColor;lineWidth=2f})}
        LineChart(data=line,modifier=Modifier.fillMaxWidth().height(200.dp),contentDescription="Ventas por día: ${money(data.salesMinor)} en total",
            setup={description.isEnabled=false;axisRight.isEnabled=false;axisLeft.axisMinimum=0f})
    }
    if(data.byStore.size>1)Section("Ventas por local") {
        val names=data.header.stores.associate{it.storeId to it.name}
        val bars=remember(data.byStore,chartColor){BarData(BarDataSet(data.byStore.mapIndexed{i,s->BarEntry(i.toFloat(),s.salesMinor/100f)},
            "Ventas por local (S/)").apply{color=chartColor})}
        BarChart(data=bars,modifier=Modifier.fillMaxWidth().height(180.dp),
            contentDescription=data.byStore.joinToString{"${names[it.storeId]?:"Local"}: ${money(it.salesMinor)}"},
            setup={description.isEnabled=false;axisRight.isEnabled=false;axisLeft.axisMinimum=0f})
        data.byStore.forEach{s->Line(names[s.storeId]?:"Local","${money(s.salesMinor)} · ${s.salesOrders} pedidos")}
    }
    Section("Fuera de ventas") {
        Line("Cobro en revisión","${data.inReview.orders} · ${money(data.inReview.subtotalMinor)}")
        Line("No cobrado (conciliado)","${data.notCollected.orders} · ${money(data.notCollected.subtotalMinor)}")
        Line("Entregas no exitosas",data.unsuccessfulDeliveries.toString())
    }
    Text("Ventas: productos de pedidos entregados y con cobro registrado. No incluye envío, propina ni excedentes.",
        style=MaterialTheme.typography.bodySmall)
}

// ---------- D2 · Desempeño operativo ----------
@Composable private fun OperationsDashboard(data:OperationsData) {
    val d=data.decisions
    if(d.orders==0 && data.deliveries.completed==0){Notice("Sin pedidos en estos ${data.header.days} días","Cuando recibas pedidos verás aquí su desempeño.");return}
    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        Kpi("Aceptación",d.acceptanceRate?.let{"${it} %"}?:"Sin decisiones",Modifier.weight(1f),"${d.accepted} de ${d.accepted+d.rejected} decididos")
        Kpi("Acepta en",minutes(data.acceptanceTime),Modifier.weight(1f),coverage(data.acceptanceTime))
        Kpi("Prepara en",minutes(data.preparationTime),Modifier.weight(1f),coverage(data.preparationTime))
    }
    Section("Rechazos por motivo") {
        if(d.rejectionsByReason.isEmpty())Text("Sin rechazos en este periodo.")
        else {
            RejectionsChart(d.rejectionsByReason)
            d.rejectionsByReason.forEach{Line(reasonLabel(it.reason),it.count.toString())}
        }
    }
    Section("Cumplimiento de la estimación") {
        val e=data.estimates
        if(e.compared==0)Text("Aún no hay pedidos listos para comparar.")
        else {
            Share("Listo a tiempo · estimación inicial",e.withinInitial,e.compared)
            Share("Listo a tiempo · con ampliaciones",e.withinCurrent,e.compared)
            Text("${e.compared} pedidos listos comparados",style=MaterialTheme.typography.bodySmall)
        }
    }
    Section("Entrega") {
        val del=data.deliveries
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            Kpi("No exitosas",del.unsuccessfulRate?.let{"${it} %"}?:"—",Modifier.weight(1f),"${del.unsuccessful} de ${del.completed} terminados")
            Kpi("Espera de recojo",minutes(data.pickupWait),Modifier.weight(1f),coverage(data.pickupWait))
            Kpi("Reparto",minutes(data.deliveryTime),Modifier.weight(1f),coverage(data.deliveryTime))
        }
        Text("Se miden los pedidos terminados en el periodo, con entrega exitosa o no exitosa. Recojo y reparto solo cuentan los "+
            "pedidos recogidos desde que se registra la hora de recojo.",style=MaterialTheme.typography.bodySmall)
    }
    Line("Cancelados por el cliente",d.cancelled.toString())
}

@Composable private fun RejectionsChart(rows:List<RejectionCount>) {
    val producer=remember{CartesianChartModelProducer()}
    LaunchedEffect(rows){producer.runTransaction{columnSeries{series(rows.map{it.count})}}}
    val labels=rows.map{reasonLabel(it.reason)}
    CartesianChartHost(
        chart=rememberCartesianChart(rememberColumnCartesianLayer(),startAxis=VerticalAxis.rememberStart(),
            bottomAxis=HorizontalAxis.rememberBottom(valueFormatter=CartesianValueFormatter{_,x,_->labels.getOrElse(x.toInt()){""}.take(12)})),
        modelProducer=producer,modifier=Modifier.fillMaxWidth().height(180.dp))
}

private fun reasonLabel(code:String)=when(code){
    "STORE_BUSY"->"Local ocupado"; "PRODUCT_UNAVAILABLE"->"Producto no disponible"; "CLOSING_SOON"->"Por cerrar"
    "OTHER"->"Otro motivo"; "NOT_RECORDED"->"Sin motivo registrado"; else->"Otro motivo" }

// ---------- D3 · Rendimiento de productos ----------
@Composable private fun ProductsDashboard(data:ProductsData) {
    if(data.productsSold==0){Notice("Aún no hay productos vendidos en estos ${data.header.days} días","Solo cuentan los pedidos entregados y cobrados.");return}
    var byAmount by rememberSaveable{mutableStateOf(false)}
    Section("Top 10 productos") {
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            FilterChip(selected=!byAmount,onClick={byAmount=false},label={Text("Por unidades")})
            FilterChip(selected=byAmount,onClick={byAmount=true},label={Text("Por ventas")})
        }
        val rows=if(byAmount)data.topByAmount else data.topByUnits
        val max=rows.maxOfOrNull{if(byAmount)it.amountMinor else it.units.toLong()}?.coerceAtLeast(1)?:1
        rows.forEach{p->
            val value=if(byAmount)p.amountMinor else p.units.toLong()
            Line(p.name,if(byAmount)money(p.amountMinor) else "${p.units} u.")
            LinearProgressIndicator(progress={value.toFloat()/max},modifier=Modifier.fillMaxWidth())
        }
    }
    Section("Ventas por categoría") {
        val colors=listOf(ChaskiPrimary.toArgb(),MaterialTheme.colorScheme.onSurface.toArgb(),MaterialTheme.colorScheme.outline.toArgb(),
            MaterialTheme.colorScheme.tertiary.toArgb(),MaterialTheme.colorScheme.secondary.toArgb())
        val labels=categoryLabels(data.byCategory)
        val pie=remember(data.byCategory){PieData(PieDataSet(data.byCategory.mapIndexed{i,c->PieEntry(c.amountMinor/100f,labels[i])},
            "Ventas por categoría").apply{this.colors=colors;isDrawValuesEnabled=false})}
        PieChart(data=pie,modifier=Modifier.fillMaxWidth().height(220.dp),
            contentDescription=data.byCategory.mapIndexed{i,c->"${labels[i]}: ${money(c.amountMinor)}"}.joinToString(),
            setup={description.isEnabled=false;holeRadius=55f;isDrawEntryLabelsEnabled=false})
        data.byCategory.forEachIndexed{i,c->Line(labels[i],"${money(c.amountMinor)} · ${percent(c.amountMinor,data.salesMinor)}")}
    }
    Text("Solo pedidos con venta. Cada producto se agrupa por su identificador aunque cambie de nombre, y cada venta por la "+
        "categoría que tenía al venderse.",style=MaterialTheme.typography.bodySmall)
}

// ---------- shared pieces ----------
@Composable private fun Kpi(label:String,value:String,modifier:Modifier,sub:String?=null) {
    Surface(modifier,shape=MaterialTheme.shapes.medium,color=MaterialTheme.colorScheme.surfaceVariant) {
        Column(Modifier.padding(10.dp),verticalArrangement=Arrangement.spacedBy(2.dp)) {
            Text(label,style=MaterialTheme.typography.labelMedium)
            Text(value,style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold)
            if(sub!=null)Text(sub,style=MaterialTheme.typography.bodySmall)
        }
    }
}
@Composable private fun Section(title:String,content:@Composable ColumnScope.()->Unit) {
    ElevatedCard(Modifier.fillMaxWidth()) {Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Text(title,style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold); content()
    }}
}
@Composable private fun Line(label:String,value:String) {
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
        Text(label,Modifier.weight(1f),style=MaterialTheme.typography.bodyMedium); Text(value,fontWeight=FontWeight.Bold)
    }
}
@Composable private fun Share(label:String,part:Int,total:Int) {
    Line(label,percent(part.toLong(),total.toLong()))
    LinearProgressIndicator(progress={if(total==0)0f else part.toFloat()/total},modifier=Modifier.fillMaxWidth())
}
@Composable private fun Notice(title:String,message:String) {
    Column(verticalArrangement=Arrangement.spacedBy(4.dp)) {
        Text(title,style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold); Text(message)
    }
}
/**
 * Several deleted categories must stay distinguishable: they are numbered in the (stable) order the backend returns,
 * never merged and never relabelled with a current category.
 */
internal fun categoryLabels(rows:List<CategorySales>):List<String> {
    val deleted=rows.count{it.name==null};var n=0
    return rows.map{ it.name ?: if(deleted==1)"Categoría eliminada" else "Categoría eliminada ${++n}" }
}
/** A median without samples is "Sin datos", never "0 min". */
internal fun minutes(t:Timing):String = t.medianSeconds?.let{ s -> if(s<60)"< 1 min" else "${(s+30)/60} min" }?:"Sin datos"
internal fun coverage(t:Timing):String = "mediana · ${t.measured}/${t.eligible}"
private fun percent(part:Long,total:Long)=if(total<=0)"—" else "${Math.round(part*100.0/total)} %"
private fun money(minor:Long)=String.format(Locale.Builder().setLanguage("es").setRegion("PE").build(),"S/ %,.2f",minor/100.0)

@Preview(showBackground=true,widthDp=360,heightDp=1100)
@Composable private fun SalesDashboardPreview() {
    val header=DashboardHeader("preview",7,null,0,listOf(DashboardStore("a","Local de ejemplo · Centro"),DashboardStore("b","Local de ejemplo · Norte")))
    val data=SalesData(header,4800,2,2400,(0..6).map{SalesDay("2026-11-0${it+1}",if(it==6)4800 else 0,if(it==6)2 else 0)},
        listOf(StoreSales("a",2400,1),StoreSales("b",2400,1)),OrdersAmount(1,700),OrdersAmount(0,0),1)
    MaterialTheme{DashboardContent(DashboardUiState(loading=false,stores=header.stores,data=data),Modifier,{},{},{},{})}
}

@Preview(showBackground=true,widthDp=360,heightDp=1200)
@Composable private fun OperationsDashboardPreview() {
    val header=DashboardHeader("preview",30,null,0,emptyList())
    val data=OperationsData(header,Decisions(50,46,4,3,92.0,listOf(RejectionCount("STORE_BUSY",2),RejectionCount("NOT_RECORDED",2))),
        Timing(120,46,46),Timing(1080,40,46),EstimateCompliance(40,28,35),Deliveries(48,46,2,4.17),Timing(360,12,48),Timing(null,0,48))
    MaterialTheme{DashboardContent(DashboardUiState(loading=false,view=DashboardView.OPERATIONS,days=30,data=data),Modifier,{},{},{},{})}
}

@Preview(showBackground=true,widthDp=360,heightDp=800)
@Composable private fun LimitExceededPreview() {
    MaterialTheme{DashboardContent(DashboardUiState(loading=false,days=90,failure=DashboardFailure.LIMIT_EXCEEDED,
        message="Hay demasiados pedidos en este periodo. No mostramos cifras incompletas."),Modifier,{},{},{},{})}
}
