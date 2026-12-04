import { DeviceRegistry } from "./notifications/deviceRegistry";
import { DashboardReader } from "./dashboard/dashboardReader";
import { parseDashboardQuery } from "./dashboard/dashboardPolicy";
import { StoreOrdersReader } from "./orders/storeOrdersReader";
import { OrderDecisionService } from "./orders/orderDecisionService";
import { parseOrderDecision } from "./orders/orderDecisionPolicy";
import { PreparationEstimateService } from "./orders/preparationEstimateService";
import { parsePreparationExtension } from "./orders/preparationEstimatePolicy";
import { OrderReadyService } from "./orders/orderReadyService";
import { PickupVerificationService } from "./orders/pickupVerificationService";
import { PickupIncidentService } from "./orders/pickupIncidentService";
import { CollectionReconciliationService } from "./orders/collectionReconciliationService";
import { parseReconciliationCommand } from "./orders/collectionReconciliationPolicy";
import { requireFoodAdmin } from "./orders/adminAccess";
import { BusinessSuspensionService, parseSuspensionCommand } from "./admin/businessSuspensionService";
import { StoreLifecycleService } from "./stores/storeLifecycleService";
import { parseAdminStatusCommand, parseCreateStoreCommand, parseOwnerStatusCommand } from "./stores/storeLifecyclePolicy";
import { parsePickupUnlockRequest, parsePickupVerificationRequest } from "./orders/pickupSecurityPolicy";
import { RiderActivation } from "./integration/riderActivation";
import { BuyerOrdersReader } from "./orders/buyerOrdersReader";
import { OrderCancellationService } from "./orders/orderCancellationService";
import { OrderRatingService } from "./orders/orderRatingService";
import { parseRatingRequest } from "./orders/orderRatingPolicy";
import { OrderIncidentService } from "./orders/orderIncidentService";
import { DeliveryChatService } from "./orders/deliveryChatService";
import { deliveryChatEnabled, parseChatMessage } from "./orders/deliveryChatPolicy";
import { parseAdminIncidentCommand, parseIncidentRequest } from "./orders/orderIncidentPolicy";
import { readEvidence, StorageEvidenceVerifier } from "./orders/storageEvidenceVerifier";
import { EVIDENCE_DISABLED_CONFIG, IncidentEvidenceConfig, parsePermitRequest } from "./orders/incidentUploadPolicy";
import { OrderService } from "./orders/orderService";
import { OrderHttpError, parseOrderSubmission } from "./orders/orderRequest";
import { intentId as validateIntentId } from "./orders/orderModels";
import { CommercialAccessService } from "./access/commercialAccessService";
import { CommercialAccessError, parseCommercialCommand } from "./access/commercialAccessPolicy";
import { verifyCommercialIdentity } from "./auth/verifyBuyerToken";
import { getAuth } from "firebase-admin/auth";
import { getFirestore } from "firebase-admin/firestore";
import type { onRequest } from "firebase-functions/v2/https";
type FoodHttpHandler = Parameters<typeof onRequest>[0];
import type { App } from "firebase-admin/app";
import { AuthenticationRequired, verifyBuyerToken } from "./auth/verifyBuyerToken";
import { InconsistentData } from "./eligibility/storeEligibilityPolicy";
import { checkStoreEligibility } from "./eligibility/storeEligibilityService";
import { createDeliveryQuote, QuoteError } from "./delivery/deliveryQuoteService";
import { parseDeliveryQuoteRequest } from "./delivery/deliveryQuoteRequest";
import { buyerContactFromProfile } from "./orders/buyerContact";
import { RouteReader } from "./delivery/routeReader";
import { RuntimeEnvironment, routeSourceForRuntime } from "./runtimeEnvironment";

export interface FoodApiDependencies {
  runtime(): RuntimeEnvironment;
  app(runtime: RuntimeEnvironment): App;
  routeFixture?: string;
  /** E5: Rider scope (CHASKI_RIDER_ACTIVATION). Absent = DISABLED; an invalid value fails closed. */
  riderActivation?: () => RiderActivation;
  /** HU25: explicit activation of the delivery chat (DISABLED by default). */
  deliveryChat?: () => boolean;
  /**
   * HU26/F3: incident photos (CHASKI_INCIDENT_EVIDENCE + CHASKI_INCIDENT_EVIDENCE_ALLOWLIST). DISABLED by default;
   * reports without photos always work. ALLOWLIST/ENABLED are enforced per uid and order inside OrderIncidentService.
   */
  incidentEvidence?: () => IncidentEvidenceConfig;
  routeReader(runtime: RuntimeEnvironment): { reader: RouteReader };
}
/** Same authoritative services in LOCAL and CLOUD; tests inject only platform boundaries. */
export function createFoodApiHandler(dependencies: FoodApiDependencies): FoodHttpHandler {
  return async (request, response) => {
    const started = performance.now();
    const isQuoteRequest = /^\/api\/v1\/delivery-quotes\/?$/.test(request.path);
    response.set("Cache-Control", "no-store");
    try {
      const runtime = dependencies.runtime();
      const orderPath = /^\/api\/v1\/orders\/?$/.test(request.path);
      if (/^\/api\/v1\/commercial\/dashboard\/?$/.test(request.path)) {
        if (request.method !== "GET") { response.status(405).set("Allow","GET").json({error:"METHOD_NOT_ALLOWED"}); return; }
        try {
          const query=parseDashboardQuery(request.query);
          const app=dependencies.app(runtime),auth=getAuth(app);
          const actor=await verifyCommercialIdentity(auth,request.get("authorization"));
          response.status(200).json(await new DashboardReader(getFirestore(app),auth).read(actor,query));
        } catch(error) {
          if(error instanceof AuthenticationRequired)response.status(401).json({error:"AUTHENTICATION_REQUIRED"});
          else if(error instanceof OrderHttpError)response.status(error.status).json({error:error.code});
          else if(error instanceof CommercialAccessError)response.status(error.status===403?403:error.status===400?400:503)
            .json({error:error.status===403?"ACCESS_DENIED":error.status===400?"INVALID_REQUEST":"AUTHORIZATION_UNAVAILABLE"});
          else response.status(503).json({error:"DASHBOARD_UNAVAILABLE"});
        }
        return;
      }
      const attemptPath = /^\/api\/v1\/order-attempts\/([^/]+)\/?$/.exec(request.path);
      const devicePath = /^\/api\/v1\/devices\/([^/]+)\/?$/.exec(request.path);
      if(devicePath) {
        if(!["PUT","DELETE"].includes(request.method)){response.status(405).set("Allow","PUT, DELETE").end();return;}
        try {
          const app=dependencies.app(runtime),auth=getAuth(app),db=getFirestore(app);
          // Any authenticated account may bind its own token. Dispatch rechecks buyer ownership or store scope.
          const uid=await verifyBuyerToken(auth,request.get("authorization"));
          const registry=new DeviceRegistry(db),id=decodeURIComponent(devicePath[1]);
          if(Object.keys(request.query).some(k=>request.method!=="DELETE"||k!=="bindingVersion"))throw new OrderHttpError("INVALID_REQUEST",400);
          if(request.method==="PUT") await registry.put(uid,id,request.body);
          else await registry.remove(uid,id,Number(request.query.bindingVersion));
          response.status(204).end();
        }catch(error){
          if(error instanceof AuthenticationRequired)response.status(401).json({error:"AUTHENTICATION_REQUIRED"});
          else if(error instanceof OrderHttpError)response.status(error.status).json({error:error.code});
          else if(error instanceof CommercialAccessError){
            const denied=["FORBIDDEN","EMAIL_VERIFICATION_REQUIRED","AUTHORIZATION_CONFLICT"].includes(error.code);
            response.status(denied?403:503).json({error:denied?"DEVICE_NOT_ELIGIBLE":"DEVICE_REGISTRY_UNAVAILABLE"});
          }
          else if(error instanceof URIError)response.status(400).json({error:"INVALID_REQUEST"});
          else response.status(503).json({error:"DEVICE_REGISTRY_UNAVAILABLE"});
        }
        return;
      }
      const extensionPath = /^\/api\/v1\/stores\/([^/]+)\/orders\/([^/]+)\/preparation-extensions\/?$/.exec(request.path);
      const readyPath = /^\/api\/v1\/stores\/([^/]+)\/orders\/([^/]+)\/ready-for-pickup\/?$/.exec(request.path);
      const pickupVerificationPath = /^\/api\/v1\/stores\/([^/]+)\/orders\/([^/]+)\/pickup-verifications\/?$/.exec(request.path);
      const pickupIncidentsPath = /^\/api\/v1\/admin\/pickup-incidents\/?$/.test(request.path);
      const pickupUnlockPath = /^\/api\/v1\/admin\/pickup-incidents\/([^/]+)\/unlock\/?$/.exec(request.path);
      if (pickupVerificationPath || pickupIncidentsPath || pickupUnlockPath) {
        const expected = pickupIncidentsPath ? "GET" : "POST";
        if (request.method !== expected) { response.status(405).set("Allow", expected).json({ error: "METHOD_NOT_ALLOWED" }); return; }
        try {
          if (Object.keys(request.query).length) throw new OrderHttpError("INVALID_REQUEST", 400);
          const app = dependencies.app(runtime), auth = getAuth(app), db = getFirestore(app);
          const actor = await verifyCommercialIdentity(auth, request.get("authorization"));
          if (pickupVerificationPath) {
            const result = await new PickupVerificationService(db, auth).verify(actor, decodeURIComponent(pickupVerificationPath[1]),
              decodeURIComponent(pickupVerificationPath[2]), parsePickupVerificationRequest(request.body));
            response.status(result.httpStatus).json(result.httpStatus === 200 ? result.body :
              { error: result.body.outcome, attemptsRemaining: result.body.attemptsRemaining });
          } else if (pickupUnlockPath) {
            response.status(200).json(await new PickupIncidentService(db).unlock(actor, decodeURIComponent(pickupUnlockPath[1]),
              parsePickupUnlockRequest(request.body)));
          } else response.status(200).json(await new PickupIncidentService(db).list(actor));
        } catch (error) {
          if (error instanceof AuthenticationRequired) response.status(401).json({ error: "AUTHENTICATION_REQUIRED" });
          else if (error instanceof OrderHttpError) response.status(error.status).json({ error: error.code });
          else if (error instanceof CommercialAccessError) response.status(error.status === 403 ? 403 : 503)
            .json({ error: error.status === 403 ? "ACCESS_DENIED" : "AUTHORIZATION_UNAVAILABLE" });
          else if (error instanceof URIError) response.status(404).json({ error: "ORDER_NOT_FOUND" });
          else response.status(503).json({ error: "PICKUP_SECURITY_UNAVAILABLE" });
        }
        return;
      }
      // F8: store creation and status changes, serialized with the business suspension (see StoreLifecycleService).
      const createStorePath = /^\/api\/v1\/stores\/?$/.test(request.path);
      const ownerStatusPath = /^\/api\/v1\/stores\/([^/]+)\/status\/?$/.exec(request.path);
      const adminStatusPath = /^\/api\/v1\/admin\/stores\/([^/]+)\/status\/?$/.exec(request.path);
      if (createStorePath || ownerStatusPath || adminStatusPath) {
        if (request.method !== "POST") { response.status(405).set("Allow", "POST").json({ error: "METHOD_NOT_ALLOWED" }); return; }
        try {
          if (Object.keys(request.query).length) throw new OrderHttpError("INVALID_REQUEST", 400);
          const app = dependencies.app(runtime), auth = getAuth(app);
          const actor = await verifyCommercialIdentity(auth, request.get("authorization"));
          const service = new StoreLifecycleService(getFirestore(app), auth);
          if (adminStatusPath) {
            requireFoodAdmin(actor); // authorization before parsing
            response.status(200).json(await service.setAdminStatus(actor, parseAdminStatusCommand(decodeURIComponent(adminStatusPath[1]), request.body)));
          } else if (ownerStatusPath) {
            response.status(200).json(await service.setOwnerStatus(actor, parseOwnerStatusCommand(decodeURIComponent(ownerStatusPath[1]), request.body)));
          } else response.status(200).json(await service.create(actor, parseCreateStoreCommand(request.body)));
        } catch (error) {
          if (error instanceof AuthenticationRequired) response.status(401).json({ error: "AUTHENTICATION_REQUIRED" });
          else if (error instanceof OrderHttpError) response.status(error.status).json({ error: error.code });
          else if (error instanceof CommercialAccessError) response.status(error.status).json({ error: error.code });
          else if (error instanceof URIError) response.status(404).json({ error: "STORE_NOT_FOUND" });
          else response.status(503).json({ error: "STORE_LIFECYCLE_UNAVAILABLE" });
        }
        return;
      }
      // D-C9 (HU07): administrative suspension with store cascade, atomic and idempotent (operationId).
      if (/^\/api\/v1\/admin\/business-suspensions\/?$/.test(request.path)) {
        if (request.method !== "POST") { response.status(405).set("Allow", "POST").json({ error: "METHOD_NOT_ALLOWED" }); return; }
        try {
          if (Object.keys(request.query).length) throw new OrderHttpError("INVALID_REQUEST", 400);
          const app = dependencies.app(runtime), auth = getAuth(app);
          const actor = await verifyCommercialIdentity(auth, request.get("authorization"));
          requireFoodAdmin(actor); // authorization before parsing
          response.status(200).json(await new BusinessSuspensionService(getFirestore(app)).suspend(actor, parseSuspensionCommand(request.body)));
        } catch (error) {
          if (error instanceof AuthenticationRequired) response.status(401).json({ error: "AUTHENTICATION_REQUIRED" });
          else if (error instanceof OrderHttpError) response.status(error.status).json({ error: error.code });
          else if (error instanceof CommercialAccessError) response.status(error.status).json({ error: error.code });
          else response.status(503).json({ error: "SUSPENSION_UNAVAILABLE" });
        }
        return;
      }
      // E5.4a: admin-only collection reconciliation (narrow exception, same claim checks as pickup incidents).
      const reviewsPath = /^\/api\/v1\/admin\/collection-reviews\/?$/.test(request.path);
      const resolvePath = /^\/api\/v1\/admin\/collection-reviews\/([^/]+)\/resolve\/?$/.exec(request.path);
      if (reviewsPath || resolvePath) {
        const expected = reviewsPath ? "GET" : "POST";
        if (request.method !== expected) { response.status(405).set("Allow", expected).json({ error: "METHOD_NOT_ALLOWED" }); return; }
        try {
          if (Object.keys(request.query).length) throw new OrderHttpError("INVALID_REQUEST", 400);
          const app = dependencies.app(runtime), auth = getAuth(app), db = getFirestore(app);
          const actor = await verifyCommercialIdentity(auth, request.get("authorization"));
          const service = new CollectionReconciliationService(db);
          if (resolvePath) {
            // Authorization before parsing: a non-admin learns nothing about the expected body.
            requireFoodAdmin(actor);
            response.status(200).json(await service.apply(actor, decodeURIComponent(resolvePath[1]), parseReconciliationCommand(request.body)));
          } else response.status(200).json(await service.list(actor));
        } catch (error) {
          if (error instanceof AuthenticationRequired) response.status(401).json({ error: "AUTHENTICATION_REQUIRED" });
          else if (error instanceof OrderHttpError) response.status(error.status).json({ error: error.code });
          else if (error instanceof CommercialAccessError) response.status(error.status === 403 ? 403 : 503)
            .json({ error: error.status === 403 ? "ACCESS_DENIED" : "AUTHORIZATION_UNAVAILABLE" });
          else if (error instanceof URIError) response.status(404).json({ error: "ORDER_NOT_FOUND" });
          else response.status(503).json({ error: "COLLECTION_RECONCILIATION_UNAVAILABLE" });
        }
        return;
      }
      // HU26 (option B): upload permits (same order policy as the report) and admin-only evidence bytes.
      const buyerPermitPath = /^\/api\/v1\/me\/orders\/([^/]+)\/incident-uploads\/?$/.exec(request.path);
      const storePermitPath = /^\/api\/v1\/stores\/([^/]+)\/orders\/([^/]+)\/incident-uploads\/?$/.exec(request.path);
      const adminEvidencePath = /^\/api\/v1\/admin\/order-incidents\/([^/]+)\/([^/]+)\/evidence\/([^/]+)\/?$/.exec(request.path);
      // One photo per request, raw image/jpeg body (no base64, no JSON, no client metadata); the server writes it privately.
      const buyerUploadPath = /^\/api\/v1\/me\/orders\/([^/]+)\/incident-uploads\/([^/]+)\/slots\/([^/]+)\/?$/.exec(request.path);
      const storeUploadPath = /^\/api\/v1\/stores\/([^/]+)\/orders\/([^/]+)\/incident-uploads\/([^/]+)\/slots\/([^/]+)\/?$/.exec(request.path);
      if (buyerPermitPath || storePermitPath || adminEvidencePath || buyerUploadPath || storeUploadPath) {
        const expected = adminEvidencePath ? "GET" : buyerUploadPath || storeUploadPath ? "PUT" : "POST";
        if (request.method !== expected) { response.status(405).set("Allow", expected).json({ error: "METHOD_NOT_ALLOWED" }); return; }
        try {
          if (Object.keys(request.query).length) throw new OrderHttpError("INVALID_REQUEST", 400);
          // Effective switch: permits and uploads are refused while photos are disabled (admin viewing stays available).
          // Fully DISABLED answers before any token or Firestore work; ALLOWLIST is checked per uid/order in the service.
          const evidenceConfig = dependencies.incidentEvidence?.() ?? EVIDENCE_DISABLED_CONFIG;
          if (!adminEvidencePath && evidenceConfig.mode === "DISABLED") throw new OrderHttpError("EVIDENCE_DISABLED", 403);
          const app = dependencies.app(runtime), auth = getAuth(app);
          const storage = new StorageEvidenceVerifier(app);
          const service = new OrderIncidentService(getFirestore(app), auth, storage, Date.now, storage, evidenceConfig);
          // Functions keeps the exact received bytes in rawBody; express.raw also leaves a Buffer in body for image/jpeg.
          const rawBody = () => (request as { rawBody?: unknown }).rawBody ?? request.body;
          if (buyerUploadPath) {
            const uid = await verifyBuyerToken(auth, request.get("authorization"));
            response.status(200).set("Cache-Control", "no-store").json(await service.uploadEvidence({ role: "BUYER", uid }, null,
              decodeURIComponent(buyerUploadPath[1]), decodeURIComponent(buyerUploadPath[2]), decodeURIComponent(buyerUploadPath[3]),
              request.get("content-type"), rawBody()));
          } else if (storeUploadPath) {
            const actor = await verifyCommercialIdentity(auth, request.get("authorization"));
            response.status(200).set("Cache-Control", "no-store").json(await service.uploadEvidence(
              { role: "STORE", uid: actor.uid, storeId: decodeURIComponent(storeUploadPath[1]) }, actor,
              decodeURIComponent(storeUploadPath[2]), decodeURIComponent(storeUploadPath[3]), decodeURIComponent(storeUploadPath[4]),
              request.get("content-type"), rawBody()));
          } else if (buyerPermitPath) {
            const uid = await verifyBuyerToken(auth, request.get("authorization"));
            response.status(200).json(await service.createPermit({ role: "BUYER", uid }, null,
              decodeURIComponent(buyerPermitPath[1]), parsePermitRequest(request.body).permitId));
          } else {
            const actor = await verifyCommercialIdentity(auth, request.get("authorization"));
            if (storePermitPath) {
              response.status(200).json(await service.createPermit({ role: "STORE", uid: actor.uid, storeId: decodeURIComponent(storePermitPath[1]) },
                actor, decodeURIComponent(storePermitPath[2]), parsePermitRequest(request.body).permitId));
            } else {
              const bytes = await service.adminEvidence(actor, decodeURIComponent(adminEvidencePath![1]), decodeURIComponent(adminEvidencePath![2]),
                decodeURIComponent(adminEvidencePath![3]), (path, generation) => readEvidence(app, path, generation));
              response.status(200).set("Content-Type", "image/jpeg").set("Cache-Control", "private, no-store").send(bytes);
            }
          }
        } catch (error) {
          if (error instanceof AuthenticationRequired) response.status(401).json({ error: "AUTHENTICATION_REQUIRED" });
          else if (error instanceof OrderHttpError) response.status(error.status).json({ error: error.code });
          else if (error instanceof CommercialAccessError) {
            const denied = ["FORBIDDEN", "EMAIL_VERIFICATION_REQUIRED", "AUTHORIZATION_CONFLICT"].includes(error.code);
            response.status(denied ? 403 : 503).json({ error: denied ? "ACCESS_DENIED" : "AUTHORIZATION_UNAVAILABLE" });
          } else if (error instanceof URIError) response.status(404).json({ error: "ORDER_NOT_FOUND" });
          else response.status(503).json({ error: "INCIDENTS_UNAVAILABLE" });
        }
        return;
      }
      // HU26: general incidents of an order (buyer, authorized responsable, admin queue). Specialised flows stay apart.
      const buyerIncidentsPath = /^\/api\/v1\/me\/orders\/([^/]+)\/incidents\/?$/.exec(request.path);
      const storeIncidentsPath = /^\/api\/v1\/stores\/([^/]+)\/orders\/([^/]+)\/incidents\/?$/.exec(request.path);
      const adminIncidentsPath = /^\/api\/v1\/admin\/order-incidents\/?$/.test(request.path);
      const adminTransitionPath = /^\/api\/v1\/admin\/order-incidents\/([^/]+)\/([^/]+)\/transition\/?$/.exec(request.path);
      if (buyerIncidentsPath || storeIncidentsPath || adminIncidentsPath || adminTransitionPath) {
        const allowed = adminIncidentsPath ? ["GET"] : adminTransitionPath ? ["POST"] : ["GET", "POST"];
        if (!allowed.includes(request.method)) { response.status(405).set("Allow", allowed.join(", ")).json({ error: "METHOD_NOT_ALLOWED" }); return; }
        try {
          const app = dependencies.app(runtime), auth = getAuth(app);
          const evidenceConfig = dependencies.incidentEvidence?.() ?? EVIDENCE_DISABLED_CONFIG;
          const service = new OrderIncidentService(getFirestore(app), auth, new StorageEvidenceVerifier(app), Date.now, null, evidenceConfig);
          // HU26/F3: the list carries the EFFECTIVE evidenceEnabled for this uid and order (computed by the service); a
          // report WITH photos is refused here when fully disabled and per uid/order in the service otherwise.
          const incidentRequest = (body: unknown) => {
            const parsed = parseIncidentRequest(body);
            if (evidenceConfig.mode === "DISABLED" && (parsed.evidenceSlots.length || parsed.evidencePermitId))
              throw new OrderHttpError("EVIDENCE_DISABLED", 403);
            return parsed;
          };
          if (buyerIncidentsPath) {
            if (Object.keys(request.query).length) throw new OrderHttpError("INVALID_REQUEST", 400);
            const uid = await verifyBuyerToken(auth, request.get("authorization"));
            const reporter = { role: "BUYER" as const, uid }, orderId = decodeURIComponent(buyerIncidentsPath[1]);
            response.status(200).json(request.method === "GET" ? await service.list(reporter, null, orderId)
              : await service.report(reporter, null, orderId, incidentRequest(request.body)));
          } else {
            const actor = await verifyCommercialIdentity(auth, request.get("authorization"));
            if (storeIncidentsPath) {
              if (Object.keys(request.query).length) throw new OrderHttpError("INVALID_REQUEST", 400);
              const reporter = { role: "STORE" as const, uid: actor.uid, storeId: decodeURIComponent(storeIncidentsPath[1]) };
              const orderId = decodeURIComponent(storeIncidentsPath[2]);
              response.status(200).json(request.method === "GET" ? await service.list(reporter, actor, orderId)
                : await service.report(reporter, actor, orderId, incidentRequest(request.body)));
            } else if (adminIncidentsPath) {
              const keys = Object.keys(request.query);
              if (keys.some(k => k !== "status")) throw new OrderHttpError("INVALID_REQUEST", 400);
              response.status(200).json(await service.adminList(actor, request.query.status));
            } else {
              requireFoodAdmin(actor); // before parsing: a non-admin learns nothing about the body
              response.status(200).json(await service.adminTransition(actor, decodeURIComponent(adminTransitionPath![1]),
                decodeURIComponent(adminTransitionPath![2]), parseAdminIncidentCommand(request.body)));
            }
          }
        } catch (error) {
          if (error instanceof AuthenticationRequired) response.status(401).json({ error: "AUTHENTICATION_REQUIRED" });
          else if (error instanceof OrderHttpError) response.status(error.status).json({ error: error.code });
          else if (error instanceof CommercialAccessError) {
            const denied = ["FORBIDDEN", "EMAIL_VERIFICATION_REQUIRED", "AUTHORIZATION_CONFLICT"].includes(error.code);
            response.status(denied ? 403 : 503).json({ error: denied ? "ACCESS_DENIED" : "AUTHORIZATION_UNAVAILABLE" });
          } else if (error instanceof URIError) response.status(404).json({ error: "ORDER_NOT_FOUND" });
          else response.status(503).json({ error: "INCIDENTS_UNAVAILABLE" });
        }
        return;
      }
      if (readyPath) {
        if (request.method !== "POST") { response.status(405).set("Allow", "POST").json({ error: "METHOD_NOT_ALLOWED" }); return; }
        try {
          if (Object.keys(request.query).length || request.body && Object.keys(request.body).length)
            throw new OrderHttpError("INVALID_REQUEST", 400);
          const app = dependencies.app(runtime), auth = getAuth(app);
          const actor = await verifyCommercialIdentity(auth, request.get("authorization"));
          response.status(200).json(await new OrderReadyService(getFirestore(app), auth).markReady(actor,
            decodeURIComponent(readyPath[1]), decodeURIComponent(readyPath[2])));
        } catch (error) {
          if (error instanceof AuthenticationRequired) response.status(401).json({ error: "AUTHENTICATION_REQUIRED" });
          else if (error instanceof OrderHttpError) response.status(error.status).json({ error: error.code });
          else if (error instanceof CommercialAccessError) response.status(error.status === 403 ? 403 : 503)
            .json({ error: error.status === 403 ? "ACCESS_DENIED" : "AUTHORIZATION_UNAVAILABLE" });
          else if (error instanceof URIError) response.status(404).json({ error: "ORDER_NOT_FOUND" });
          else response.status(503).json({ error: "READY_UPDATE_UNAVAILABLE" });
        }
        return;
      }
      if (extensionPath) {
        if (request.method !== "POST") { response.status(405).set("Allow", "POST").json({ error: "METHOD_NOT_ALLOWED" }); return; }
        try {
          if (Object.keys(request.query).length) throw new OrderHttpError("INVALID_REQUEST", 400);
          const app = dependencies.app(runtime), auth = getAuth(app);
          const actor = await verifyCommercialIdentity(auth, request.get("authorization"));
          const input = parsePreparationExtension(request.body);
          response.status(200).json(await new PreparationEstimateService(getFirestore(app), auth).extend(actor,
            decodeURIComponent(extensionPath[1]), decodeURIComponent(extensionPath[2]), input));
        } catch (error) {
          if (error instanceof AuthenticationRequired) response.status(401).json({ error: "AUTHENTICATION_REQUIRED" });
          else if (error instanceof OrderHttpError) response.status(error.status).json({ error: error.code });
          else if (error instanceof CommercialAccessError) response.status(error.status === 403 ? 403 : 503)
            .json({ error: error.status === 403 ? "ACCESS_DENIED" : "AUTHORIZATION_UNAVAILABLE" });
          else if (error instanceof URIError) response.status(404).json({ error: "ORDER_NOT_FOUND" });
          else response.status(503).json({ error: "PREPARATION_EXTENSION_UNAVAILABLE" });
        }
        return;
      }
      const decisionPath = /^\/api\/v1\/stores\/([^/]+)\/orders\/([^/]+)\/decision\/?$/.exec(request.path);
      if (decisionPath) {
        if (request.method !== "POST") { response.status(405).set("Allow", "POST").json({ error: "METHOD_NOT_ALLOWED" }); return; }
        try {
          if (Object.keys(request.query).length) throw new OrderHttpError("INVALID_REQUEST", 400);
          const app = dependencies.app(runtime), auth = getAuth(app);
          const actor = await verifyCommercialIdentity(auth, request.get("authorization"));
          const result = await new OrderDecisionService(getFirestore(app), auth).respond(actor,
            decodeURIComponent(decisionPath[1]), decodeURIComponent(decisionPath[2]), parseOrderDecision(request.body));
          response.status(200).json(result);
        } catch (error) {
          if (error instanceof AuthenticationRequired) response.status(401).json({ error: "AUTHENTICATION_REQUIRED" });
          else if (error instanceof OrderHttpError) response.status(error.status).json({ error: error.code });
          else if (error instanceof CommercialAccessError) {
            const denied = ["FORBIDDEN", "EMAIL_VERIFICATION_REQUIRED", "AUTHORIZATION_CONFLICT"].includes(error.code);
            response.status(denied ? 403 : 503).json({ error: denied ? "ACCESS_DENIED" : "AUTHORIZATION_UNAVAILABLE" });
          } else if (error instanceof URIError) response.status(404).json({ error: "ORDER_NOT_FOUND" });
          else response.status(503).json({ error: "ORDER_DECISION_UNAVAILABLE" });
        }
        return;
      }
      const inboxPath = /^\/api\/v1\/stores\/([^/]+)\/orders\/?$/.exec(request.path);
      if (inboxPath) {
        if (request.method !== "GET") { response.status(405).set("Allow","GET").json({error:"METHOD_NOT_ALLOWED"}); return; }
        try {
          const app=dependencies.app(runtime),auth=getAuth(app);
          const actor=await verifyCommercialIdentity(auth,request.get("authorization"));
          const storeId=decodeURIComponent(inboxPath[1]);
          response.status(200).json(await new StoreOrdersReader(getFirestore(app),auth).page(actor,storeId,request.query));
        } catch(error) {
          if(error instanceof AuthenticationRequired) response.status(401).json({error:"AUTHENTICATION_REQUIRED"});
          else if(error instanceof OrderHttpError) response.status(error.status).json({error:error.code});
          else if(error instanceof CommercialAccessError) {
            const denied=["FORBIDDEN","EMAIL_VERIFICATION_REQUIRED","AUTHORIZATION_CONFLICT"].includes(error.code);
            response.status(denied?403:503).json({error:denied?"ACCESS_DENIED":"AUTHORIZATION_UNAVAILABLE"});
          } else if(error instanceof URIError) response.status(400).json({error:"INVALID_REQUEST"});
          else response.status(503).json({error:"INBOX_UNAVAILABLE"});
        }
        return;
      }
      // HU17: own purchases of the authenticated UID, whatever its commercial experience; never a purchase permission.
      const myOrdersPath = /^\/api\/v1\/me\/orders\/?$/.test(request.path);
      const trackingPath = /^\/api\/v1\/me\/orders\/([^/]+)\/tracking\/?$/.exec(request.path);
      const myOrderPath = /^\/api\/v1\/me\/orders\/([^/]+)\/?$/.exec(request.path);
      const cancelPath = /^\/api\/v1\/me\/orders\/([^/]+)\/cancel\/?$/.exec(request.path);
      // HU25: buyer side of the delivery conversation; messages are read with a rules-restricted Firestore listener.
      const chatPath = /^\/api\/v1\/me\/orders\/([^/]+)\/chat\/?$/.exec(request.path);
      const chatMessagesPath = /^\/api\/v1\/me\/orders\/([^/]+)\/chat\/messages\/?$/.exec(request.path);
      if (chatPath || chatMessagesPath) {
        const expected = chatPath ? "GET" : "POST";
        if (request.method !== expected) { response.status(405).set("Allow", expected).json({error:"METHOD_NOT_ALLOWED"}); return; }
        try {
          if (Object.keys(request.query).length) throw new OrderHttpError("INVALID_REQUEST", 400);
          const app = dependencies.app(runtime), uid = await verifyBuyerToken(getAuth(app), request.get("authorization"));
          const service = new DeliveryChatService(getFirestore(app), dependencies.deliveryChat?.() ?? false);
          response.status(200).json(chatPath ? await service.current(uid, decodeURIComponent(chatPath[1]))
            : await service.send(uid, decodeURIComponent(chatMessagesPath![1]), parseChatMessage(request.body)));
        } catch (error) {
          if (error instanceof AuthenticationRequired) response.status(401).json({error:"AUTHENTICATION_REQUIRED"});
          else if (error instanceof OrderHttpError) response.status(error.status).json({error:error.code});
          else if (error instanceof URIError) response.status(404).json({error:"ORDER_NOT_FOUND"});
          else response.status(503).json({error:"CHAT_UNAVAILABLE"});
        }
        return;
      }
      // HU27: own rating of a COMPLETED order and public store aggregates (never individual ratings or comments).
      const ratingPath = /^\/api\/v1\/me\/orders\/([^/]+)\/rating\/?$/.exec(request.path);
      const storeRatingsPath = /^\/api\/v1\/store-ratings\/?$/.test(request.path);
      if (ratingPath || storeRatingsPath) {
        const allowed = ratingPath ? ["GET", "POST"] : ["GET"];
        if (!allowed.includes(request.method)) { response.status(405).set("Allow", allowed.join(", ")).json({error:"METHOD_NOT_ALLOWED"}); return; }
        try {
          const app = dependencies.app(runtime), uid = await verifyBuyerToken(getAuth(app), request.get("authorization"));
          const service = new OrderRatingService(getFirestore(app));
          if (storeRatingsPath) {
            const raw = request.query.storeIds;
            if (typeof raw !== "string" || Object.keys(request.query).length !== 1) throw new OrderHttpError("INVALID_REQUEST", 400);
            response.status(200).json(await service.storeRatings(raw.split(",")));
          } else if (request.method === "GET") {
            if (Object.keys(request.query).length) throw new OrderHttpError("INVALID_REQUEST", 400);
            response.status(200).json(await service.get(uid, decodeURIComponent(ratingPath![1])));
          } else {
            if (Object.keys(request.query).length) throw new OrderHttpError("INVALID_REQUEST", 400);
            response.status(200).json(await service.submit(uid, decodeURIComponent(ratingPath![1]), parseRatingRequest(request.body)));
          }
        } catch (error) {
          if (error instanceof AuthenticationRequired) response.status(401).json({error:"AUTHENTICATION_REQUIRED"});
          else if (error instanceof OrderHttpError) response.status(error.status).json({error:error.code});
          else if (error instanceof URIError) response.status(404).json({error:"ORDER_NOT_FOUND"});
          else response.status(503).json({error:"RATING_UNAVAILABLE"});
        }
        return;
      }
      if (cancelPath) {
        if (request.method !== "POST") { response.status(405).set("Allow","POST").json({error:"METHOD_NOT_ALLOWED"}); return; }
        try {
          if (Object.keys(request.query).length || request.body && Object.keys(request.body).length)
            throw new OrderHttpError("INVALID_REQUEST", 400);
          const app = dependencies.app(runtime), uid = await verifyBuyerToken(getAuth(app), request.get("authorization"));
          response.status(200).json(await new OrderCancellationService(getFirestore(app))
            .buyerCancel(uid, decodeURIComponent(cancelPath[1])));
        } catch (error) {
          if (error instanceof AuthenticationRequired) response.status(401).json({error:"AUTHENTICATION_REQUIRED"});
          else if (error instanceof OrderHttpError) response.status(error.status).json({error:error.code});
          else if (error instanceof URIError) response.status(404).json({error:"ORDER_NOT_FOUND"});
          else response.status(503).json({error:"CANCELLATION_UNAVAILABLE"});
        }
        return;
      }
      if (myOrdersPath || myOrderPath || trackingPath) {
        if (request.method !== "GET") { response.status(405).set("Allow","GET").json({error:"METHOD_NOT_ALLOWED"}); return; }
        try {
          const app=dependencies.app(runtime);
          const uid=await verifyBuyerToken(getAuth(app),request.get("authorization"));
          const reader=new BuyerOrdersReader(getFirestore(app));
          if((myOrderPath || trackingPath) && Object.keys(request.query).length>0) throw new OrderHttpError("INVALID_REQUEST",400);
          response.status(200).json(trackingPath ? await reader.tracking(uid,decodeURIComponent(trackingPath[1])) :
            myOrderPath ? await reader.detail(uid,decodeURIComponent(myOrderPath[1])) : await reader.page(uid,request.query));
        } catch(error) {
          if(error instanceof AuthenticationRequired) response.status(401).json({error:"AUTHENTICATION_REQUIRED"});
          else if(error instanceof OrderHttpError) response.status(error.status).json({error:error.code});
          else if(error instanceof URIError) response.status(404).json({error:"ORDER_NOT_FOUND"});
          else response.status(503).json({error:"ORDERS_UNAVAILABLE"});
        }
        return;
      }
      if (orderPath || attemptPath) {
        const method = orderPath ? "POST" : "GET";
        if (request.method !== method) { response.status(405).set("Allow",method).json({error:{code:"METHOD_NOT_ALLOWED",retryable:false}}); return; }
        try {
          const app=dependencies.app(runtime),auth=getAuth(app);
          const uid=await verifyBuyerToken(auth,request.get("authorization"));
          const service=new OrderService(getFirestore(app),auth);
          let result;
          if(orderPath) result=await service.confirm(parseOrderSubmission(request.body,uid));
          else {
            let id:string;
            try { id=validateIntentId(decodeURIComponent(attemptPath![1])); }
            catch { throw new OrderHttpError("INVALID_REQUEST",400); }
            result=await service.recover(uid,id);
          }
          response.status(result.status).json(result.body);
        } catch(error) {
          if(error instanceof AuthenticationRequired) response.status(401).json({contractVersion:1,error:{code:"AUTHENTICATION_REQUIRED",retryable:false}});
          else if(error instanceof OrderHttpError) response.status(error.status).json({contractVersion:1,error:{code:error.code,retryable:error.retryable},
            ...(error.retryable?{outcome:"UNKNOWN",reason:"SERVER_UNAVAILABLE"}:{})});
          else response.status(503).json({contractVersion:1,outcome:"UNKNOWN",reason:"SERVER_UNAVAILABLE",error:{code:"TEMPORARILY_UNAVAILABLE",retryable:true}});
        }
        return;
      }
      // F6 (DEC-HU34-11): verified-admin queue and detail of owner+manager conflicts (resolution: access/operations).
      const accessConflictsPath = /^\/api\/v1\/admin\/access\/conflicts\/?$/.test(request.path);
      const accessConflictPath = /^\/api\/v1\/admin\/access\/conflicts\/([^/]+)\/?$/.exec(request.path);
      if (accessConflictsPath || accessConflictPath) {
        if (request.method !== "GET") { response.status(405).set("Allow", "GET").json({ error: "METHOD_NOT_ALLOWED" }); return; }
        const app = dependencies.app(runtime);
        const actor = await verifyCommercialIdentity(getAuth(app), request.get("authorization"));
        const service = new CommercialAccessService(getFirestore(app), getAuth(app));
        response.status(200).json(accessConflictPath
          ? await service.conflictDetail(actor, decodeURIComponent(accessConflictPath[1]))
          : await service.listConflicts(actor, request.query?.cursor, request.query?.limit));
        return;
      }
      if (request.path.startsWith("/api/v1/access/")) {
        const app = dependencies.app(runtime);
        const actor = await verifyCommercialIdentity(getAuth(app), request.get("authorization"));
        const service = new CommercialAccessService(getFirestore(app), getAuth(app));
        if (request.path === "/api/v1/access/operations" && request.method === "POST") {
          response.status(200).json(await service.execute(actor, parseCommercialCommand(request.body))); return;
        }
        if (request.path === "/api/v1/access/assignment-revision" && request.method === "POST") {
          const body = request.body;
          if (!body || typeof body !== "object" || Array.isArray(body) || !["businessId", "businessId,email"].includes(Object.keys(body).sort().join(","))) throw new CommercialAccessError("INVALID_REQUEST", 400);
          response.status(200).json(await service.assignmentRevision(actor, body.businessId, body.email)); return;
        }
        if (request.path === "/api/v1/access/revision" && request.method === "GET") {
          response.status(200).json(await service.ownRevision(actor)); return;
        }
        if (request.path === "/api/v1/access/facts" && request.method === "GET") {
          response.status(200).json(await service.facts(actor)); return;
        }
        response.status(404).json({ error: "NOT_FOUND" }); return;
      }
      if (isQuoteRequest) {
        if (request.method !== "POST") { response.status(405).set("Allow", "POST").json({ error: "METHOD_NOT_ALLOWED" }); return; }
        const { storeId, addressId, quoteId } = parseDeliveryQuoteRequest(request.body);
        const app = dependencies.app(runtime);
        const uid = await verifyBuyerToken(getAuth(app), request.get("authorization"));
        const controller = new AbortController();
        response.once("close", () => { if (!response.writableEnded) controller.abort(); });
        const source = routeSourceForRuntime(runtime, dependencies.routeFixture);
        const reader: RouteReader = { async distanceMeters(origin, destination, signal) {
          return dependencies.routeReader(runtime).reader.distanceMeters(origin, destination, signal);
        } };
        const { quote, firestoreReads, routeMs, reused } = await createDeliveryQuote(getFirestore(app), reader,
          uid, storeId, addressId, undefined, controller.signal, quoteId);
        response.set("Server-Timing", `quote;dur=${(performance.now() - started).toFixed(2)}, route;dur=${routeMs.toFixed(2)}`);
        response.set("X-Quote-Firestore-Reads", String(firestoreReads));
        response.set("X-Route-Source", source);
        response.set("X-Quote-Reused", String(reused));
        // HU03: contacto del perfil normalizado para que la revisión congele lo mismo que createOrder comparará.
        const profile = (await getFirestore(app).doc(`users/${uid}`).get()).data();
        response.status(200).json({ ...quote, buyer: buyerContactFromProfile(profile) });
        return;
      }
      const match = /^\/api\/v1\/stores\/([^/]+)\/purchase-eligibility\/?$/.exec(request.path);
      if (!match) { response.status(404).json({ error: "NOT_FOUND" }); return; }
      if (request.method !== "GET") { response.status(405).set("Allow", "GET").json({ error: "METHOD_NOT_ALLOWED" }); return; }
      const storeId = decodeURIComponent(match[1]);
      if (!/^[A-Za-z0-9_-]{1,128}$/.test(storeId)) { response.status(400).json({ error: "INVALID_STORE_ID" }); return; }
      const app = dependencies.app(runtime);
      await verifyBuyerToken(getAuth(app), request.get("authorization"));
      const { result, reads } = await checkStoreEligibility(getFirestore(app), storeId);
      // Métricas de laboratorio; no incluyen documentos ni datos administrativos.
      response.set("Server-Timing", `eligibility;dur=${(performance.now() - started).toFixed(2)}`);
      response.set("X-Eligibility-Reads", String(reads));
      response.status(200).json({ ...result, checkedAt: new Date().toISOString() });
    } catch (error) {
      if (error instanceof AuthenticationRequired) response.status(401).json({ error: "AUTHENTICATION_REQUIRED" });
      else if (error instanceof CommercialAccessError) response.status(error.status).json({ error: error.code, ...(error.details ?? {}) });
      else if (error instanceof QuoteError) response.status(error.status).json({ error: error.code });
      else if (error instanceof InconsistentData) response.status(503).json({ error: "DATA_INCONSISTENT" });
      else if (error instanceof URIError) response.status(400).json({ error: "INVALID_STORE_ID" });
      else response.status(503).json({ error: isQuoteRequest ? "QUOTE_UNAVAILABLE" : "ELIGIBILITY_UNAVAILABLE" });
    }
   };
}
