# Arquitectura y entornos de Chasqui Food

Referencia: rama `ramaDante`, HEAD `2319abf` (04-12-2026). Desplegado en Cloud: `1944ef9` (30-11); los commits de E1 (`8db9652..2319abf`) están probados en LOCAL y **no desplegados** ([ESTADO §0.B](ESTADO_IMPLEMENTACION.md)). *Histórico: la primera versión de este documento describía `main` al 31-10-2026 (HU15, HU16 y HU34).* Describe cómo funciona el sistema **según el código**; el estado de cada historia y los pendientes están en [ESTADO_IMPLEMENTACION](ESTADO_IMPLEMENTACION.md) y la forma de trabajar en [GUIA_DESARROLLO](GUIA_DESARROLLO.md). Si este documento y el código difieren, prevalece el código: corrige el documento.

## 1. Visión general

Chasqui Food es una app Android de delivery: los clientes descubren locales y productos, arman un carrito y confirman pedidos con pago contra entrega; los propietarios gestionan negocios, locales y catálogo; los responsables de local reciben los pedidos; el administrador de Chasqui aprueba y supervisa negocios.

```
Android (Kotlin/Compose)  ──Firebase Auth──►  identidad (ID token)
        │  lecturas/escrituras permitidas por reglas
        ├──────────────►  Cloud Firestore  ◄── Admin SDK ── foodApi (Cloud Functions v2, TypeScript)
        │                                              │        └── HeiGIT (rutas viales)
        └── HTTPS + ID token ─────────────────────────►│
                                                       └─ order_events ──► newOrderNotifier ──► FCM ──► responsable
```

- Proyecto Firebase real: **`chaski-food-9adba`**, región **`southamerica-west1`** (Functions y Firestore).
- Proyecto de laboratorio: **`demo-chaski-hu15`** (solo Firebase Emulator; nunca datos reales).

## 2. Android

### Tecnología
Kotlin, Jetpack Compose + Material 3, un único módulo Gradle `app` (paquete `com.chaskifood.app`), `minSdk 24`, `targetSdk 37`, Java 11. Hilt (DI), corrutinas + `Flow`/`StateFlow`, Navigation Compose, Retrofit + OkHttp + kotlinx.serialization, Room 2.7 (base `chaski_food.db`), DataStore, Firebase (Auth, Firestore, Storage, Messaging), Coil (imágenes), MapLibre (mapa de direcciones y seguimiento HU23), MPAndroidChart 4.0.1 (dashboards HU28) y **WorkManager** (5 workers; ver «Persistencia y trabajo en segundo plano»). *Histórico: hasta el bloque D (28-11) no se usaba WorkManager.*

### Organización
Feature-first con capas por feature en `app/src/main/java/com/chaskifood/app/`:

| Capa | Responsabilidad |
|---|---|
| `presentation` | Compose (estado + eventos) y ViewModel (coordina operaciones, carga/errores, mensajes). Sin acceso directo a Firebase/Room/HTTP. |
| `domain` | Modelos, contratos de repositorio y reglas puras. Sin SDKs. |
| `data` | Implementaciones: Firebase, Retrofit, Room, DataStore, mappers y módulo Hilt de la feature. |

Dirección: Presentation → Domain ← Data. `core/` contiene infraestructura compartida; tema y componentes en `ui/theme` y `ui/components`.

| Paquete | Contenido |
|---|---|
| `core/access` | **HU34**: identidad compartida (`SharedAccessIdentitySource`, `FirebaseAccessIdentityDriver`), hechos de acceso desde foodApi (`RemoteAccessFacts`), contexto con lease de 60 s (`SharedAccessContext`), resolución pura de permisos (`domain/ResolveAccess`) y puertos `PendingAssignmentBinder`/`SessionSignOut`. |
| `core/navigation` | `ChaskiNavHost`, rutas (`ChaskiTab.kt`), guardas por permiso (`AccessNavigationGuard`, `AccessNavigationPolicy`), eventos de ciclo de vida/red (`AccessNavigationEvents`) y paneles restrictivos (`AuthorizationPanel`). |
| `core/notifications` | **HU16/HU24** FCM: `ChaskiMessagingService`, `PushTokenSource`, `DeviceRegistrar`, `NotificationCoordinator`, `NoticePolicy` y contratos mínimos de avisos para responsable/comprador. |
| `core/database`, `core/datastore`, `core/network`, `core/firebase` | Room, sesión DataStore, Retrofit/OkHttp, instancias Firebase y `FirebaseAccessControl` (claim admin y comprobaciones cliente). |
| `feature/auth`, `profile`, `splash`, `onboarding` | Acceso (correo, Google, recuperación, vinculación de teléfono), perfil `users/{uid}`, cierre de sesión central con marca durable (`SignOutMarkerStore`). |
| `feature/address` | Direcciones en Firestore, selección local por UID (DataStore), mapa y geocodificación. |
| `feature/business`, `catalog` | Solicitudes de negocio, aprobación/supervisión admin, locales, horarios, responsables, catálogo y precios por local. Operaciones comerciales vía `CommercialOperations` → foodApi. |
| `feature/discover`, `search`, `home`, `restaurants` | Descubrimiento de locales por dirección/horario/cobertura, búsqueda y detalle de ofertas. |
| `feature/cart` | **HU14**: carrito por UID en Room con validación remota de oferta. |
| `feature/checkout` | **HU15/HU16**: revisión de compra (`FirebaseCheckoutRepository`), cotización y elegibilidad (foodApi), confirmación idempotente y recuperación (`CheckoutOrderOperations`, intenciones en Room). |
| `feature/orders` | Bandeja del responsable (`StoreOrdersScreen`, `HttpStoreOrdersRepository`), respuesta HU19, ampliación de tiempo HU20, compras propias HU17 y cancelación HU18 (`BuyerOrdersScreen`, `BuyerOrderDetailScreen`, `HttpBuyerOrdersRepository`). El seguimiento del comprador (HU23, `BuyerTrackingViewModel`) consulta foodApi. *Histórico: seguimiento y valoración fueron demostrativos hasta HU23/HU27.* |
| `feature/rating` | **HU27**: valoración propia de un pedido `COMPLETED` (`OrderRatingScreen`), cola local `pending_ratings` (Room) y envío diferido con `RatingSubmissionWorker`. |
| `feature/dashboard` | **HU28**: `DashboardScreen` con tres vistas (`DashboardView.SALES`, `OPERATIONS`, `PRODUCTS`) sobre `GET commercial/dashboard?view=…` (`HttpDashboardRepository`). |
| `feature/assistant` | Compose/ViewModel/Hilt → Firebase Functions SDK → callable `foodAssistant`. Reutiliza la dirección seleccionada de `AddressRepository`; el servidor recupera la dirección propia en Firestore y filtra locales por habilitación, horario de Lima y radio de cobertura. Vertex selecciona hasta 5 locales o 3 productos de esa muestra verificada; no recibe el domicilio ni las coordenadas guardadas. Conversación en memoria, aislada por sesión y dirección; no consulta pedidos ni usa el chat HU25. |
| `feature/orderassistant` | Asistente informativo de una compra propia: Compose → `StateFlow`/ViewModel → repositorio de dominio → Firebase Functions SDK → callable `foodOrderAssistant`. Se abre desde `BuyerOrderDetailScreen`, se aísla por sesión y `orderId`, y no expone acciones para cancelar, pagar o modificar. Es independiente de `feature/assistant`. |
| `feature/chat`, `feature/incidents` | HU25 (chat contextual) y HU26 (incidencias y evidencias); en Cloud siguen desactivados por interruptor. |
| `feature/menu`, `main` | Contenedor principal y piezas de ejemplo. |

Módulos Hilt (todos en `SingletonComponent`): `AccessDataModule`, `DatabaseModule`, `FirebaseModule`, `NetworkModule`, `NotificationsModule`, `AddressDataModule`, `AuthDataModule`, `BusinessDataModule`, `CartDataModule`, `CatalogDataModule`, `CheckoutDataModule`, `DiscoverDataModule`, `StoreOrdersDataModule`, `SearchDataModule`.

### Room (versión 5, `exportSchema = true`)
Tablas `app_config`, `carts`, `cart_items` (carrito por UID), `checkout_intents` (intenciones recuperables por `ownerUid` + `intentId`), `offer_cache` (v4) y `pending_ratings` (v5, HU27). Migraciones `MIGRATION_1_2`, `MIGRATION_2_3`, `MIGRATION_3_4` y `MIGRATION_4_5`; esquemas en `app/schemas/`. *Histórico: la v3 original solo tenía las cuatro primeras tablas.* **Nunca** migraciones destructivas ni borrado de bases como solución.

### Sesión, autorización y navegación (HU34)
- FirebaseAuth es la autoridad de sesión. La identidad compartida publica `AccessIdentityState` con *generación* (cambia en cada login/cuenta) y *revisión* (cambia con token, correo o verificación).
- `SharedAccessContext` pide a foodApi `GET /access/facts` y resuelve la experiencia (`CLIENT`, `OWNER`, `MANAGER`) + capacidades con `ResolveAccess`. El resultado vale **60 s** (lease) y se **renueva en segundo plano a los 50 s**; **D-C8 (28-11, cambia la decisión anterior «sin reintentos»):** ante un fallo de red se hacen como máximo **2 reintentos breves y secuenciales** (validez/30, ≈2 s) mientras la lease siga vigente; un fallo nunca extiende la lease, una revocación recibida se publica al instante y, agotados los reintentos, la lease caduca (bloqueo seguro).
- Al salir de una pantalla comercial se **revalida en segundo plano** si la lease sigue vigente.
- **Ciclo de vida (N3, 29-11-2026, sustituye el refresco bloqueante al volver):** en `ON_STOP` solo se **pausa** la renovación (`SharedAccessContext.pause`); la lease conserva su caducidad real y las acciones se bloquean en cuanto vence. En `ON_START` y al reconectar, `resume`: con lease vigente, renovación silenciosa inmediata; vencida, nueva consulta de hechos con el token vigente (sin `reload()` ni token forzado, que quedan para «Ya verifiqué» y «Volver a comprobar»). Si la carga corresponde a la **misma sesión** (lease vencida o renovación horaria del token), el panel es «Actualizando permisos»: el contenido privado sigue oculto, pero el `ViewModelStore` del destino y su estado guardable se conservan. Solo un primer inicio, un cambio de cuenta o la muerte del proceso muestran «Verificando permisos».
- El `ViewModelStore` de cada destino protegido se limpia al cambiar identidad o capacidades (revocación incluida) y al salir del destino, **no** al pasar a segundo plano. Conservar el checkout no prolonga una cotización: foodApi la revalida.
- Trazas `ChaskiAccess` (solo `BuildConfig.DEBUG`): motivo, duración medida, resultado y reintentos; nunca tokens, UID ni correos.
- **Límite conocido de D-C8:** al renovar a los 50 s quedan 10 s de lease, así que el timeout efectivo es min(10 s, 12 s); un timeout por lentitud agota la lease y no deja margen a los reintentos (que sí cubren fallos rápidos). Los valores 60/50/12/25 s son decisiones del proyecto sin calibración medida (ver PENDIENTES de medición).
- Las guardas de navegación (`protectedComposable`) muestran paneles restrictivos (reconciliación, conflicto, error, sin conexión) con **«Volver a comprobar» y «Cerrar sesión»**.
- Una invitación de responsable PENDING se vincula automáticamente (BIND) una vez por identidad si el correo está verificado; el backend decide la elegibilidad.
- El administrador no es una experiencia: es el claim `admin` que añade la sección **Cuenta → Administración**. Solo vale con **correo verificado** (foodApi `verifiedAdmin`, reglas `admin()`; DEC-HU34-28 — antes mal rotulado «CA34-10» en DECISIONES y en comentarios de código).
- **Exclusividad (CA34-10, parcial):** propietario (APPROVED/SUSPENDED) + asignación VERIFIED del mismo UID → foodApi responde 409 `AUTHORIZATION_CONFLICT` (`assertExclusive`) y Android resuelve `AccessResolution.Conflict` con solo historial personal, sin precedencia. El protocolo de resolución sigue sin cerrar.
- Toda autorización cliente es UX; **la autoridad son foodApi y las reglas de Firestore**.

## 3. Backend `foodApi` (Cloud Functions v2)

Código en `functions/` (TypeScript, Node 22, npm con `package-lock.json`, `firebase-functions` 7.4, `firebase-admin` 14.5). Codebase **`food-local`** en `firebase.json` (es un nombre de despliegue: el mismo código corre en el emulador y en Cloud).

| Función | Tipo | Configuración |
|---|---|---|
| `foodApi` | HTTPS (`functions/src/index.ts`) | `southamerica-west1`, timeout 15 s, `maxInstances 1`, concurrencia 10, `invoker: public` (cada ruta exige Firebase ID token), secreto `HEIGIT_API_KEY` |
| `newOrderNotifier` | Firestore `document.created` en `order_events/{eventId}` | `retry: true`, timeout 120 s, `maxInstances 1` |
| `foodAssistant` | Callable (`assistant/foodAssistant.ts`), publicado 02-12; validación autenticada pendiente | `southamerica-west1`, timeout 60 s, cuenta `FOOD_ASSISTANT_RUNTIME`, Firebase Auth con revocación para todas las cuentas autenticadas, sin topes diarios propios. Vertex global mediante OAuth/ADC; sin API key. Desactivado salvo `FOOD_ASSISTANT_ENABLED=true`; modelo `FOOD_GEMINI_MODEL` (por defecto `gemini-3.8-flash`). Respuestas privadas en `assistant_requests` para idempotencia; ya no se utilizan contadores `assistant_usage`. Lectura de Auth (`roles/firebaseauth.viewer`) concedida y verificada con autorización específica; prueba autenticada pendiente. |

**`checkoutApi` fue eliminada el 31-10-2026** (era un backend antiguo con tarifa fija, código fuera del repo). No debe volver a usarse ni recrearse; todo pasa por `foodApi`.

### Backend independiente `foodOrderAssistant`

Código en `functions-order-assistant/` (TypeScript, Node 22) y configuración en `firebase.order-assistant.json`, codebase `order-assistant`. No forma parte de `foodApi` ni modifica `foodAssistant`. Su estado actual es **implementado y probado localmente, no desplegado ni activado en Cloud**.

El callable exige Firebase Auth, vuelve a verificar el token con revocación y comprueba en servidor que `food_orders/{orderId}.buyerUid` coincida con la cuenta. Un pedido ajeno se oculta como `not-found`. Vertex solo recibe una proyección segura sin nombre, teléfono, dirección, coordenadas, PIN, UID ni precios unitarios. `order_assistant_requests` conserva el resultado por `requestId` para que un reintento no repita una llamada facturable. La función solo se habilita en el proyecto real y con `ORDER_ASSISTANT_ENABLED=true`; la cuenta de servicio, IAM, cuotas y despliegue siguen pendientes de autorización.

**Funciones de varios equipos en el mismo codebase:** `foodAssistant` (callable del asistente, Rodrigo) entró en `main` con la rama IA (`a0c1aeb`) y está integrada en `ramaDante` desde el merge de E1; `index.ts` exporta `foodApi`, `riderApi`, `newOrderNotifier` y `foodAssistant`. Todo despliegue de Functions sigue siendo **selectivo** (`firebase deploy --only functions:food-local:<nombres>`) para no publicar ni retirar la función de otro equipo sin coordinarlo.

Estructura: `foodApiHandler.ts` (enrutado HTTP y traducción de errores) → servicios por dominio: `access/` (coordinador HU34), `eligibility/`, `delivery/` (HU15), `orders/` (HU16), `notifications/` (dispositivos, procesador de eventos, FCM), `auth/verifyBuyerToken.ts` (verificación de ID token con revocación) y `runtimeEnvironment.ts` (decide LOCAL/CLOUD y rechaza configuraciones mezcladas).

### Endpoints (prefijo `/api/v1/`, todos con `Authorization: Bearer <Firebase ID token>`)

| Método y ruta | Historia | Función |
|---|---|---|
| `GET stores/{storeId}/purchase-eligibility` | HU15 | Negocio `APPROVED` + local `ACTIVE` → `ELIGIBLE` o motivo. |
| `POST delivery-quotes` `{storeId, addressId}` | HU15 | Cotización vial persistida en `delivery_quotes` (vence a los 5 min). |
| `POST orders` | HU16 | Confirmación autoritativa e idempotente del pedido. |
| `GET order-attempts/{intentId}` | HU16 | Recuperación del resultado de una confirmación incierta. |
| `GET stores/{storeId}/orders` | HU16 | Bandeja paginada del responsable VERIFIED del local. |
| `GET me/orders?phase=ACTIVE\|HISTORICAL` y `GET me/orders/{orderId}` | HU17 | Compras propias por `buyerUid` (cualquier experiencia); cursor ligado a UID y fase; ajeno = 404. El detalle de un pedido `REJECTED` añade `rejectionReason`/`rejectionExplanation` (HU19). Ver [DECISIONES](DECISIONES.md#consultas-propias-hu17). |
| `POST me/orders/{orderId}/cancel` | HU18 | Cancelación idempotente del comprador únicamente desde `PENDING_CONFIRMATION`; transición e historial en una transacción. Ajeno = 404, estado no permitido = 409. |
| `POST stores/{storeId}/orders/{orderId}/decision` | HU19 | Responsable VERIFIED asignado acepta `{action:ACCEPT, estimatedPreparationMinutes:5–180}` (`PREPARING`) o rechaza `{action:REJECT, reason, explanation?}` (`REJECTED`); cuerpo estricto, sin campos extra. Propietario u otro local = 403; pedido ya respondido o cancelado = 409; aceptar con negocio no `APPROVED` o local no `ACTIVE` = 423. Repetir la misma decisión es idempotente. Compite atómicamente con HU18. |
| `POST stores/{storeId}/orders/{orderId}/preparation-extensions` | HU20 | Responsable VERIFIED asignado amplía `{operationId:UUIDv4, additionalMinutes:5–60, expectedEstimateRevision}` solo en `PREPARING`; responde la nueva hora, revisión y minutos ampliados. Propietario, otro local o comprador = 403; estado distinto = 409 `ORDER_STATE_CHANGED`; revisión desactualizada = 409 `ESTIMATE_REVISION_CHANGED`; mismo `operationId` con otros datos = 409 `OPERATION_CONFLICT`. El antiguo `PUT …/preparation-estimate` se retiró por completo (ruta inexistente → 404). |
| `PUT` / `DELETE devices/{installationId}` | HU16/HU24 | Registro/retirada del dispositivo FCM para una cuenta autenticada; los destinatarios se reautorizan al enviar. |
| `GET me/orders/{orderId}/tracking` | HU23 | Seguimiento del comprador (proyección explícita; ubicación solo tras el recojo y antes de terminar). |
| `GET`/`POST me/orders/{orderId}/rating`, `GET store-ratings` | HU27 | Valoración propia de un pedido `COMPLETED` y agregados públicos por local (nunca valoraciones individuales ni comentarios). |
| `GET commercial/dashboard?view=sales\|operations\|products` | HU28 | Métricas agregadas para propietario o responsable VERIFIED. |
| `GET access/facts` | HU34 | Hechos de acceso de la cuenta (propiedad, asignaciones, locales). |
| `GET access/revision`, `POST access/assignment-revision` | HU34 | Revisiones del índice para control de concurrencia. |
| `POST access/operations` | HU34 | Operaciones comerciales: `REGISTER`, `RESUBMIT`, `APPROVE` (admin), `ASSIGN`, `REVOKE`, `BIND`, `PREPARE` (admin, sin UI). Idempotentes por `operationId` y auditadas. |

### Respuesta del local y motivo para el comprador (HU19)
`orders/orderDecisionPolicy.ts` valida el cuerpo y `orders/orderDecisionService.ts` aplica en una transacción: autorización del responsable (`CommercialAccessService.requireStoreOrderReader`), coherencia pedido/local/negocio, idempotencia y suspensión. Aceptar guarda `acceptedAt`, `acceptedByUid`, `estimatedPreparationMinutes` y `estimatedReadyAt`; rechazar guarda `rejectedAt`, `rejectedByUid`, `rejectionReason` y `rejectionExplanation`. Ambas escriben `status_history/manager_decision` y el evento `ORDER_ACCEPTED` u `ORDER_REJECTED` para el comprador (HU24). El evento `NEW_ORDER` no se modifica: el procesador lo descarta si el pedido ya no está pendiente.

El detalle `GET me/orders/{orderId}` (`buyerOrdersPolicy.projectBuyerOrderDetail`) incluye `rejectionReason` y `rejectionExplanation` **solo** cuando el estado es `REJECTED`; en otros estados no aparecen. Es tolerante con datos antiguos: un motivo ausente o desconocido se devuelve como `null` y la explicación solo se entrega con `OTHER` si es texto válido de 3–300 caracteres, sin provocar `DATA_INCONSISTENT`. Cambio aditivo en `contractVersion: 1`. Android (`BuyerOrderDetailResponse` → `BuyerOrderRejection`, que reutiliza `StoreOrderRejectionReason`) también es tolerante, traduce el motivo con `buyerRejectionReasonText` y muestra «MOTIVO DEL RECHAZO» en `BuyerOrderDetailScreen`. El aviso FCM sigue siendo genérico: el motivo solo se consulta en el detalle.

### Ampliación del tiempo de preparación (HU20)
`orders/preparationEstimatePolicy.ts` valida el cuerpo (estricto, sin hora elegida por el cliente) y calcula la hora; `orders/preparationEstimateService.ts` (`extend`) aplica en una transacción: autorización (`requireStoreOrderReader`, la misma de HU19), coherencia pedido/local/negocio y, antes de escribir, la operación previa.
- **Idempotencia:** `food_orders/{id}/estimate_operations/{huella del operationId}` guarda la huella de actor, local, pedido y datos, y el resultado. Repetir la misma operación devuelve ese resultado sin escribir (aunque el pedido ya haya cambiado); otros datos con el mismo ID → `OPERATION_CONFLICT`. La autorización se verifica antes de devolver un resultado previo.
- **Concurrencia:** `estimateRevision` (ausente = 0) debe coincidir con `expectedEstimateRevision`; Android envía la revisión que muestra la bandeja y, ante `ESTIMATE_REVISION_CHANGED`, recarga y pide confirmar de nuevo. Una operación con resultado incierto conserva su `operationId` para reintentar.
- **Cálculo y escritura:** `estimatedReadyAt = max(estimatedReadyAt vigente, ahora del servidor) + minutos`; se actualizan `estimatedReadyAt`, `estimateRevision`, `preparationExtendedMinutes` (suma de ampliaciones, ausente = 0), `estimateUpdatedAt/ByUid` y se crea `estimate_history/{revisión}` con `schemaVersion: 2` (`kind: EXTENSION`, minutos, hora anterior, base, hora nueva, actor, operación). Sin tope acumulado; solo se rechazan horas no representables.
- **`estimatedPreparationMinutes`** no se modifica: en pedidos nuevos es el valor de HU19, del que dependen las proyecciones (5–180) y el reintento idempotente de la aceptación. En pedidos históricos puede haber sido sobrescrito por el HU20 anterior; no se presenta como «inicial» ni se migró. Las entradas `estimate_history` `schemaVersion: 1` del comportamiento anterior se conservan.
- **Proyecciones:** la bandeja del responsable añade `estimateRevision` y `preparationExtendedMinutes`; el detalle del comprador solo `preparationExtendedMinutes` (en `PREPARING`/`READY_FOR_PICKUP`). Nunca se exponen revisión, actor, operaciones ni historial al comprador. Valores ausentes se leen como 0; valores corruptos → `DATA_INCONSISTENT`.
- **Android:** `ExtendPreparationDialog` (hora vigente, atajos y campo 5–60, vista previa) y aviso de ampliación sin confirmar con «Reintentar»/«Descartar»; la tarjeta muestra la hora aproximada o «Hora estimada vencida · sigue en preparación» y «Ampliando tiempo…» mientras espera. El detalle del comprador muestra la hora solo en `PREPARING`.
- **Dependencias abiertas:** HU21/HU22 deben decidir el uso de `estimatedReadyAt` para coordinar el recojo y el destino del evento heredado `PREPARATION_ESTIMATE_UPDATED`/`rider_events` (sin productor ni consumidor hoy); HU23 cubrirá el seguimiento en tiempo real.

### HeiGIT y tarifa (HU15)
`delivery/openRouteServiceReader.ts` consulta HeiGIT openrouteservice (`driving-car`) con la clave `HEIGIT_API_KEY` (Secret Manager; nunca en Android). Cobertura: distancia en línea recta ≤ `stores.deliveryRadiusKm`. Tarifa vigente en `ramaMax` (`deliveryQuotePolicy.ts`, versión `lima-driving-car-v2`): **redondeo(90 céntimos × km viales)**, sin base fija y con aritmética entera. El subtotal mínimo de productos es S/25.00. En LOCAL, `CHASKI_ROUTE_FIXTURE=enabled` simula 1 250,5 m sin llamar a HeiGIT.

### Pedidos (HU16)
`orders/orderService.ts` revalida en una transacción: identidad y compra solo como cliente, negocio/local habilitados y `OPEN`, horario, cobertura, cotización vigente del mismo UID, mínimo, productos/precios/categorías, responsable receptor y consentimiento (huella de lo que el cliente aceptó). Crea a la vez `food_orders/{id}` (estado `PENDING_CONFIRMATION`, `CASH_ON_DELIVERY`, PEN, propina separada y copias por valor de dirección y líneas), `food_orders/{id}/status_history/initial`, `order_attempts/{uid}/intents/{intentId}` (idempotencia duradera) y `order_events/{id}` (outbox). Android guarda la intención en Room **antes** de llamar y recupera con `order-attempts` si la respuesta se pierde.

### Avisos (HU16/HU24)
`newOrderNotifier` procesa `NEW_ORDER` para el responsable y los eventos `buyer_notice_*` para el comprador. Cada cambio relevante crea el evento dentro de la misma transacción que modifica el pedido; la entrega FCM va aparte. El procesador usa lease (3 min), hasta 5 intentos con backoff y progreso por dispositivo (`order_events/{id}/deliveries`). Reautoriza la asignación del responsable o la propiedad del pedido y el dispositivo antes de enviar. FCM: prioridad alta, `ttl` 5 min; solo incluye identificadores y tipo. Estados finales: `SENT`, `NO_RECIPIENTS` (sin dispositivos; **no se reintenta**), `FAILED_PERMANENT`, `EXHAUSTED`. Cerrar sesión retira el dispositivo (`DELETE devices`). Al abrir el aviso, Android navega a la bandeja o al detalle y consulta foodApi; el push no determina el estado vigente.

### Ciclo de vida de locales y conflictos de roles (E1, 04-12-2026)
- **HU08:** `POST /api/v1/stores`, `/stores/{id}/status` y `/admin/stores/{id}/status` (`stores/storeLifecycleService.ts`). Las reglas niegan al cliente crear locales o cambiar `status`; `storeLifecycleRevision` en `business_requests` serializa estas operaciones con la suspensión del negocio.
- **HU34:** `GET /api/v1/admin/access/conflicts[/{id}]` y la acción `RESOLVE_CONFLICT` en `/access/operations`, solo para admin con correo verificado. El contador `verifiedManagerAssignments` del índice permite a las reglas bloquear ambas ramas comerciales (falla cerrado sin contador).
- **HU25:** el núcleo `appendMessage` es común a comprador y repartidor; los adaptadores del repartidor en `riderApi` están guardados (`3d55f37`) como **propuesta** de contrato pendiente de conformidad de Rider ([API §13](API_CHASKI_RIDER.md)), sin desplegar y con el interruptor desactivado.

## 4. Firestore

### Colecciones y propietario de escritura

| Colección | Contenido | Escribe |
|---|---|---|
| `users/{uid}` (+ `addresses`, `preferences/delivery`, `address_operations`) | Perfil, direcciones y consistencia de la predeterminada | El propio usuario (reglas) |
| `business_requests/{ownerUid}` | Solicitud de negocio (estado `PENDING_REVIEW`/`APPROVED`/`OBSERVED`/`REJECTED`/`SUSPENDED`) | **foodApi** (REGISTER/RESUBMIT/APPROVE); admin cliente solo observar/rechazar/suspender/reactivar auditado |
| `store_managers/{businessId}_{email}` | Asignación de responsable (`PENDING`→`VERIFIED`/`REVOKED`, `boundUid`, locales) | **Solo foodApi** |
| `commercial_access_index/{uid_*|email_*}` | Índice privado UID↔correo con revisión | **Solo foodApi**; ningún cliente lo lee |
| `stores`, `categories`, `products`, `store_product_configs` | Locales, catálogo y precio/disponibilidad por local | Propietario aprobado / responsable VERIFIED según reglas; admin para suspensión |
| `audit_logs` | Auditoría administrativa y comercial | Admin (reglas) y foodApi |
| `delivery_quotes`, `order_attempts`, `food_orders` (+`status_history`, +`estimate_history`, +`estimate_operations`, +`payment_history`, +`rider_events`), `order_events` (+`deliveries`), `rider_events`, `notification_devices` | HU15–HU22 | **Solo backends Admin**; cerradas a clientes. El pago educativo genera una sola vez el código y Rider solo opera mediante `riderApi`. |

HU22 incorpora `riderApi` como Cloud Function v2 separada y privada por IAM. El backend Rider consulta pedidos listos y envía eventos/tracking; nunca accede directamente a Firestore. **Límite con Rider:** Food es la fuente de verdad del pedido, el cobro y el chat; Rider solo opera mediante `/integration/v1` y su app Android nunca llama a Food. Rutas, respuestas, errores, activación y pruebas conjuntas: [API_CHASKI_RIDER](API_CHASKI_RIDER.md). Los eventos se conservan en `food_orders/{orderId}/rider_events`, y el snapshot vigente de asignación y ubicación permanece dentro del documento de pedido.

HU23 añade `GET me/orders/{orderId}/tracking` a `foodApi`: autentica al comprador y proyecta una lista explícita de campos desde ese snapshot. La ubicación solo se entrega después del recojo y antes de terminar. No cambia las reglas de Firestore, los índices ni el esquema Room.

HU28 añade `GET commercial/dashboard` a `foodApi`, con tres vistas (`view=sales`, `operations`, `products`) que Android solicita por separado. El servidor valida propiedad o asignaciones VERIFIED mediante el índice comercial HU34 y devuelve únicamente métricas agregadas, sin documentos de pedido. Consulta pedidos creados y pedidos completados en ventanas independientes de 7, 30 o 90 días calendario de Lima. Ventas suma `subtotalMinor` solo cuando `status=COMPLETED`, `paymentStatus=PAID` y el resultado de Rider o de la simulación Food es `SUCCESS`; no incluye reparto ni propina. El indicador operativo es la proporción de decisiones aceptadas frente a rechazadas para pedidos creados en la ventana. Android usa MPAndroidChart 4.0.1 (Compose) y la misma URL de `foodApi`. Consulta: `GET /api/v1/commercial/dashboard?businessId=&days=7|30|90[&storeId=]` (`contractVersion:1`, zona `America/Lima`, moneda PEN). El propietario de un negocio aprobado o suspendido lee solo ese negocio; un responsable VERIFIED, solo sus locales (un `storeId` ajeno → 403); el claim de administrador no añade acceso. Cada consulta lee como máximo 3000 documentos: si se supera responde 503 `DASHBOARD_LIMIT_EXCEEDED` en vez de cifras parciales, y los datos inconsistentes también producen error. El pago actual es simulado, por lo que sin entregas exitosas las ventas valen cero.

En Android, `BuyerTrackingViewModel → BuyerOrdersRepository ← HttpBuyerOrdersRepository` alimenta la pantalla `order_tracking/{orderId}` (desde `827b83d`; sustituyó a la tarjeta del detalle). Consulta cada 10 segundos mientras la pantalla está RESUMED, retrocede a 20/30 segundos ante fallos y se detiene al finalizar. Conserva la última respuesta ante fallos transitorios y la borra al cambiar la sesión o perder autorización. El reloj monotónico anclado al tiempo del servidor evita rejuvenecer muestras al modificar el reloj del teléfono o recrear la tarjeta. Reutiliza MapLibre sin pedir ubicación del dispositivo; no interpola trayectos. La ETA es opcional y la envía Rider; Food no la calcula. Simulador LOCAL: [GUIA §2.1.1](GUIA_DESARROLLO.md#211-simulación-local-del-seguimiento-hu23).
| `store_notices` | Bloque de reglas heredado sin datos ni código que lo use (ver pendientes) | — |

Las imágenes de locales/productos se guardan en Storage bajo `businesses/{businessId}/stores|products/...`; Firestore guarda la URL.

### Reglas e índices
- `firestore.rules` (versionado) = reglas **publicadas** desde el 31-10-2026. Cierran a clientes toda escritura comercial que debe pasar por foodApi, exigen vinculación VERIFIED coherente con el índice para operar como responsable y terminan con una denegación general.
- `firestore.indexes.json`: 5 índices compuestos (`delivery_quotes`; `food_orders` para la bandeja, compras propias y las dos ventanas de HU28 por `businessId`/fecha).
- Las pruebas de reglas están en `functions/test/commercialRules.emulator.ts` (y casos Android en `FirestoreRulesClientEmulatorTest`).
- **N1-B · último editor de `store_product_configs` (29-11; en los commits `5a60f83`/`5a872a0`, sin desplegar; *el rótulo anterior «local, sin commit» es histórico*):** el documento público ya no lleva `updatedBy` (las reglas lo prohíben al crear/actualizar y solo permiten eliminarlo). La trazabilidad vive en `store_product_config_editors/{configId}` (`lastEditorUid`, `updatedAt == request.time`), escrita en el **mismo batch** que la configuración; las reglas lo exigen con `getAfter`. Lectura solo para admin y propietario del negocio. Documentos antiguos: `functions/test/maintenance/migrateStoreProductConfigEditors.cjs` (dry-run por defecto; `--apply` solo en emulador; el modo de producción lo prepara otro bloque, ver DESPLIEGUE_ACUMULADO paso 6). Pruebas: `storeProductConfigMigration`, `catalogReadRules`, `commercialRules` (emulador).
- **HU26-B · evidencias de incidencias:** los clientes no acceden a `incident_evidence/` (`storage.rules` deny-all); la subida es `PUT` binario a foodApi, que escribe con `ifGenerationMatch: 0` y SHA-256 calculado en el servidor. Interruptor `CHASKI_INCIDENT_EVIDENCE` desactivado por defecto (Cloud sin definir → 403 `EVIDENCE_DISABLED`). Detalle en DECISIONES (29-11).
- **HU03-A · teléfono del pedido:** `orders/buyerContact.ts` normaliza `users/{uid}.phone` para la cotización y para `createOrder`; ausente o inválido → `null`. Rider lo recibe como `customer.phone` sin cambio de contrato.
- **Suites de emulador:** cada `functions/test/*.emulator.ts` pertenece a una única suite (`local`, `http`, `notifier`) en `functions/test/emulatorSuites.cjs`; comandos en GUIA_DESARROLLO §2.2.1.

## 5. Entornos LOCAL y CONECTADO

El backend local y el desplegado **comparten el mismo código fuente**, pero no necesariamente la misma versión: lo desplegado es lo último que alguien publicó con autorización. **Que el código local cambie no actualiza Cloud.**

| Aspecto | LOCAL | CONECTADO |
|---|---|---|
| Firebase | Emulator Suite, proyecto `demo-chaski-hu15` (Auth `127.0.0.1:9099`, Firestore `:8089`, Functions `:5001`) | Proyecto real `chaski-food-9adba` |
| foodApi | Emulador; Android la llama por `10.0.2.2` (AVD) o `127.0.0.1` con `adb reverse` | `https://foodapi-u65lcqarqa-tl.a.run.app/api/v1/` |
| Rutas/tarifa | `CHASKI_ROUTE_FIXTURE=enabled` (simulada) | HeiGIT real |
| FCM | Fixture (`CHASKI_NOTIFICATIONS_FIXTURE`), tokens ficticios | FCM real |
| Storage | No se inicia en el laboratorio | Real |
| `google-services.json` de Debug | Copia de `app/src/debug/google-services.demo.json` | JSON legítimo del proyecto real (canal interno, nunca en Git) |

Parámetros Gradle (Debug):

| Propiedad | Uso |
|---|---|
| `-PchaskiFirebaseMode=LOCAL\|CONECTADO` | Modo (por defecto `LOCAL`). |
| `-PchaskiEmulatorHost=10.0.2.2\|127.0.0.1` | Host del emulador en LOCAL. |
| `-PchaskiConnectedProjectId=chaski-food-9adba` | Proyecto exigido en CONECTADO. |
| `-PchaskiCheckoutApiBaseUrl=https://foodapi-u65lcqarqa-tl.a.run.app/api/v1/` | URL de **foodApi** en CONECTADO (el nombre de la propiedad es histórico; solo acepta esa URL). |

La tarea `validateDebugFirebaseConfiguration` detiene la compilación si el JSON activo no corresponde al modo (LOCAL ↔ `demo-chaski-hu15`, CONECTADO ↔ `chaski-food-9adba`). Release sigue con URLs `unconfigured.invalid`: **no está listo para distribuir** (EN04).

Comandos completos de cada entorno: [GUIA_DESARROLLO §2](GUIA_DESARROLLO.md#2-entornos-de-trabajo-y-comandos).

## 6. Secretos y configuración privada (sin valores)
- `HEIGIT_API_KEY`: Secret Manager (Cloud) y `functions/.secret.local` con valor **ficticio** en LOCAL.
- `google-services.json` real, `local.properties`, keystores: fuera de Git.
- La cuenta de servicio de Compute ejecuta las funciones; Eventarc/Pub/Sub tienen los roles necesarios para el trigger.
- No publicar tokens, UID, correos ni datos de usuarios en commits, documentos o capturas.

## Persistencia y trabajo en segundo plano (bloque D, 28-11)
- **Room v5** (`chaski_food.db`, migraciones 1→2→3→4→5 no destructivas, esquemas `app/schemas/.../1–5.json`): `app_config`, `carts`/`cart_items`, `checkout_intents`, `offer_cache` (oferta pública por UID + `addressId`) y `pending_ratings` (valoraciones pendientes de envío, HU27). La v4 fue la del bloque D; la v5 añade la tabla de valoraciones.
- **WorkManager**: cinco workers (`CoroutineWorker` con Hilt), todos como trabajo único:
  - `TokenRevocationWorker` y `DeviceRegistrationWorker` (`core/notifications/NotificationWork.kt`, `KEEP`): retirada y registro del dispositivo FCM.
  - `CheckoutReconciliationWorker` (`feature/checkout/data/sync/CheckoutReconciliationWork.kt`, `KEEP`): reconciliación de confirmaciones inciertas, con límite de intentos.
  - `RatingSubmissionWorker` (`feature/rating/data/RatingSubmissionWork.kt`, `APPEND_OR_REPLACE`): envío de valoraciones pendientes (HU27).
  - `OfferCachePruneWorker` (`feature/search/data/local/OfferCachePruneWork.kt`, periódico, `KEEP`): poda de `offer_cache`.
- Inicialización por `ChaskiApplication` (`Configuration.Provider` + `HiltWorkerFactory`; inicializador por defecto retirado del manifiesto). `core/sync/SyncScheduler` notifica a los `SyncContributor` de cada feature al arrancar y al cambiar de cuenta.
- **Privacidad local:** `core/firebase/FirestoreCachePolicy` (caché en memoria y transición segura) y `core/session/SessionLocalDataCleaner` (limpieza por cuenta en el logout explícito, `AccountScopedStore`).
