import { test } from "node:test";
import assert from "node:assert/strict";
import { Timestamp } from "firebase-admin/firestore";
import { median, operationsView, productsView, salesView } from "../src/dashboard/dashboardViews";

const date=(iso:string)=>Timestamp.fromDate(new Date(iso));
const dates=["2026-11-07","2026-11-08"];
const row=(id:string,more:Record<string,unknown>={},storeId="store")=>({id,data:{schemaVersion:1,orderId:id,
  businessId:"business",storeId,currency:"PEN",subtotalMinor:1000,createdAt:date("2026-11-08T13:00:00Z"),...more}});
const done=(id:string,more:Record<string,unknown>={},storeId="store")=>row(id,{status:"COMPLETED",
  completedAt:date("2026-11-08T15:00:00Z"),paymentStatus:"PAID",riderIntegration:{deliveryOutcome:"SUCCESS"},...more},storeId);
const line=(productId:string,quantity:number,unitPriceMinor:number,categoryId="cat-a",name=productId)=>
  ({productId,categoryId,name,quantity,unitPriceMinor,lineTotalMinor:quantity*unitPriceMinor});

test("sales view: only SUCCESS + PAID subtotals are sales; review, not-collected and failures stay apart",()=>{
  const completed=[done("paid",{subtotalMinor:2000,deliveryFeeMinor:500,tipMinor:300}),
    done("paid-b",{subtotalMinor:1000},"store-b"),
    done("review",{paymentStatus:"PENDING",collectionReview:{status:"OPEN"},subtotalMinor:700}),
    done("short",{paymentStatus:"PENDING",collectionReview:{status:"RESOLVED",resolution:{outcome:"NOT_FULLY_COLLECTED"}},subtotalMinor:400}),
    done("failed",{riderIntegration:{deliveryOutcome:"UNSUCCESSFUL"},paymentStatus:"PENDING"}),
    done("foreign",{subtotalMinor:9999},"other")];
  const v=salesView({businessId:"business",storeIds:["store","store-b"],dates,completed});
  assert.deepEqual([v.salesMinor,v.salesOrders,v.averageTicketMinor],[3000,2,1500]); // fee, tip and foreign excluded
  assert.deepEqual(v.inReview,{orders:1,subtotalMinor:700});
  assert.deepEqual(v.notCollected,{orders:1,subtotalMinor:400});
  assert.equal(v.unsuccessfulDeliveries,1);
  assert.deepEqual(v.byStore,[{storeId:"store",salesMinor:2000,salesOrders:1},{storeId:"store-b",salesMinor:1000,salesOrders:1}]);
  assert.equal(v.series.find(d=>d.date==="2026-11-08")?.salesMinor,3000);
  assert.equal(salesView({businessId:"business",storeIds:["store"],dates,completed:[]}).averageTicketMinor,null);
  assert.throws(()=>salesView({businessId:"business",storeIds:["store"],dates,completed:[done("x",{paymentStatus:"PENDING"})]}),
    (e:{code?:string})=>e.code==="DATA_INCONSISTENT");
});

test("operations view: explicit cohorts, medians with coverage and initial vs current estimate",()=>{
  const created=[
    row("a",{acceptedAt:date("2026-11-08T13:02:00Z"),readyAt:date("2026-11-08T13:22:00Z"),
      estimatedPreparationMinutes:15,estimatedReadyAt:date("2026-11-08T13:27:00Z")}), // late vs HU19, on time vs HU20
    row("b",{acceptedAt:date("2026-11-08T13:04:00Z"),readyAt:date("2026-11-08T13:14:00Z"),
      estimatedPreparationMinutes:15,estimatedReadyAt:date("2026-11-08T13:19:00Z")}),
    row("c",{acceptedAt:date("2026-11-08T13:06:00Z")}), // accepted, not ready yet: no preparation sample
    row("r1",{rejectedAt:date("2026-11-08T13:01:00Z"),rejectionReason:"OUT_OF_STOCK"}),
    row("r2",{rejectedAt:date("2026-11-08T13:01:00Z")}),
    row("x",{status:"CANCELLED",cancelledAt:date("2026-11-08T13:01:00Z")})];
  const completed=[done("p1",{readyAt:date("2026-11-08T14:00:00Z"),pickedUpAt:date("2026-11-08T14:10:00Z")}),
    done("p2",{riderIntegration:{deliveryOutcome:"UNSUCCESSFUL"},paymentStatus:"PENDING"}), // legacy: no pickedUpAt
    done("p3",{readyAt:date("2026-11-08T14:00:00Z"),pickedUpAt:date("2026-11-08T14:30:00Z")})];
  const v=operationsView({businessId:"business",storeIds:["store"],dates,created,completed});
  assert.deepEqual([v.decisions.orders,v.decisions.accepted,v.decisions.rejected,v.decisions.cancelled,v.decisions.acceptanceRate],[6,3,2,1,60]);
  assert.deepEqual(v.decisions.rejectionsByReason,[{reason:"NOT_RECORDED",count:1},{reason:"OUT_OF_STOCK",count:1}]);
  assert.deepEqual(v.acceptanceTime,{medianSeconds:240,measured:3,eligible:3});
  assert.deepEqual(v.preparationTime,{medianSeconds:900,measured:2,eligible:3});
  assert.deepEqual(v.estimates,{compared:2,withinInitial:1,withinCurrent:2});
  assert.deepEqual(v.deliveries,{completed:3,success:2,unsuccessful:1,unsuccessfulRate:33.33});
  assert.deepEqual(v.pickupWait,{medianSeconds:1200,measured:2,eligible:3});
  assert.deepEqual(v.deliveryTime,{medianSeconds:2400,measured:2,eligible:3});
  for(const bad of [row("bad",{acceptedAt:"yesterday"}),row("both",{acceptedAt:date("2026-11-08T13:02:00Z"),rejectedAt:date("2026-11-08T13:02:00Z")}),
    row("back",{acceptedAt:date("2026-11-08T12:00:00Z")})])
    assert.throws(()=>operationsView({businessId:"business",storeIds:["store"],dates,created:[bad],completed:[]}));
  assert.equal(median([]),null);assert.equal(median([1,4]),3);
});

test("products view: grouped by productId and historical categoryId; lines must match the subtotal",()=>{
  const completed=[
    done("o1",{subtotalMinor:2600,items:[line("burger",2,1000,"cat-a","Burger"),line("soda",2,300,"cat-b")]}),
    done("o2",{subtotalMinor:1100,completedAt:date("2026-11-08T16:00:00Z"),
      items:[line("burger",1,1100,"cat-a","Burger doble")]}), // renamed later: latest snapshot names it
    done("review",{paymentStatus:"PENDING",collectionReview:{status:"OPEN"},subtotalMinor:300,items:[line("soda",1,300,"cat-b")]})];
  const v=productsView({businessId:"business",storeIds:["store"],dates,completed,categoryNames:new Map([["cat-a","Hamburguesas"]])});
  assert.equal(v.salesMinor,3700);
  assert.deepEqual(v.topByUnits.map(p=>[p.productId,p.name,p.units]),[["burger","Burger doble",3],["soda","soda",2]]);
  assert.deepEqual(v.topByAmount.map(p=>[p.productId,p.amountMinor]),[["burger",3100],["soda",600]]);
  assert.deepEqual(v.byCategory,[{categoryId:"cat-a",name:"Hamburguesas",units:3,amountMinor:3100},
    {categoryId:"cat-b",name:null,units:2,amountMinor:600}]); // deleted/unknown category keeps its historical id
  for(const items of [[line("burger",1,999)],[{...line("burger",1,1000),lineTotalMinor:900}],[]])
    assert.throws(()=>productsView({businessId:"business",storeIds:["store"],dates,
      completed:[done("bad",{items})],categoryNames:new Map()}),(e:{code?:string})=>e.code==="DATA_INCONSISTENT");
});
