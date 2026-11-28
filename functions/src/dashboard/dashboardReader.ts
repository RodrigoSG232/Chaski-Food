import { Auth } from "firebase-admin/auth";
import { Firestore, Timestamp } from "firebase-admin/firestore";
import { CommercialAccessService } from "../access/commercialAccessService";
import { CommercialIdentity } from "../auth/verifyBuyerToken";
import { OrderHttpError } from "../orders/orderRequest";
import { aggregateDashboard, dashboardWindow, DashboardOrder, DashboardQuery } from "./dashboardPolicy";
import { operationsView, productsView, salesView } from "./dashboardViews";

const maxRows=3000;
export class DashboardReader {
  constructor(private readonly db:Firestore,private readonly auth:Auth,private readonly now:()=>number=Date.now){}
  async read(actor:CommercialIdentity,query:DashboardQuery) {
    const window=dashboardWindow(query.days,this.now());
    return this.db.runTransaction(async tx=>{
      const scope=await new CommercialAccessService(this.db,this.auth).dashboardScope(tx,actor,query.businessId);
      const stores=scope.allStores
        ? (await tx.get(this.db.collection("stores").where("businessId","==",query.businessId))).docs
        : await Promise.all(scope.storeIds.map(id=>tx.get(this.db.doc(`stores/${id}`))));
      const options=stores.map(doc=>{
        const data=doc.data();
        if(!data || data.businessId!==query.businessId || typeof data.name!=="string" || !data.name.trim())
          throw new OrderHttpError("DATA_INCONSISTENT",503,true);
        return {storeId:doc.id,name:data.name.trim()};
      }).sort((a,b)=>a.name.localeCompare(b.name));
      if(query.storeId && !options.some(option=>option.storeId===query.storeId))throw new OrderHttpError("ACCESS_DENIED",403);
      const storeIds=query.storeId?[query.storeId]:options.map(option=>option.storeId);
      const rows=async(field:"createdAt"|"completedAt"):Promise<DashboardOrder[]>=>{
        const snapshot=await tx.get(this.db.collection("food_orders").where("businessId","==",query.businessId)
          .where(field,">=",Timestamp.fromMillis(window.start))
          .where(field,"<=",Timestamp.fromMillis(window.end)).limit(maxRows+1));
        // D-C4: never aggregate a truncated window as if it were complete.
        if(snapshot.size>maxRows)throw new OrderHttpError("DASHBOARD_LIMIT_EXCEEDED",503,true);
        return snapshot.docs.map(doc=>({id:doc.id,data:doc.data()}));
      };
      const header={businessId:query.businessId,days:query.days,storeId:query.storeId,
        generatedAtEpochMillis:window.end,timeZone:"America/Lima",currency:"PEN",stores:options};
      const input={businessId:query.businessId,storeIds,dates:window.dates};
      if(query.view==="sales")return {contractVersion:2,...header,...salesView({...input,completed:await rows("completedAt")})};
      if(query.view==="operations")return {contractVersion:2,...header,
        ...operationsView({...input,created:await rows("createdAt"),completed:await rows("completedAt")})};
      if(query.view==="products"){
        const completed=await rows("completedAt");
        // Current names of the business categories (one query); the grouping key stays the historical categoryId.
        const categories=await tx.get(this.db.collection("categories").where("businessId","==",query.businessId));
        const categoryNames=new Map(categories.docs.flatMap(doc=>typeof doc.get("name")==="string"&&doc.get("name").trim()
          ?[[doc.id,(doc.get("name") as string).trim()] as [string,string]]:[]));
        return {contractVersion:2,...header,...productsView({...input,completed,categoryNames})};
      }
      // v1 (no view): two independent windows, creations and completions may fall in different periods.
      const metrics=aggregateDashboard({...input,created:await rows("createdAt"),completed:await rows("completedAt")});
      return {contractVersion:1,...header,...metrics};
    },{readOnly:true});
  }
}
