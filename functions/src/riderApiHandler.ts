import {getFirestore} from "firebase-admin/firestore";
import type {onRequest} from "firebase-functions/v2/https";
import {RuntimeEnvironment} from "./runtimeEnvironment";
import {parseRiderEvent,parseRiderOrdersQuery,parseRiderTracking} from "./integration/riderIntegrationPolicy";
import {RiderIntegrationService} from "./integration/riderIntegrationService";
import {RiderActivation} from "./integration/riderActivation";
import {assertRiderCaller,IdTokenVerifier} from "./integration/riderCaller";
import {OrderHttpError} from "./orders/orderRequest";
import {orderInRiderScope} from "./integration/riderActivation";
import {DeliveryChatService,RiderChatReadOutcome,RiderChatWriteOutcome} from "./orders/deliveryChatService";
import {parseRiderChatMessage,parseRiderChatQuery} from "./orders/deliveryChatPolicy";

type HttpReply={status:number;body:Record<string,unknown>};
const chatError=(status:number,code:string,retryable=status>=500):HttpReply=>({status,body:{error:{code,retryable}}});
/**
 * HU25: ÚNICO lugar donde los estados internos del chat del repartidor se traducen a HTTP (contrato R1.4 §6 +
 * CONSOLIDADO_ANGEL_HU25 §2). El servicio y la política no conocen códigos HTTP.
 */
const CHAT_COMMON:Record<"ORDER_NOT_FOUND"|"ASSIGNMENT_STALE",HttpReply>={
  ORDER_NOT_FOUND:chatError(404,"ORDER_NOT_FOUND"),ASSIGNMENT_STALE:chatError(409,"ASSIGNMENT_STALE")};
export function riderChatReadReply(outcome:RiderChatReadOutcome,afterSequence:number):HttpReply{
  const empty={contractVersion:1,chatId:null,closedReason:null,messages:[],nextAfterSequence:afterSequence,hasMore:false};
  switch(outcome.kind){
    case "ORDER_NOT_FOUND":case "ASSIGNMENT_STALE":return CHAT_COMMON[outcome.kind];
    case "UNAVAILABLE":return {status:200,body:{...empty,status:"UNAVAILABLE"}};
    case "NOT_STARTED":return {status:200,body:{...empty,status:"NOT_STARTED"}};
    case "CLOSED":return {status:200,body:{...empty,status:"CLOSED",chatId:outcome.chatId,closedReason:outcome.closedReason,
      nextAfterSequence:outcome.nextAfterSequence}};
    case "OPEN":return {status:200,body:{contractVersion:1,chatId:outcome.chatId,status:"OPEN",closedReason:null,...outcome.page}};
  }
}
export function riderChatWriteReply(outcome:RiderChatWriteOutcome):HttpReply{
  switch(outcome.kind){
    case "ORDER_NOT_FOUND":case "ASSIGNMENT_STALE":return CHAT_COMMON[outcome.kind];
    case "UNAVAILABLE":return chatError(503,"CHAT_UNAVAILABLE");
    case "NOT_STARTED":return chatError(409,"CHAT_NOT_STARTED",true);
    case "CLOSED":return chatError(409,"CHAT_CLOSED");
    case "IDEMPOTENCY_CONFLICT":return chatError(409,"IDEMPOTENCY_CONFLICT");
    case "LIMIT_REACHED":return chatError(429,"CHAT_LIMIT_REACHED");
    case "SENT":return {status:200,body:{contractVersion:1,replayed:outcome.replayed,message:outcome.message}};
  }
}

type Dependencies={runtime:()=>RuntimeEnvironment;app:(runtime:RuntimeEnvironment)=>any;
  /** E5.3: scope from CHASKI_RIDER_ACTIVATION; an invalid value throws and the API answers 503 (fail closed). */
  activation:()=>RiderActivation;
  /** HU25: delivery chat lifecycle switch (DISABLED by default). */
  deliveryChat?:()=>boolean;
  /** E6/G7-B: verifies the caller's Google ID token; only used when the resolved runtime is CLOUD. */
  callerVerifier:IdTokenVerifier};
type RiderHttpHandler=Parameters<typeof onRequest>[0];
export function createRiderApiHandler(dependencies:Dependencies):RiderHttpHandler{
  return async(request,response)=>{
    const error=(status:number,code:string)=>response.status(status).json({error:{code,retryable:status>=500}});
    response.set("Cache-Control","no-store");
    try{
      const runtime=dependencies.runtime();
      // G7-B: in CLOUD every request must prove it is Chaski Rider BEFORE any business code runs. LOCAL (emulator, no
      // Cloud Run IAM) is detected only from platform signals by resolveRuntimeEnvironment, never from client headers.
      if(runtime.mode==="CLOUD"){
        try{await assertRiderCaller(request.headers as Record<string,string|string[]|undefined>,dependencies.callerVerifier);}
        catch{return void error(403,"CALLER_NOT_ALLOWED");}
      }
      const service=new RiderIntegrationService(getFirestore(dependencies.app(runtime)),Date.now,dependencies.activation(),
        dependencies.deliveryChat?.()??false);
      const collection=/^\/integration\/v1\/orders\/?$/.test(request.path);
      const detail=/^\/integration\/v1\/orders\/([^/]+)\/?$/.exec(request.path);
      const chat=/^\/integration\/v1\/orders\/([^/]+)\/chat\/?$/.exec(request.path);
      const chatMessages=/^\/integration\/v1\/orders\/([^/]+)\/chat\/messages\/?$/.exec(request.path);
      const tracking=/^\/integration\/v1\/orders\/([^/]+)\/tracking\/?$/.exec(request.path);
      if(collection){
        if(request.method!=="GET")return void error(405,"METHOD_NOT_ALLOWED");
        const {limit,cursor}=parseRiderOrdersQuery(request.query as Record<string,unknown>);
        response.status(200).json(await service.available(limit,cursor));return;
      }
      if(detail){
        if(request.method!=="GET")return void error(405,"METHOD_NOT_ALLOWED");
        if(Object.keys(request.query).length)throw new OrderHttpError("INVALID_REQUEST",400);
        response.status(200).json(await service.detail(decodeURIComponent(detail[1])));return;
      }
      if(/^\/integration\/v1\/rider-events\/?$/.test(request.path)){
        if(request.method!=="POST")return void error(405,"METHOD_NOT_ALLOWED");
        if(Object.keys(request.query).length)throw new OrderHttpError("INVALID_REQUEST",400);
        response.status(200).json(await service.event(parseRiderEvent(request.body),request.body));return;
      }
      if(chat||chatMessages){
        // Orden: autenticación (arriba) → validación → asignación vigente → interruptores → estado (en el servicio).
        const isRead=!!chat,orderId=decodeURIComponent((chat??chatMessages)![1]);
        if(request.method!==(isRead?"GET":"POST"))return void error(405,"METHOD_NOT_ALLOWED");
        const activation=dependencies.activation(),inScope=(order:Record<string,any>)=>orderInRiderScope(activation,order);
        const chatService=new DeliveryChatService(getFirestore(dependencies.app(runtime)),dependencies.deliveryChat?.()??false);
        let reply:HttpReply;
        if(isRead){
          const query=parseRiderChatQuery(request.query as Record<string,unknown>);
          reply=riderChatReadReply(await chatService.riderList(orderId,query,inScope),query.afterSequence);
        }else{
          if(Object.keys(request.query).length)throw new OrderHttpError("INVALID_REQUEST",400);
          reply=riderChatWriteReply(await chatService.riderSend(orderId,parseRiderChatMessage(request.body),inScope));
        }
        response.status(reply.status).json(reply.body);return;
      }
      if(tracking){
        if(request.method!=="PUT")return void error(405,"METHOD_NOT_ALLOWED");
        if(Object.keys(request.query).length)throw new OrderHttpError("INVALID_REQUEST",400);
        response.status(200).json(await service.tracking(decodeURIComponent(tracking[1]),parseRiderTracking(request.body),request.body));return;
      }
      error(404,"NOT_FOUND");
    }catch(caught){
      if(caught instanceof OrderHttpError)error(caught.status,caught.code);
      else if(caught instanceof URIError)error(404,"NOT_FOUND");
      else{console.error("RIDER_API_FAILURE",caught instanceof Error?caught.message:"UNKNOWN");error(503,"RIDER_API_UNAVAILABLE");}
    }
  };
}
