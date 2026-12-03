# Estado de implementación de Chasqui Food

## Asistente gastronómico — 02-12-2026 (backend publicado; APK actualizado instalado)

Por instrucción expresa del usuario se abrió `foodAssistant` a todas las cuentas autenticadas y se retiraron los topes diarios de 10 consultas por usuario y 50 por proyecto. Revisión `foodassistant-00003-ciy`, ACTIVE en `southamerica-west1`. Se conserva la verificación de Firebase Auth con revocación, la validación de mensajes y catálogo y la idempotencia por UID/requestId en `assistant_requests`. Ya no se leen ni escriben contadores `assistant_usage`; sus registros anteriores se conservan. No se retiran los límites técnicos de tamaño, historial, tiempo o infraestructura. Vertex global utiliza `gemini-3.8-flash` con la cuenta `food-assistant` y los permisos previamente autorizados de Vertex, Firestore y lectura de Auth. No usa API key.

Android: acceso en Inicio para clientes y en Cuenta para todas las experiencias resueltas. El asistente no concede permisos adicionales de compra: Buscar y Ver producto se muestran solo a quienes ya pueden comprar. La conversación visible permanece en el ViewModel y se limpia al cambiar de sesión; las respuestas se conservan privadamente para reintentos. En LOCAL no se invoca Vertex.

Dirección y locales: Android recupera la selección de `AddressRepository` y envía únicamente ID y versión; el backend lee `users/{uid}/addresses/{addressId}` bajo la identidad autenticada. Filtra locales activos de negocios aprobados, abiertos dentro de su horario de Lima y con cobertura por radio (misma política que checkout). Examina hasta 100 locales activos y prepara los 12 más cercanos de esa muestra; las fichas muestran hasta 5 locales o 3 productos. El modelo no recibe domicilio ni coordenadas guardadas. Sin dirección se ofrece seleccionarla desde las direcciones guardadas; cambiar de dirección o editarla cancela la consulta y limpia el contexto anterior. Las versiones de APK previas pueden usar la dirección predeterminada remota. Las respuestas de saludos y ayuda no deben adjuntar fichas.

Verificado: compilación de Functions, 5 unitarias del asistente, 3 pruebas en Firestore Emulator con proveedor ficticio y 3 unitarias de AssistantViewModel. Se comprobó propiedad de dirección, selección frente a predeterminada, horarios, cobertura, precisión de timestamps y descarte de respuestas al cambiar de cuenta o dirección. APK Debug CONECTADO generado, instalado con `adb install -r` y abierto en el teléfono conectado el 02-12. Publicado únicamente `foodAssistant`; Cloud confirma ACTIVE. Pendiente la comprobación manual de una respuesta de Gemini con las nuevas fichas de locales desde el APK. Esto no cierra HU29/HU32/HU33 ni implementa micrófono.

## 0. Despliegue acumulado ejecutado — 30-11-2026 (01:00–01:20 UTC)
- HEAD desplegado y compilado: `1944ef9` (`ramaDante`, 53 commits sin push). Commits nuevos: `9ae03de` (migración N1 en producción), `cbcb501` (DEC-HU34-28), `1944ef9` (versión 4 / 1.2.0-e6).
- Cloud: índice `incidents` READY; `foodapi-00022-cez`, `riderapi-00010-kej` y `newordernotifier-00005-ced` al 100 %; Storage y Firestore Rules publicadas (Firestore idéntica al archivo local). GENERAL activo; `CHASKI_DELIVERY_CHAT` y `CHASKI_INCIDENT_EVIDENCE` desactivados.
- Migración N1: 22/22 configuraciones en dos tandas (5 + 17), 0 conflictos y 0 errores; 0 `updatedBy` restantes; 22 registros privados.
- APK 1.2.0-e6 (versionCode 4, CONECTADO) generado en `C:\Users\dante\Desktop\DSM_PROYECTO\apk_chaski\ChaskiFood-1.2.0-e6-vc4-CONECTADO-1944ef9.apk`. **Instalado** con `adb install -r` en el celular del responsable (LLY-LX3) sobre 3 / 1.1.1-e6, sin desinstalar ni borrar datos; la app arranca sin errores. Pruebas de humo manuales **pendientes**; detalle en DESPLIEGUE_ACUMULADO §9.
- Sin validar en CONECTADO: las HU que dependen de la prueba manual con el APK nuevo; HU26 con fotos (desactivadas); HU25 (desactivado); integración conjunta con Rider.

## 0.A Estado vigente — 29-11-2026 (previo al despliegue)
> Esta sección es la **única fuente del estado actual**. La sección «Estado al 28-11-2026» y todo lo que aparece bajo «Antecedentes históricos» se conservan como evidencia y **no** describen el estado vigente cuando lo contradicen.
> Criterio: «Implementado (local)» = código y pruebas automatizadas en esta máquina; **no** equivale a terminado. Nada que dependa de pruebas manuales, Cloud, Rider o IA se marca como cerrado.

**Cloud:** sin cambios respecto del 28-11 (foodapi-00021-gif, riderapi-00009-seb, newordernotifier-00004-nar; `CHASKI_RIDER_ACTIVATION=general`). Todo lo de esta etapa está **en la rama `ramaDante`, sin desplegar**: bloque B (`8c525ec`…`9075f48`) y las correcciones finales del 29-11 en **siete commits ejecutados** `b8ee112`, `5a60f83`, `2c08314`, `b5aeabe`, `4456482`, `5a872a0`, `bae3b4d` (**HEAD `bae3b4d`**). *Histórico: antes de esos commits este párrafo decía «correcciones finales sin commit».* El estado de push se comprueba con `git status`/`git log origin/ramaDante..` antes de afirmarlo. Reglas, índices y foodApi nuevos **no** publicados. Revisiones a verificar con `gcloud` antes de cualquier despliegue.

**Verificaciones realmente ejecutadas (29-11, local):** Functions 237/237; emulador por suites separadas local 74/74, http 164/164, notifier 44/44 (`deliveryQuotePersistence` falló una vez a nivel de archivo y pasó al repetir); JVM 808/808; androidTest **compilado, no ejecutado** (sin AVD). Carrera de suspensión: 25 rondas, 96 creados, 4 denegados, 0 violaciones (solo emulador).

| HU / criterio | Implementación | Pruebas automatizadas | Despliegue | Validación manual / externa | Pendiente |
|---|---|---|---|---|---|
| HU01 | Correo duplicado con mensaje propio (`FirebaseErrorMessages`) | JVM | Cloud (versión anterior); cambio local | Pendiente | Prueba manual de registro |
| HU03 | Teléfono editable (`+519XXXXXXXX`) y usado en pedidos nuevos vía cotización (`buyerContact.ts`, alternativa A) | Functions y emulador | **No desplegado** | Pendiente | Desplegar foodApi + APK; comprobar `customer.phone` en Rider |
| HU06 | `observations` no vacía también en reglas | Emulador (reglas) | Reglas no publicadas | — | Publicar reglas (autorización) |
| HU10 | `prepTimeMinutes` entero 1–1440; esquemas exactos de categorías/productos | Emulador (reglas), JVM | Reglas no publicadas | Pendiente | Publicar reglas tras comparar con las publicadas |
| Catálogo (opción A + N2) y N1-B | Lectura pública condicionada; `store_product_config_editors` con `getAfter`, sin `updatedBy`; migración dry-run | Emulador (`catalogReadRules`, `commercialRules`, `storeProductConfigMigration`) | No publicado | — | Migración real en Cloud y reglas (autorización) |
| HU18 | Cancelación solo en `PENDING_CONFIRMATION`; resto deriva a HU26 | JVM y emulador | No desplegado | Pendiente | Prueba manual |
| HU21–HU24 | Sin cambios (ver tabla del 28-11) | — | Cloud | Excepciones y tracking con Rider **pendientes** | Prueba integral conjunta |
| HU25 | Chat contextual: `expectedChatId`/409 `CHAT_CHANGED`, `AccessLost`, mensajes solo con chat `OPEN`, cierre con el flag apagado | Emulador (`deliveryChat`, `deliveryChatRules`), JVM | **No desplegado**; `CHASKI_DELIVERY_CHAT` | Pendiente | Contrato con Rider (RID-05); prueba manual |
| HU26 | Reporte, seguimiento y gestión admin; evidencias opción B (PUT binario a foodApi, `ifGenerationMatch:0`, SHA-256 de servidor, `storage.rules` deny-all) | Emulador y JVM | **No desplegado**; `CHASKI_INCIDENT_EVIDENCE` desactivado por defecto | Pendiente | Riesgo: foto de 5 MB no cabe en 15 s con 1–3 Mbps; foodApi `maxInstances 1` |
| HU27 | Valoraciones y puntuaciones reales en descubrimiento | JVM y emulador | No desplegado | Pendiente | Prueba manual |
| HU28 | **3 dashboards** (ventas, operación, productos) vía `view=` | `dashboardPolicy.test`, emulador | **No desplegado** (Cloud tiene 1) | Pendiente | Validar las 3 vistas en Cloud |
| HU30–HU31 | Room v5 (`pending_ratings`), WorkManager con 5 workers, offline/reconexión | JVM; androidTest compilado sin ejecutar | APK no generado | Pendiente | Ejecutar `Migration*Test`/`SyncWorkersTest` en AVD; prueba manual offline |
| HU34 | N3 (pausa/resume, «Actualizando permisos», `ViewModelStore` conservado, trazas `ChaskiAccess`), administración con correo verificado (`email_verified` en foodApi y reglas; DEC-HU34-28, antes mal rotulada «CA34-10») | JVM y emulador | No desplegado | Pendiente | Medir latencias (GUIA §2.2.1); prueba manual de checkout al volver |
| CA34-10 | **Parcial.** Conflicto propietario+responsable detectado y bloqueado sin precedencia (409 `AUTHORIZATION_CONFLICT` → `AccessResolution.Conflict`, solo historial personal); prevención al aprobar/asignar/vincular | JVM y emulador (ver DECISIONES, cierre 29-11) | No desplegado | — | **Brecha:** protocolo de resolución por cerrar (sin operación administrativa; hoy solo `REVOKE` del otro propietario) |
| HU29, HU32, HU33 | No iniciadas en este repositorio (Rodrigo; IA/micrófono) | — | — | — | Bloque G |
| CE07 | WorkManager: 5 workers | JVM; androidTest sin ejecutar | — | — | Ejecución en dispositivo |
| CE08 | Room v5 con migraciones no destructivas 1→5 | JVM; prueba de migración sin ejecutar | — | — | Ejecutar prueba de migración |
| CE09 | Cumple en código: 3 dashboards | Emulador | No desplegado | Pendiente | Validación en Cloud |
| CE06 | **Cumplido en implementación** (confirmación docente; la validación CONECTADO sigue pendiente). Corrutinas + Retrofit `suspend` hacia foodApi (`DeliveryQuoteApi`, `AccessFactsApi`, `DeliveryChatApi`, `IncidentsApi`, `OrderApi`, `BuyerOrdersApi`, `StoreOrdersApi`, `DashboardApi`…); API externa HeiGIT consumida desde el backend. **Confirmación docente (29-11):** Retrofit consumiendo nuestro backend es válido | JVM (repositorios HTTP) y emulador | Parte en Cloud; cambios del bloque no desplegados | Validación CONECTADO pendiente del despliegue acumulado | Humo en CONECTADO (DESPLIEGUE_ACUMULADO §7) |
| CE10 | **Parcial (2 de 3):** GPS (HU04/HU15) y cámara (HU10/HU26) implementados; micrófono pendiente, asignado a Rodrigo (HU29, IA) | JVM | — | — | Micrófono; no se declara cumplido completo |
| CE11 | IA | — | — | — | Depende de HU29/HU32/HU33 |
| CE12 / EN04 | Sin firma ni AAB | — | — | — | Jan Max |

**Riesgos y limitaciones conocidas:** timeout efectivo de 10 s en la renovación del lease (D-C8); tiempos 60/50/12/25 s sin calibración medida (solo D-C8 es decisión formal); carga estimada ≈72 llamadas/h por usuario y 6–10 lecturas por llamada (estimación); foodApi `maxInstances 1` y timeout 15 s; pantallas ficticias retiradas (tarjeta, métodos de pago, referidos, cuentas sociales).

## 0.0 Estado al 28-11-2026 (histórico; sustituido por §0)

**Cloud (`chaski-food-9adba`, `southamerica-west1`, codebase `food-local`, Node 22):**
- foodApi `foodapi-00021-gif`, riderApi `riderapi-00009-seb` y newOrderNotifier `newordernotifier-00004-nar`, 100 % del tráfico (28-11, código de los commits `92dee92`…`8cd6c02`). Recuperación: `foodapi-00020-qaf`, `riderapi-00008-vuy`, `newordernotifier-00003-gef`.
- `CHASKI_RIDER_ACTIVATION=general` en las dos (desde el 27-11).
- newOrderNotifier sin cambios desde E6.
- Limpiezas L1–L4 (27-11) y F3 (28-11) **ejecutadas**; Authentication intacta (10 cuentas). Quedan 4 negocios, 3 locales, 10 perfiles y 6 pedidos históricos (el piloto y 5 rechazados).
- La simulación operativa e histórica de Food está **retirada** y desplegada.

| Historia | Implementación | Pruebas automatizadas | Despliegue | Validación manual / externa | Pendiente |
|---|---|---|---|---|---|
| HU01–HU04 | Implementado | JVM y emulador | Cloud | Validado (CONECTADO) | Prueba dedicada de perfil |
| HU05–HU13 | Implementado (con huecos, ver Excel ESTADO_REAL) | JVM y emulador | Cloud | Parcial | Reenvío OBSERVED E2E, fotos, FilterScreen y `FakeDiscoverRepository` (bloque C) |
| HU14–HU20 | Implementado | JVM y emulador | Cloud | Validado (CONECTADO) | Caso «Otro» de HU19 |
| HU21 | Flujo principal implementado y **validado E2E con Rider** (piloto 22/23-11) | Excepciones automatizadas (PIN, bloqueo, desbloqueo) | Cloud | Excepciones manuales con Rider **pendientes** | Prueba integral conjunta |
| HU22 | Implementado; **piloto E2E exitoso**; GENERAL activo | Emulador (eventos, cobro, conciliación) | Cloud | Liberación, entrega fallida, discrepancia y tracking con Rider **pendientes** | Prueba integral; RID-01…08 |
| HU23 | **Implementación independiente completa**, commit `827b83d`: pantalla `order_tracking/{orderId}`, mapa con 3 marcadores y precisión en metros, polling único, estados de negocio y pago | Functions 190/190, emulador 229/229, JVM 684/684; androidTest compilado (no ejecutado) | **Desplegado** (`foodapi-00021-gif`) | Validación visual en APK, GPS real de Rider, instrumentadas | Prueba integral con Rider |
| HU24 | `RIDER_ARRIVED`, commit `bc0fafe` | Emulador y JVM | **Desplegado** (`newordernotifier-00004-nar`, `riderapi-00009-seb`) | Avisos reales en el dispositivo | Prueba integral con Rider |
| HU25–HU27 | No iniciadas (la maqueta `OrderRatingScreen` se conserva para HU27) | — | — | — | Bloque B |
| HU28 | 1 dashboard con 3 gráficos (MPAndroidChart) | `dashboardPolicy.test`, emulador | Cloud | Pendiente | 2 dashboards más (bloque C, CE09) |
| HU29, HU32, HU33 | No iniciadas (Rodrigo; el código Gemini no está en Git) | — | — | — | Bloque G |
| HU30–HU31 | Room parcial; sin WorkManager | Room | APK | — | Política offline (bloque D) |
| HU34 | Implementado; exclusividad entre negocios verificada | Emulador | Cloud | Validado | Mejoras de responsables, verificación de correo y menú Cuenta (bloque C) |
| EN04 | Sin firma ni AAB | — | — | — | Jan Max |

**Deuda técnica vigente:**
- La prueba intermitente `orderHttp` «parallel identical HTTP submissions» no se reprodujo en la última suite (229/229); ahora registra el estado y código de cada respuesta si vuelve a fallar.
- Prueba instrumentada sin ejecutar: el AVD `Pixel_7` no arranca.

**Política de APK (28-11):** no se genera un APK por historia; solo cuando el responsable lo pida (ver DECISIONES).

---
## 0.1 Registro acumulado de despliegue (bloques C y B, sin desplegar)
**Bloque B (29-11): 11 commits locales `8c525ec`…`9075f48`, sin push.** Revocación HU34 aplicada también a las subidas (permiso del responsable revalidado en Storage Rules contra su `store_managers`). Pendientes de mantenimiento para la auditoría general: limpieza controlada de evidencias abandonadas (permisos vencidos no consumidos; dry-run previo), reutilizar `JpegEncoder` en pantallas comerciales, política de retención de conversaciones, concesión IAM de Storage Rules, verificación en Cloud de la eliminación de tokens de descarga (el emulador no la soporta) y estabilidad de `orderHttp.emulator` en Windows (ECONNRESET y carrera con el notificador, intermitentes y previos). Detalle del bloque: foodApi (valoraciones, incidencias, permisos de subida, evidencia admin, chat); riderApi (procesamiento de eventos: incidencia DELIVERY_FAILED y ciclo del chat); Firestore Rules (`delivery_chats` lectura del comprador); Storage Rules (`incident_evidence/{uid}/{orderId}/{permitId}/{1-3}` con `firestore.get` del permiso); índice `incidents(status, createdAt)` de grupo de colección; variable `CHASKI_DELIVERY_CHAT` **sin definir** en producción. **IAM:** las reglas de Storage que consultan Firestore requieren que el agente de servicio de Storage tenga `roles/firebaserules.firestoreServiceAgent`; Firebase CLI lo solicita en el primer `deploy --only storage` (confirmar la concesión con autorización; no se modificó). newOrderNotifier sin cambios.

Política (28-11): se acumula en local hasta completar las funcionalidades independientes (incluida HU27); un despliegue anticipado solo con justificación y autorización.
| Recurso | Cambio | Compatibilidad | Pruebas Cloud pendientes |
|---|---|---|---|
| foodApi | `GET /api/v1/commercial/dashboard?view=sales\|operations\|products` (`contractVersion:2`); sin `view` sigue v1 | El APK instalado usa v1 sin cambios | Las 3 vistas con un propietario y un responsable reales |
| riderApi | `pickedUpAt` al aplicar `PICKED_UP` (aditivo; sin migración) | Contrato Rider sin cambios | Primer recojo real |
| Índices / reglas | Ninguno nuevo (se reutilizan `businessId+createdAt`, `businessId+completedAt`; categorías por `businessId`) | — | — |
| foodApi | `POST /api/v1/admin/business-suspensions` (D-C9); `ASSIGN`/`REVOKE` con continuidad D-C10 (409 `STORE_ORDERS_NEED_MANAGER`) | APK actual: la suspensión directa queda bloqueada al publicar reglas; el APK nuevo usa foodApi | Suspensión y retiro reales con datos autorizados |
| Reglas Firestore | `businessDecision` sin APPROVED→SUSPENDED desde el cliente (D-C9) | Publicar **después** de foodApi y con el APK nuevo distribuido | Comparar con las publicadas antes de desplegar |
| Dependencias Android | Vico 2.3.0 (D2) | Sin cambios de toolchain | — |
**Transición completa (no solo Functions):** 1) publicar foodApi (y riderApi para `pickedUpAt`); 2) generar y validar el APK cuando el responsable lo pida; 3) recién entonces publicar las reglas que bloquean la suspensión directa del cliente. foodApi incluye además la revocación urgente D-C10. Commits del código pendiente de despliegue: `036033b`…`dd4a3c7`. Recuperación: foodapi-00021-gif, riderapi-00009-seb y las reglas publicadas actuales.

## 0.2 Bloque D (HU30/HU31) — estado local, sin commits

> **Cierre del bloque D (28-11, local, sin commit):** HU30 y HU31 implementadas con interfaz (diseños IhJBP y b6Uth aprobados) en 10 commits locales 8b7cfa5..2872702, sin push, cada árbol validado. JVM 740/740; `assembleDebug` y androidTest compilan; `Migration3To4Test` y `SyncWorkersTest` NO ejecutados (sin AVD). Validación manual offline/reconexión pendiente.
- Implementado: privacidad local (D-D2/D-D4), Room v4 + `offer_cache`, WorkManager con 4 workers, recuperación de compras, revocación y registro FCM, `operationId` estables (HU04/HU20).
- Pendiente: integración visual de la caché (Inicio, Buscar, detalle) y estados de recuperación en checkout, tras aprobar Pencil `IhJBP`/`b6Uth`; ejecución de androidTest (`Migration3To4Test`, `SyncWorkersTest`) en un AVD.
- Sin cambios de backend, reglas ni índices.

## Antecedentes históricos (no vigentes; se conservan como evidencia)

**Actualización — 27-11-2026 (cierre del piloto E6 y replanificación):** el piloto `pilot:burger-este` se **ejecutó** el 22/23-11 con el pedido `32281a64…aea7e`. Los 5 eventos de Rider se aceptaron (un primer ARRIVED_AT_MERCHANT recibió 422 y Rider lo corrigió y reenvió), el PIN se verificó al primer intento, hubo PICKED_UP y COMPLETED_SUCCESSFULLY, y el cobro `CASH` fue de 5082 céntimos, igual al total, con el pago en `PAID`. **El flujo principal de HU21/HU22 está validado en CONECTADO.** Quedan pendientes, solo manualmente con Rider: PIN incorrecto, bloqueo y desbloqueo, liberación y reasignación, entrega fallida, discrepancia de cobro y tracking (Rider no envió ningún `PUT …/tracking`; el polling observado fue de ≈23 s frente a los 15 s acordados). Cloud: `foodapi-00017-soc` y `riderapi-00006-vex`, ambas en `pilot:burger-este`; GENERAL no está activado. Excepto este párrafo, las menciones anteriores de «E6 no ejecutada» son históricas. Están vigentes:
- **Responsabilidades:** Rodrigo — HU29, HU32 y HU33 (IA y micrófono); Dante — el resto de funcionalidades; Jan Max — publicación (EN04).
- **APK:** no se mantiene compatibilidad con APK antiguos de Food; sí con el contrato Food–Rider `/integration/v1`.
- **Datos Firebase:** son de prueba. Reglas de limpieza en [DECISIONES §Limpieza de datos](DECISIONES.md). Dry-run L1–L4 preparado (152 documentos y 4 archivos de Storage, sin ejecutar) en `docs/BLOQUE2_LIMPIEZA_GENERAL_BACKLOG_2026-11-27.md` (local).
- **Criterios académicos con brecha:** CE07 (WorkManager), CE09 (hay 1 dashboard con 3 gráficos y se requieren 3 dashboards), CE10 (micrófono; GPS y cámara implementados), CE11 (IA); CE06 pasa a «Cumple (implementación)» por confirmación docente del 29-11 y CE12 (Play).
- **Limpieza L1–L4 EJECUTADA (27-11):** manifiesto `d4eba611…4141`, 152 documentos Firestore y 4 archivos de Storage borrados con precondiciones y respaldo persistente fuera del repositorio. Authentication 10/10 intacta. Quedan 4 negocios, 3 locales, 10 perfiles y 8 pedidos históricos; 0 pedidos activos. **GENERAL ACTIVADO (27-11)** tras confirmar el aviso a Ángel: `foodapi-00018-jid` y `riderapi-00007-fud`, 100 % del tráfico, ambas con `CHASKI_RIDER_ACTIVATION=general`; invocador sin cambios; recuperación a 00017-soc/00006-vex (pilot). HU21/HU22 «En progreso» (aprobado): flujo principal validado y excepciones manuales en la prueba integral. HU34: exclusividad entre negocios verificada, sin brecha.
- **Retirada de la simulación (27-11, LOCAL, sin commit ni despliegue):** se eliminan las rutas `simulate-pickup`, `simulate-arrival`, `simulate-payment` y `confirm-received` (ahora 404), `FoodDeliverySimulationService`, `SimulatedPayment*` y `simulationStage` de la bandeja del local. En Android se quitan los botones, las llamadas, los resultados y el estado `paying`. Se conservan, solo para lectura, los históricos (`paymentSimulation`/`fulfillmentSimulation.outcome`) y el laboratorio LOCAL de eventos Rider (`hu23Simulation`). Pruebas: Functions 188/188 y emulador 230/230 (el seed del marketplace, con el emulador de Storage); JVM 678/678; androidTest compilado (no ejecutado); `assembleDebug` CONECTADO OK. **Desplegado solo foodApi → `foodapi-00019-yex`** (GENERAL; riderApi 00007-fud y newOrderNotifier no dependen de los módulos cambiados); las 4 rutas responden 404 en Cloud. Sin commit. Manifiesto F3 de pedidos históricos simulados (2 pedidos, 30 documentos, `780776ec…fd6d`) preparado, sin ejecutar.
- **28-11:** F3 ejecutada (2 pedidos simulados, 30 documentos; Auth 10/10). Compatibilidad histórica de la simulación retirada y desplegada: **foodapi-00020-qaf / riderapi-00008-vuy** (GENERAL). GPS del piloto: 0 PUT tracking en los logs (ninguna evidencia de tracking recibido en Food). HU23/HU24 en local, sin desplegar: `storeLocation`/`destinationLocation` en el tracking del comprador y aviso `RIDER_ARRIVED`. Functions 189/189, emulador 229/229, JVM OK. Interfaz de HU23 pendiente del diseño en Pencil.
- **28-11 (tarde):** diseños HU23 en Pencil creados (frames `K2ZHqj`, `IAP6k`, `xV1wz`, `goOF8`), **pendientes de aprobación visual**. El commit aislado de retirada de simulación está preparado y validado en un worktree (Functions 188/188; emulador 228/229, con el fallo intermitente conocido de `orderHttp` «parallel identical»; JVM 678/678; `assembleDebug` OK), sin ejecutar.
- **Pendientes con Rider:** centralizados en `docs/PENDIENTES_INTEGRACION_RIDER.md` (local).

**Actualización Cloud — 14-11-2026:** se publicó únicamente `foodApi` desde el commit `de669af` (incluye `f81533a`, HU18/HU19) en `chaski-food-9adba`, revisión `foodapi-00011-tot` (`ACTIVE`, 100 % del tráfico; retorno: `foodapi-00010-wuf`). Primera compilación Cloud con npm (`package-lock.json`); Cloud Build `SUCCESS`. Configuración, secreto `HEIGIT_API_KEY` v1 e IAM sin cambios; `riderApi` y `newOrderNotifier` no se desplegaron. El código publicado coincide byte a byte con `de669af`; sin errores en registros tras el arranque.
**Actualización Cloud — 14-11-2026 (HU20):** se publicó únicamente `foodApi` desde el commit `1be7a39` (rediseño HU20), revisión `foodapi-00012-net` (100 % del tráfico; retorno: `foodapi-00011-tot`). `riderApi` y `newOrderNotifier` no se desplegaron. Dante validó manualmente HU20 en Android CONECTADO.


**Actualización Cloud — 09-11-2026:** se publicó únicamente `foodApi` en `chaski-food-9adba`, revisión Cloud Run `foodapi-00010-wuf` (`ACTIVE`, 100 % del tráfico). La aceptación conserva `PREPARING`; marcar listo ya no exige pago anticipado. Food registra recojo y llegada mediante simulación, y el comprador confirma recepción y efectivo simulado. El recorrido nuevo pasó una prueba HTTP con Auth, Firestore y Functions Emulator; falta validarlo completo en los teléfonos y comprobar los avisos FCM reales. El contrato vigente de `riderApi` sigue exigiendo pago anticipado y necesita coordinación con Chaski Rider para una integración real. Revisión anterior para retorno: `foodapi-00009-loc`.

**Actualización Cloud — 08-11-2026:** se publicó exclusivamente `foodApi` del commit `f989166` en `chaski-food-9adba`, región `southamerica-west1`, con autorización del usuario. Firebase informó `Successful update operation` y `Deploy complete`. La ruta `GET /api/v1/me/orders/{orderId}/tracking` pasó de `404 NOT_FOUND` a `401 AUTHENTICATION_REQUIRED` en una consulta anónima de comprobación: existe y exige sesión. Falta la prueba autenticada del pedido en el celular. `riderApi`, reglas e índices no se desplegaron en esta operación. Antes de publicar se aprobaron nuevamente 150 unitarias y 31 pruebas de integración LOCAL con Node 22.23.4; queda resuelta la limitación de runtime indicada en la evidencia anterior. Registro local: `functions/.artifacts/hu23-foodapi-deploy.log`.

Última revisión de HU24: **08-11-2026**. Rama de trabajo local: `feat/hu24-notificaciones`, basada en HU23. HU24 no tiene commit, push ni despliegue. Cómo funciona: [ARCHITECTURE](ARCHITECTURE.md). Cómo trabajar: [GUIA_DESARROLLO](GUIA_DESARROLLO.md).

Vocabulario: **implementado** = código integrado; **verificado** = hay evidencia de ejecución; **validado en Cloud** = probado con el APK CONECTADO contra `chaski-food-9adba`. Una pantalla o un commit no cierran una historia por sí solos.

## H1. Estado por historia (histórico al 27-11-2026; sustituido por §0)

| Historias | Estado | Notas |
|---|---|---|
| EN01–EN02 base y Design System | Implementado | Feature-first, MVVM, Hilt, Compose/Material 3, `ChaskiTheme`. |
| HU01–HU03 identidad | Implementado; verificado en Cloud en los recorridos de HU34/HU16 | Correo, Google, recuperación, vinculación de teléfono a sesión existente, perfil `users/{uid}`, cierre de sesión central con marca durable. |
| HU04 direcciones | Implementado y verificado | Copia por valor en el pedido ya implementada por HU16. |
| HU05–HU11 negocios, locales, responsables, horarios, catálogo | Implementado | Desde HU34 registro, aprobación y asignación pasan por foodApi. HU07 limita la suspensión general a 8 locales activos. |
| HU12–HU13 descubrimiento y búsqueda | Implementado | Conviven componentes de demostración (`FakeDiscoverRepository`). |
| HU14 carrito | Implementado, probado y aceptado | Room por UID; sin reserva de precio/stock. Ajuste aprobado en HU17: «Agregar al carrito» vuelve al catálogo del local con aviso «Ver carrito»; botón «Continuar». |
| **HU15** revisión de compra | **Validado en Cloud; cambio local pendiente de publicar** | Elegibilidad y cotización vial HeiGIT. En el c?digo integrado: tarifa `lima-driving-car-v2` a S/0.90 por km vial, pedido mínimo S/25 y propina opcional separada. |
| **HU16** confirmar pedido | **Validado en Cloud (31-10)** | Pedido idempotente, outbox, `newOrderNotifier` con FCM real y bandeja del responsable. Pedido de prueba `PENDING_CONFIRMATION`, evento `SENT`. |
| **HU34** acceso según permisos | **Validado en Cloud** | Coordinador comercial en foodApi, índice privado, reglas publicadas, vinculación VERIFIED, cliente implícito, lease renovable y paneles con cierre de sesión. Comprador, propietario, responsable y administrador comprobados. |
| **HU17** pedidos propios | **Completada y validada en Cloud (31-10)** | Lista En curso/Historial, detalle histórico, «Mis compras» en Cuenta (propietario/responsable) y «Ver mi pedido» en Checkout. Índice y `foodApi` (`foodapi-00003-vab`) publicados. |
| **HU18** cancelar pedido | **Implementada; publicada y validada en CONECTADO** | Botón, confirmación y bloqueo desde `PREPARING` comprobados manualmente (01-11); cancelación real validada en CONECTADO con foodApi publicada. 14-11: la prueba de emulador fallaba por un fixture sin `paymentStatus` (contrato del detalle desde el pago en efectivo); fixture corregido sin cambiar la lógica del backend. Cancelación (incl. 401 y `REJECTED`) y regresiones HU17/HU19 pasan en LOCAL. El detalle de pedidos cancelados o rechazados muestra «Sin cobro: el pedido no se entregó» (pruebas JVM); pendiente revisarlo visualmente en dispositivo. |
| **HU19** recibir y responder | **Implementada, publicada (`foodapi-00011-tot`) y validada en CONECTADO** | Solo el responsable VERIFIED asignado al local acepta (`PENDING_CONFIRMATION → PREPARING`, estimación 5–180 min) o rechaza con motivo; «Otro» exige explicación. Suspensión: consulta y rechazo permitidos, aceptación bloqueada (423). Aceptar y rechazar crean el aviso al comprador en la misma transacción (HU24). El comprador ve en el detalle el motivo del rechazo y, en «Otro», la explicación. **Pruebas (14-11):** Functions 160/160; emulador 78/78 (incluye autorización de propietario y de otro local, idempotencia, 409 tras aceptar, local no `ACTIVE`, motivo para el comprador y pedidos antiguos sin motivo); JVM 628/628. **Validación manual de Dante (CONECTADO):** rechazo desde el local y motivo visible en el historial del comprador. No consta revisión manual en CONECTADO del caso «Otro» (cubierto por pruebas LOCAL y preview) ni la recepción FCM del aviso en el dispositivo del comprador. |
| **HU20** gestionar tiempo de preparación | **Implementada, publicada (`foodapi-00012-net`) y validada en CONECTADO — cerrada funcionalmente** | Rediseño aprobado el 14-11: el responsable **amplía** el plazo en `PREPARING` (+5–60 min por operación, sin tope, idempotente por `operationId`, control por `estimateRevision`) mediante `POST …/preparation-extensions`; el `PUT …/preparation-estimate` anterior se retiró. **Pruebas (LOCAL, commit `1be7a39`):** Functions 162/162, emulador 83/83 (incluye reintentos, concurrencia, hora vencida, historial antiguo, suspensión y endpoint retirado), JVM 642/642, `assembleDebug` LOCAL; flujo HTTP del laboratorio `hu20` comprobado; instrumentadas compiladas, **no ejecutadas**. Previews revisadas y aprobadas por Dante. **Cloud:** `foodApi` desplegada desde `1be7a39` como `foodapi-00012-net` (100 % del tráfico; retorno: `foodapi-00011-tot`). **Validación manual de Dante (Android CONECTADO, 14-11):** primera y segunda ampliación sucesivas correctas; responsable y comprador ven la hora estimada actualizada. No consta revisión manual del reintento sin red ni recepción FCM en el dispositivo del comprador (cubiertos por pruebas LOCAL). |
| **HU21** finalizar preparación y validar recojo | **Parcialmente implementada: HU21-A («Pedido listo») implementada, probada en LOCAL y validada en CONECTADO; HU21-B (validación del recojo) pendiente** | El responsable VERIFIED asignado al local marca listo un pedido en `PREPARING` (`POST …/ready-for-pickup`). En los pedidos actuales en efectivo, `paymentStatus=PENDING` **no** impide pasar a `READY_FOR_PICKUP`; foodApi genera el código de 4 dígitos (los pedidos antiguos de pago simulado conservan el suyo). En una sola transacción se registran estado, `readyAt`, `readyByUid`, código, `status_history/ready_for_pickup` y el aviso `ORDER_READY_FOR_PICKUP`; el reintento devuelve `UNCHANGED` con el mismo código. **Pruebas LOCAL (14-11):** Functions 162/162; 6 pruebas de emulador HU21-A nuevas (autorización, transacción, idempotencia, concurrencia, historial, aviso, suspensión, estados inválidos y datos antiguos); las 7 baterías de emulador de pedidos 112/112. La batería completa del emulador quedó en 191/197 por causas de entorno y pruebas desactualizadas; resuelto en D1 (ver §3). **Validación manual de Dante (Android CONECTADO, APK `1be7a39` + `foodapi-00012-net`, 14-11):** el responsable marcó listo un pedido en preparación (`PREPARING → READY_FOR_PICKUP`); salió de «En preparación» y apareció en «Listos» como «Listo para recoger»; el comprador vio el mismo estado y el seguimiento mostró «Buscando repartidor» con la ubicación disponible tras el recojo (texto de la interfaz: no existe aún una búsqueda logística real con Chaski Rider). No se pulsó «Pedido recogido» ni se validó un recojo físico o una asignación de Rider. **Pendiente (HU21-B):** validación efectiva del código de recojo y su coordinación con `PICKED_UP` de Rider; el botón «Pedido recogido» es una simulación temporal de Food. |
| **HU22** solicitar servicio de reparto | `riderApi` desplegada; conexión real pendiente | `riderApi` privada expone pedidos listos, código estable, asignación/liberación, fases y tracking con idempotencia. Servicio ACTIVE; cuenta Rider con `run.invoker` únicamente sobre `riderapi` y acceso anónimo denegado (08-11). Falta invocación autenticada desde Rider y validar el intercambio con un pedido listo. Contrato: [API_CHASKI_RIDER.md](API_CHASKI_RIDER.md). |
| **HU23** seguimiento de la entrega | Implementada en rama; publicación parcial | Seguimiento del comprador con mapa tras recojo y ETA opcional. `foodApi` se publicó con autorización; falta el contrato final de ETA de Rider, prueba con Rider real y validación visual en dispositivo. |
| **HU24** notificaciones del pedido | Implementada localmente; validación pendiente | Conserva aviso `NEW_ORDER` al responsable. Outbox transaccional para aceptación, rechazo, listo, Rider asignado, recojo y entrega exitosa/no exitosa; FCM mínimo dirigido al comprador. Android abre el detalle y solicita el estado vigente a foodApi. Falta despliegue y prueba real de FCM en dispositivo. |
| HU25–HU33, EN04 | No iniciadas | Release sin configurar. |

HU34 no figura en la planificación original del curso: es una historia acordada por el equipo (sus decisiones vigentes están en [DECISIONES](DECISIONES.md)).

## H2. Estado de Firebase Cloud (31-10-2026; histórico)
- **Functions:** `foodApi` (revisión `foodapi-00003-vab`, 31-10, con las rutas HU17; punto de retorno `foodapi-00002-naj`) y `newOrderNotifier` ACTIVE en `southamerica-west1`, trigger Eventarc sobre `order_events/{eventId}`, secreto `HEIGIT_API_KEY` habilitado. **`checkoutApi` eliminada.**
- **Reglas:** las de `firestore.rules` (publicadas el 31-10, idénticas al repositorio). **Índices:** los 3 de `firestore.indexes.json` en READY; el de HU17 (`food_orders` `buyerUid ASC, createdAt DESC, __name__ DESC`) se publicó el 31-10 sin alterar los 2 anteriores.
- **Datos comerciales:** limpieza L1/L2 hecha; solo queda **CevicheVictory** como negocio de prueba (aprobado, 2 locales, 1 categoría, 2 productos, 4 precios), con un responsable VERIFIED y un dispositivo registrado. Hay **tres pedidos de prueba** `PENDING_CONFIRMATION` (útiles para HU19): el de HU16 y **dos creados a propósito** al validar Checkout de HU17 el 31-10, cada uno con su evento. `users` y Authentication no se tocaron.
- Publicación (30–31-10): limpieza de datos ficticios (L1/L2), despliegue de funciones (D), registro y aprobación de negocio (E1), asignación y vinculación de responsable (E2), reglas (G) y pedido completo con aviso (F), cada fase con autorización. El detalle por fases queda en el registro histórico local de Dante.

## 3. Evidencia por fecha (histórica; el estado vigente está en §0)
Verificación HU24 en esta rama (08-11-2026): Functions compila; **150/150** pruebas unitarias y verificación del paquete Cloud aprobadas. Auth/Firestore/Functions Emulator con datos sintéticos: **49/49** pruebas de notificaciones, bandeja, decisiones, listo y Rider aprobadas en dos lotes (22 y 27). Android CONECTADO: APK Debug generado y **618/618** pruebas JVM aprobadas. `git diff --check` sin errores. El transporte real FCM, la pulsación del aviso en un dispositivo y los flujos Rider reales requieren validación posterior al despliegue autorizado. No se desplegó código HU24 ni se hizo commit o push; la concesión IAM de Rider fue una operación Cloud posterior y separada.

Verificación HU23 sobre el código de esta rama (08-11-2026): Functions compila y pasa **150/150 unitarias**; **31/31 pruebas de integración** en Auth/Firestore/Functions Emulator (seguimiento HU23, consultas del comprador y bandeja del local), incluido el CLI de simulación. Paquete Cloud verificado: excluye tests y laboratorio. Android genera APK y APK de pruebas; pruebas JVM aprobadas. La ejecución instrumentada y revisión visual del mapa quedan pendientes: ADB no reportó dispositivo ni AVD conectado. Host de backend Node **24.13.1**; runtime declarado **22**, pendiente de repetir en esa versión antes de publicar. No se consultó ni modificó Cloud.

Se corrigió también el doble de prueba de `StoreOrdersScreenTest`, que carecía de `markReady` de HU21 e impedía compilar androidTest. El detalle Android ahora admite la estimación de preparación durante `READY_FOR_PICKUP`, como ya devuelve foodApi. Los resultados de abajo conservan su alcance y fecha originales, no prueban por sí solos el código HU23.

| Alcance | Resultado |
|---|---|
| JVM Android (código `0685d67`) | 574/574 |
| Functions + reglas en Firebase Emulator | 153/153 (incluye 11 de reglas comerciales) |
| Reglas publicadas (API de prueba de reglas) | 17/17 permitidos/denegados esperados |
| HU17 (código `66e2d6c`, LOCAL) | Functions unitarias 126/126; emulador HU16/HU17 58/58; JVM 590/590+; instrumentadas de Pedidos, Checkout, Carrito y Oferta 31/31; E2E LOCAL HU16+HU17 (respuesta perdida, recuperación, «Ver mi pedido», lista y detalle con datos reales); revisión manual de Dante en AVD aprobada |
| HU17 en Cloud (APK CONECTADO, 31-10) | **Validación manual de Dante:** regresión de la bandeja HU16 y navegación comercial; cliente (En curso, Historial, detalle, productos, importes, actualización); «Mis compras» de propietario y responsable; cambio de sesión, estados vacíos y errores; dos compras reales con «Pedido enviado → Ver mi pedido → Pedidos». **Registros `foodapi-00003-vab`:** 68 peticiones, sin 5xx, `DATA_INCONSISTENT` ni `UNKNOWN_ORDER_STATUS` (los 401 son pruebas sin token). El aislamiento por UID con ID ajeno solo se probó automáticamente en LOCAL; en Cloud se comprobó visualmente al cambiar de cuenta. |
| D1 base HU15–HU20 (15-11, LOCAL, árbol `1be7a39` + cambios locales) | Functions 162/162. Emulador completo en secuencia (`demo-chaski-hu15`, `CHASKI_ROUTE_FIXTURE=enabled`, `.secret.local` ficticio): **197/197** en la tercera ejecución. Causas de los 6 fallos anteriores: faltaba el fixture de rutas (503 de cotización); expectativas de la tarifa anterior (300/371 céntimos y `lima-driving-car-v1`, actualizadas a 113/165 y `v2`); fixture del panel sin `paymentStatus:"PAID"`. Sin cambios de producción. Las dos ejecuciones previas tuvieron una caída intermitente distinta de `node.exe` en Windows (código `0xC0000409`, Node 24.15.0) al lanzar un proceso hijo (`storeEligibilityHttp` y el simulador de `buyerTrackingHttp`); los dos archivos pasan aislados o en la ejecución siguiente. **Pendiente:** HeiGIT real y validación CONECTADO de HU15 (mínimo S/25, tarifa, propina); JVM e instrumentadas no se ejecutaron en D1. |
| E1.1 proyección segura de `riderApi` (15-11, LOCAL, sin commit) | `projectRiderOrder(data, view)` con vista `LIST` o `DETAIL`: sin `customer.id`; `pickupCode` nunca en el listado y en el detalle solo con `READY_FOR_PICKUP` y asignación vigente; `payment` con `amountToCollectMinor` (0 en el prepago simulado antiguo); `readyAt`, `dispatch` y `tracking` normalizados a ISO y sin campos técnicos. La elegibilidad sigue limitada al prepago antiguo (E1.2 pendiente). Functions 165/165; emulador completo en secuencia **200/200** (3 pruebas HTTP nuevas en `riderApiProjection.emulator.ts`). **No desplegado:** `riderapi-00001-xeg` mantiene el contrato anterior. |
| E1.2 elegibilidad contra entrega (15-11, LOCAL, sin commit) | `riderPaymentEligibility` única (prepago antiguo o `CASH_ON_DELIVERY` + `PENDING` con código), compartida por la proyección y los eventos. En efectivo se aceptan asignación, llegada al local y liberación; recojo, llegada al cliente y finalización responden `409 ORDER_NOT_READY` (bloqueo temporal hasta E2/E4) sin consumir la secuencia. Se conservan doble asignación, idempotencia, secuencia y asignación obsoleta. Functions 167/167; emulador completo **203/203** (3 pruebas HTTP nuevas). **No desplegado.** |
| E1.3 paginación de `riderApi` (15-11, LOCAL, sin commit) | Listado ordenado por `readyAt` y `__name__`, con cursor por valores exactos (segundos, nanosegundos y `orderId`), elegibilidad antes de llenar la página, tope de 200 documentos examinados y página vacía con cursor. Índice compuesto en `firestore.indexes.json`, **no desplegado**. Solo `markReady` escribe `READY_FOR_PICKUP`, y lo hace junto con `readyAt`; los pedidos sin `readyAt` quedan fuera del listado. **Pendiente antes de E6:** consulta autorizada de solo lectura en Cloud de pedidos elegibles sin `readyAt` (no comprobado). Functions 168/168; emulador completo **206/206**: recorrido de más de 270 documentos con `limit` 50 y 7, sin duplicados ni omisiones, con orden exacto, `readyAt` iguales y dentro del mismo milisegundo, más de 200 no elegibles, liberación y reasignación, y cursores inválidos. Garantía sobre un conjunto estable; con cambios concurrentes, Rider repite la pasada completa. |
| E2 seguridad del recojo (15-11, LOCAL, sin commit) | **Implementado:** política `pickupSecurityPolicy` (ciclo, 5 fallos con bloqueo, verificación por asignación, desbloqueo); verificación del responsable con idempotencia por `operationId` e intentos persistidos sin el código; `PICKED_UP` condicionado a la verificación vigente (también en el prepago antiguo); liberación que invalida la verificación; pedidos bloqueados fuera del listado y no asignables; listado y desbloqueo administrativo (claim `admin`, motivo obligatorio, PIN nuevo, ciclo + 1, auditoría); la bandeja añade `pickup` para E3. **Pruebas:** Functions 173/173; emulador completo **210/210** (4 recorridos HTTP E2 nuevos; fixtures de HU23/E1 adaptados con `hu23Verification`; acción `verify` en el laboratorio). **Transitorio:** el responsable todavía recibe el PIN (APK actual). **Pendiente:** E3 (interfaces del responsable y del administrador), E4 (cobro) y bloquear la simulación ante pedidos bloqueados o gestionados por Rider. **No desplegado.** |
| E3 Android de la verificación del recojo (15-11, LOCAL, sin commit) | Diseño HU21 aprobado en Pencil e implementado en Compose. **Responsable:** el dominio ya no conserva ni exige `pickupCode`; bandeja con repartidor (nombre, vehículo y placa), «Verificar código del repartidor» (hoja inferior, campo único de 4 dígitos), intentos restantes, verificado (snackbar más tarjeta), bloqueado, aviso de repartidor cambiado y «Recogido · confirmado por Chaski Rider»; `operationId` nuevo por código y el mismo en el reintento tras error de conexión; las simulaciones se ocultan en pedidos con repartidor asignado (solo en la UI). **Administración:** Cuenta → «Incidencias de recojo» (claim `admin`), listado, vacío, detalle, motivo recortado de 5–200, confirmación, resultado sin PIN y errores separados. **Pruebas:** JVM 657/657 (15 nuevas), `assembleDebug` LOCAL y `compileDebugAndroidTestKotlin` correctos. **Instrumentadas no ejecutadas:** el AVD `Pixel_7` no completó el arranque en 5 minutos y no hay teléfono conectado; tampoco se recorrió la app con el laboratorio HU23. **Pendiente:** E5 retirar `pickupCode` de las respuestas al responsable (bandeja y `markReady`) una vez desplegado este APK; añadir `paymentStatus` a la proyección del responsable para mostrar «Por cobrar contra entrega» sin afirmarlo en pedidos ya pagados (decisión pendiente). |
| E4 finalización y cobro contra entrega (15-11, LOCAL, sin commit) | `parseRiderEvent` y `decideCollection` (`collection` obligatoria o prohibida, métodos `CASH`/`YAPE`/`PLIN`, importe esperado = total de Food). `COMPLETED_*` en una sola transacción (estado, resultado, pago, `payment_history`, `rider_events` con el resultado para repetirlo y aviso del outbox). Cobro exacto → `PAID`; distinto → `PENDING` más `collectionReview` `OPEN`; fallida → sin cobro; una fallida con dinero → 422; prepago antiguo con `collection:null`. Proyecciones aditivas: el responsable recibe `paymentStatus` y `amountToCollectMinor`; el comprador, `paymentSource` y `paymentReview`; el detalle de Rider, `collectionStatus` y `collectionReview`. Panel HU28: la discrepancia no cuenta como venta ni da error; los datos corruptos siguen dando 503. Android: «Por cobrar contra entrega: S/ X», «Pago registrado», «Pago registrado contra entrega», «Pago en revisión», «Sin cobro: la entrega no se completó». **Pruebas:** Functions 175/175; emulador completo **217/217** (7 pruebas E4 más el panel); JVM 659/659; `assembleDebug` LOCAL y androidTest compilados. **Instrumentadas no ejecutadas** (sin un AVD funcional). **Conciliación pendiente** (ver DECISIONES). **No desplegado.** |
| E6 / G7-B verificación del llamador en riderApi (16-11) | **LOCAL (`0db8d81`):**
- `riderCaller.ts` con `google-auth-library` 11.3.4 (firma, expiración, emisor, audiencia exacta `https://riderapi-u65lcqarqa-tl.a.run.app`, `email = RIDER_INVOKER` y `email_verified`); rechaza `X-Serverless-Authorization`; `403 CALLER_NOT_ALLOWED`;
- Functions 190/190 (incluye criptografía RS256 real con una clave de prueba) y emulador acotado 71/71.

**[CLOUD]** Despliegue de riderApi **ejecutado manualmente por el responsable** (el clasificador bloqueó el comando automático):
- **`riderapi-00004-moq`** (05:22 UTC, posterior a `0db8d81`): ACTIVE, nodejs22, `southamerica-west1`, 100 % del tráfico;
- invocador directo = **solo** la cuenta de Rider; sin `allUsers`;
- IAM de proyecto, foodApi (`foodapi-00013-hij`), newOrderNotifier (`newordernotifier-00003-gef`) y los 6 índices sin cambios;
- `CHASKI_RIDER_ACTIVATION` y `CHASKI_ROUTE_FIXTURE` ausentes;
- registros sin ERROR.

**HTTP:** sin token → 403 de Cloud Run; con el ID token del CLI → 401 de Cloud Run por audiencia, así que **ninguna petición llegó al código**.

**PENDIENTE:**
- la respuesta real de la aplicación: `CALLER_NOT_ALLOWED` para una identidad no Rider (Cloud Shell con un token de propietario de audiencia correcta) y el 200 de la cuenta de Rider;
- el listado vacío y el 404 en modo DISABLED con la cuenta de Rider (G6);
- que `Authorization` llegue firmado al contenedor. |
| E6 / G7-A invocador persistente de Rider (16-11) | **Código (`6d8dd56`, LOCAL):** `RIDER_INVOKER` (`riderActivation.ts`) y `riderApi` con `invoker: RIDER_INVOKER` en lugar de `"private"`. Prueba del manifiesto `functionsManifest.test.ts`: invocador = `[RIDER_INVOKER]`, foodApi `public`, newOrderNotifier sin invocador. Functions 186/186, emulador acotado 27/27, Node 22.

**[CLOUD] Desplegado y verificado:**
- `deploy --only functions:food-local:riderApi` → `riderapi-00002-win` → **`riderapi-00003-tew`** (ACTIVE, nodejs22, `southamerica-west1`, mismas URLs, 100 % del tráfico);
- **política directa del servicio = solo `serviceAccount:chaski-food-client@chaski-rider.iam.gserviceaccount.com`** (sin la cuenta personal ni `allUsers`);
- `CHASKI_RIDER_ACTIVATION` y `CHASKI_ROUTE_FIXTURE` ausentes (DISABLED);
- sin cambios en foodApi (`foodapi-00013-hij`), newOrderNotifier (`newordernotifier-00003-gef`), los 6 índices y el IAM del proyecto.

**Pruebas HTTP:** sin token → 403 de Cloud Run. **PENDIENTE:** el listado vacío y el 404 en modo DISABLED con un ID token de audiencia correcta (sin gcloud no hay forma segura); la prueba definitiva con la cuenta de Rider queda para **G6**.

**Acceso efectivo:** Rider **no es el único** principal: siguen el `run.invoker` heredado de la cuenta de cómputo (del que depende Eventarc de `newOrderNotifier`) y `roles/owner` → **G7-B**. |
| E6 / G5 despliegue de foodApi y riderApi (16-11) | **[CLOUD] DESPLEGADO; verificación parcial.**
- **Commit documental previo:** `9a000c1` (código = `9cd6336`).
- **Despliegue:** `deploy --only functions:food-local:foodApi,functions:food-local:riderApi` con Node 22.23.5, sin `--force`; Cloud Build terminó sin errores (el aviso de motor de `@firebase/database*` no bloqueó).
- **Revisiones:** `foodapi-00012-net` → **`foodapi-00013-hij`** y `riderapi-00001-xeg` → **`riderapi-00002-win`**; ambas ACTIVE, nodejs22, `southamerica-west1`, con el 100 % del tráfico. `newOrderNotifier` sin cambios (`newordernotifier-00003-gef`) y los 6 índices READY.
- **Configuración conservada:** `HEIGIT_API_KEY` vinculada a foodApi; misma cuenta de ejecución; `CHASKI_RIDER_ACTIVATION` y `CHASKI_ROUTE_FIXTURE` **ausentes**, así que la integración queda **DISABLED** por código; foodApi sigue con invocador `allUsers`.
- **Cambio de IAM no buscado:** el despliegue aplicó `invoker:"private"` y **vació la política del servicio riderApi**. Se perdieron los `run.invoker` de la cuenta de servicio de Rider y de la cuenta personal. Ahora solo invocan los permisos heredados del proyecto (la cuenta de cómputo y los propietarios). **No se amplió el acceso, pero Rider ya no puede invocar:** hay que restituirlo en G7 con autorización.
- **Pruebas de humo (solo GET):**
  - foodApi sin token → 401 `AUTHENTICATION_REQUIRED` del backend en `/me/orders`, `/admin/collection-reviews` y `/admin/pickup-incidents`;
  - riderApi sin token → 403 de Cloud Run;
  - con el ID token del CLI (cuenta propietaria) → 401 de Cloud Run por audiencia, **no concluyente**: el listado vacío y el 404 en modo DISABLED quedan por verificar por HTTP en G7 con una identidad cuya audiencia sea la URL de riderApi.
- **Registros:** desde el despliegue, sin entradas ERROR (solo los 401 y 403 de las pruebas).
- **Respaldo previo:** revisiones, nombres de variables y secretos, IAM (anotados).
- **No probado:** la app sobre Cloud (el APK no se ha distribuido), la integración con Rider. |
| E6 / G3–G4 publicación y APK CONNECTED (16-11) | **G3 [GitHub]:** push normal de `ramaDante` (`0048935..9cd6336`, 79 commits, avance directo); atribución verificada (sin `Co-authored-by` ni menciones a IA; `9cd6336` aparece con autor y committer `dantequiP`). `main` sigue en `310f58a`; el PR lo crea el responsable.

**G4 [LOCAL], artefacto identificado, no distribuido:**
- `.artifacts/e6/chaski-food-1.1.0-e6-vc2-9cd6336-connected-debug.apk` (fuera de Git), 81 078 677 bytes;
- SHA-256 `fa53246785897da4adde8c0ae9691190a3cd338a16a7dfde7daf25098221f708`;
- `com.chaskifood.app`, versionCode 2, `1.1.0-e6`, commit `9cd6336`;
- `FIREBASE_MODE=CONECTADO`, proyecto `chaski-food-9adba`, foodApi `https://foodapi-u65lcqarqa-tl.a.run.app/api/v1/`, sin host de emulador ni `demo-chaski-hu15`, sin JSON, claves ni secretos dentro;
- firmado con la clave **debug** de esta máquina: un APK anterior firmado en otro equipo obliga a desinstalarlo primero.

**G5 (preparado, no ejecutado):** procedimiento en [PREPARACION_E6 §11](PREPARACION_E6.md).

**Rider [APROBADO]:** la coordinación con Ángel se pospone hasta que Food esté listo (después de G5 y de la verificación); su confirmación sigue siendo obligatoria antes del piloto. |
| E6 / G2 índice y preparación de G3/G4/G6 (16-11) | **G2 [CLOUD], completada:**
- comparación previa: los 5 índices publicados coinciden con `firestore.indexes.json` (en dos, el `__name__` final es implícito); sin `fieldOverrides`;
- `firebase deploy --only firestore:indexes` sin `--force`; solo se compilaron las reglas, sin publicarlas;
- índice nuevo `CICAgOi39IkK` `food_orders: status ASC, readyAt ASC, __name__ ASC` → **READY** (04:18 UTC); los 5 anteriores siguen READY (6 en total).

**Pedidos antiguos [APROBADO]:** los 3 `READY_FOR_PICKUP` de prueba se conservan sin cambios. El local `Hiqius…` es solo candidato y se volverá a consultar antes de G8.

**G3 (preparado, no ejecutado):**
- `origin/main` = `310f58a` (comprobado con `ls-remote`), antecesor de `HEAD`;
- el PR `ramaDante`→`main` avanza 13 commits (`83c363e`…`c78b301`) sin conflictos posibles; el push de `ramaDante` también es de avance directo;
- no hay archivos sensibles en el rango;
- commit base para el APK y Functions: el que resulte del cierre de E6 previo a G5 (hoy `c78b301` más los documentos).

**G4 (preparado):**
- APK `assembleDebug -PchaskiFirebaseMode=CONECTADO -PchaskiConnectedProjectId=chaski-food-9adba -PchaskiCheckoutApiBaseUrl=https://foodapi-u65lcqarqa-tl.a.run.app/api/v1/` (URL verificada [CLOUD]) con `app/google-services.json` legítimo y **sin** `app/src/debug/google-services.json`;
- **[APROBADO] Versión E6:** `versionCode=2`, `versionName="1.1.0-e6"` (antes 1 / "1.0"), verificada con `aapt` en el APK LOCAL. El artefacto definitivo de G4 debe generarse desde el commit aprobado y publicado, identificado por versión, commit y SHA-256;
- el APK nuevo tolera el foodApi publicado.

**G6 (preparado):** resumen operativo en CAMBIOS_CONTRATO_RIDER_E6 §4, no enviado.

**Bloqueos de activación [PENDIENTE G7]:** cuenta personal con `run.invoker` en riderApi; `run.invoker` de proyecto para la cuenta de cómputo por defecto; propietarios con `roles/owner`. |
| E6 / G0–G1 entorno y auditoría Cloud de solo lectura (15-11) | **G0 [LOCAL]:** Node 22.23.5 portable (SHA-256 verificado), usado solo por sesión; `npm ci` con Node 22 (re2 nativo); Functions 184/184, emulador acotado 27/27. Aviso: `@firebase/database*` (dependencia de firebase-admin 14.5) declara Node ≥24.12; la instalación en Cloud Build **queda por verificar en G5**.

**G1 [CLOUD], solo lectura, sin cambios:**
- **Funciones:** `foodApi` `foodapi-00012-net`, `riderApi` `riderapi-00001-xeg` (contrato anterior a E1) y `newOrderNotifier` `newordernotifier-00003-gef`; las tres ACTIVE, gen2, nodejs22, `southamerica-west1`.
- **Variables:** `CHASKI_RIDER_ACTIVATION` y `CHASKI_ROUTE_FIXTURE` **ausentes** (sin fixture en producción; al desplegar, la activación queda DISABLED).
- **Invocación:** foodApi `run.invoker = allUsers` (esperado). riderApi `run.invoker` = cuenta de servicio de Rider (`chaski-food-client@chaski-rider`) más **una cuenta personal** (retirar en G7). Además, `run.invoker` **a nivel de proyecto** para la cuenta de cómputo por defecto (se hereda en todos los servicios), y los propietarios del proyecto pueden invocar por `roles/owner`.
- **Índices:** el compuesto `status+readyAt+__name__` **falta** (los 5 publicados están READY); sin exenciones de campos.
- **Pedidos (recuentos exactos por agregación):** 14 en total; 3 `PENDING_CONFIRMATION`, 3 `PREPARING`, 3 `READY_FOR_PICKUP`, 0 `IN_DELIVERY`, 0 revisiones `OPEN`. **Ninguno sin `paymentStatus`** (`IN [PENDING,PAID]` = 14 = total).
- **Los 3 `READY_FOR_PICKUP`:** tienen `readyAt`, código y snapshots válidos, así que serían elegibles para Rider: 2 son prepago simulado antiguo en un mismo local y 1 es efectivo pendiente en otro. Son pedidos de prueba **antiguos** que aparecerían como ofertas al activar el piloto en esos locales. |
| E5.5–E5.6 consolidación y preparación de E6 (15-11, LOCAL, sin commit) | **Regresiones sobre `5edaf91` + E5.5:**
- Functions 184/184;
- emulador completo en secuencia **234/234**. En la primera ejecución falló 1 de 234 («parallel identical HTTP submissions», `orderHttp`) con `socket hang up` del emulador; repetida sola dio 40/40 y la batería completa repetida, 234/234. Es inestabilidad del entorno, no hay cambios en ese código;
- Android JVM 680/680;
- `assembleDebug` LOCAL correcto;
- androidTest **compilado, no ejecutado**;
- Node 24.15 (el proyecto declara 22).

**Nueva prueba:** `riderEndToEnd.emulator.ts`, cobro exacto y discrepancia con conciliación, todo por HTTP desde el aviso de pedido listo hasta el comprador y el panel. La creación del pedido y el backend de Rider están **simulados**; **no** hay integración real con Rider.

**Documentos:** [PREPARACION_E6](PREPARACION_E6.md) (checklist, rollback, IAM, índices, GO/NO-GO, revisión de seguridad), [CAMBIOS_CONTRATO_RIDER_E6](CAMBIOS_CONTRATO_RIDER_E6.md) y [PRUEBAS_E6](PRUEBAS_E6.md).

**Cloud:** nada verificado ni desplegado. |
| E5.4b conciliación en Android (15-11, LOCAL, sin commit) | **Diseños Pencil HU22 / Conc 01–14 aprobados**, incluida la variante inicial 04a. **Admin:** Cuenta → Administración Chaski → «Revisiones de cobro» (ruta `admin_collection_reviews`, solo administrador). Listado con revisiones abiertas y excedentes, vacío, carga, error y aviso si `truncated`. Formulario sin preselección, importes en céntimos (`Long`, sin `Float`/`Double`), evidencia de 5–300 caracteres. Confirmación calculada desde el formulario. Resultados completo, incompleto, con excedente y devuelto. Registro de devolución por el excedente completo. **Idempotencia:** un `operationId` por acción, que se reutiliza al reintentar tras un resultado desconocido; no hay doble envío; al salir de un resultado incierto se recarga la lista antes de permitir otra acción. **Comprador:** «Pago incompleto · saldo pendiente» y «Excedente de S/X pendiente de devolución / devuelto», a partir de `paymentReview` y `paymentExcess`. **Contrato:** el de E5.4a, sin cambios en el backend. **Pruebas:** JVM **680/680** (+21); `assembleDebug` LOCAL correcto; androidTest **solo compilado, no ejecutado**. **Pendiente E6:** pruebas instrumentadas y manuales en dispositivo con Food y Rider conectados. **No desplegado.** |
| E5.4a conciliación de cobros (8d4fda8, LOCAL) | **Rutas de foodApi** (solo administrador): `GET /api/v1/admin/collection-reviews` (revisiones `OPEN` y excedentes `PENDING_REFUND`, sin datos del comprador, 50 por tipo y `truncated`; consultas por igualdad de un campo, sin índice compuesto) y `POST /api/v1/admin/collection-reviews/{orderId}/resolve` con dos acciones: `RESOLVE` (`FULLY_COLLECTED` o `NOT_FULLY_COLLECTED`) y `RECORD_EXCESS_REFUND`. **Transacción** con lecturas antes que escrituras; idempotencia por `operationId` y hash del contenido; auditoría por pedido. **Errores:** `REVIEW_NOT_OPEN`, `REVIEW_NOT_ELIGIBLE`, `EXCESS_NOT_PENDING`, `AMOUNT_OUTCOME_MISMATCH`, `REFUND_AMOUNT_MISMATCH`, `IDEMPOTENCY_CONFLICT`. **Proyecciones:** el comprador recibe `paymentReview` `INCOMPLETE` y `paymentExcess`; Rider recibe `collectionReview` `RESOLVED` (aditivo); panel HU28 actualizado. **Pruebas:** Functions 184/184 (+7 de la política) y emulador completo **232/232**, secuencial y con `CHASKI_RIDER_ACTIVATION=general`. Las 8 nuevas cubren los escenarios A–E, la concurrencia, los permisos, la idempotencia, la declaración original intacta y el panel. **No desplegado. Android sin cambios** (E5.4b pendiente). |
| E5.1–E5.3 seguridad y piloto (15-11, LOCAL, sin commit) | **E5.1:** las simulaciones (recojo, llegada y confirmación) responden `409 RIDER_MANAGED` dentro de la transacción si el pedido tiene eventos de Rider, verificación o bloqueo de PIN, cobro o revisión; iniciar una simulación también se bloquea si el local está en el ámbito de Rider; una configuración inválida → 503. **E5.2:** `pickupCode` retirado de la bandeja y de `markReady` en todos los locales (sin compatibilidad con APKs anteriores a E3). **E5.3:** `CHASKI_RIDER_ACTIVATION` (desactivado, `pilot:<ids>`, `general`); fuera del ámbito no hay ofertas, detalle, eventos ni asignaciones nuevas, salvo las entregas ya iniciadas. **Pruebas:** Functions 177/177; emulador completo **224/224** (con `CHASKI_RIDER_ACTIVATION=general`). Android sin cambios en E5. **No desplegado; ningún parámetro de Cloud modificado.** Pendiente: E5.4 conciliación, pruebas en dispositivo (E6). |
| HU20 rediseño (árbol sobre `de669af`, 14-11, LOCAL) | Functions 162/162; emulador 83/83 (8 casos HU20 nuevos más regresiones HU16–HU19); JVM 642/642; `assembleDebug` LOCAL y `compileDebugAndroidTestKotlin`. Laboratorio `hu20` por HTTP: +10 y +10 suman 20, reintento sin duplicar, vista desactualizada → 409, comprador ve la hora nueva sin datos internos, hora vencida se recalcula desde ahora, `PUT` antiguo → 404. El AVD no arrancó; la revisión visual fue sobre previews. |
| HU20 local (`ramaMax`, 01-11, comportamiento anterior) | JVM de `feature.orders` aprobadas; `compileDebugAndroidTestKotlin` aprobado. Functions compila con Node 22, 136 pruebas unitarias aprobadas y paquete verificado. Se agregaron casos de emulador para actualización, idempotencia, historial, permisos y outbox; la batería completa aún debe ejecutarse. |
| Laboratorio manual HU20 (`ramaMax`, 01-11) | Sembrador LOCAL seguro probado dos veces contra Auth/Firestore Emulator: 4 identidades, negocio, 2 locales, catálogo, responsable VERIFIED y 3 pedidos; 1/1 prueba de idempotencia aprobada. Nunca apunta al proyecto real y se excluye del paquete Cloud. |
| HU16–HU19 (código `de669af`, 14-11, LOCAL) | Functions unitarias 160/160 (incluye `packageSafety` con npm); Auth/Firestore/Functions Emulator 78/78 en `orderCancellation`, `buyerOrdersHttp`, `storeOrdersHttp`, `orderHttp` y `buyerNotifications`; JVM 628/628; `assembleDebug` LOCAL y CONECTADO. Fixtures de `orderHttp` actualizados al mínimo S/25 y a la tarifa v2, con caso explícito `MINIMUM_NOT_MET`. |
| Instrumentadas Android (anteriores a HU17) | Compilan; las últimas correcciones de acceso/avisos **no** se ejecutaron en dispositivo como suite |
| Cloud manual con APK CONECTADO | E1 (registro/aprobación), E2 (asignación, VERIFIED, dispositivo), G (4 roles con reglas nuevas), F (pedido → evento SENT → push → bandeja) |

## 4. Pendientes y mejoras futuras
Fuente única de pendientes. Cada elemento indica por qué se postergó, dónde abordarlo, si requiere decisión humana y qué precaución tener. Que algo figure aquí **no** lo convierte en requisito: solo lo marcado como aprobado lo es.

### 4.1 Próximas historias (planificación original)
| HU | Título | Notas ya decididas |
|---|---|---|
| HU18 | Cancelar pedido | **Aprobado:** cancelación directa únicamente en `PENDING_CONFIRMATION`; desde `PREPARING` no se permite. Si ya existe `deliveryId`, no se cancela silenciosamente y se reserva la coordinación para HU22. |
| HU19 | Recibir y responder pedidos | **Cerrada (14-11):** `PENDING_CONFIRMATION → PREPARING`; estimación 5–180 min. Rechazo con motivo visible para el comprador. En suspensión: consulta y rechazo permitidos, aceptación bloqueada. Avisos al comprador mediante HU24. Ver [DECISIONES](DECISIONES.md#pedidos-hu15hu22). |
| HU20 | Gestionar tiempo de preparación | **Cerrada (14-11):** ampliaciones de 5–60 min sobre la hora vigente, solo en `PREPARING`, sin tope, idempotentes y con control de revisión; el comprador ve la hora al refrescar. Publicada en `foodapi-00012-net` (`1be7a39`) y validada manualmente en CONECTADO. Ver [DECISIONES](DECISIONES.md#pedidos-hu15hu22). |
| HU21 | Finalizar preparación y validar recojo | **Parcial:** HU21-A validada en CONECTADO (14-11): el responsable autorizado marca listo un pedido en `PREPARING`, también en efectivo `PENDING`; código, historial y aviso implementados y probados en LOCAL. HU21-B pendiente: validar el recojo y coordinarlo con `PICKED_UP` de Rider. «Pedido recogido» es una simulación temporal de Food. |
| HU22 | Solicitar servicio de reparto | **Integrado en main:** API privada para lectura del pedido completo, código único, asignación/liberación, estados y última ubicación. Food nunca asigna repartidores. Falta despliegue y prueba contractual con la identidad de servicio Rider. |

### 4.2 Mejoras aprobadas, no implementadas
| Mejora | Por qué se postergó | Dónde | ¿Decisión humana? | Precauciones |
|---|---|---|---|---|
| Retirar responsable desde la app | Detectado en E2; fuera de alcance de la publicación | `feature/business` (gestión de locales) | No (REVOKE ya existe en foodApi) | Usar `POST access/operations` REVOKE con revisión; no borrar documentos; la fila queda `REVOKED`. |
| Reenviar correo de verificación | Detectado en E2: solo se envía al registrarse | `feature/auth` / panel de reconciliación | No | Sin verificar, el BIND se rechaza (403); tras verificar, «Volver a comprobar». |
| Limpiar menú Cuenta del cliente (quitar «Productos por local», «Operación de locales», «Menú y catálogo») | Decidido por Dante «a futuro» | `feature/profile` (AccountScreen) | No | Respetar DEC-HU34-29 (no rediseñar el resto del cliente). |
| Mensaje claro en checkout si la cuenta no tiene nombre | Detectado en F: error genérico | `CheckoutBuyerSnapshotSource` / `FirebaseCheckoutRepository` | No | foodApi también compara el perfil; no inventar un nombre. |
| Avisos más insistentes al responsable | FCM `ttl` 5 min; `NO_RECIPIENTS` es terminal | HU19 o HU24 | **Sí** (sonido, recordatorio, reintento) | La bandeja es la fuente de verdad; no duplicar pedidos. |
| Apelación de suspensión (HU35 propuesta) | Aprobada funcionalmente en DEC-HU34-05; numeración y contratos sin definir | Nueva HU35 | **Sí** (estados, colecciones, endpoints) | No reutilizar el legado borrado de `4ce5618` sin rediseño. |

### 4.3 Decisiones pendientes
| Tema | Contexto | Dónde |
|---|---|---|
| Bloque `store_notices` en `firestore.rules` | Sin datos ni código desde L2; retirarlo exige republicar reglas, o reutilizarlo en HU35 | Próximo cambio de reglas / HU35 |
| Replay de eventos `EXHAUSTED`/`NO_RECIPIENTS` | No hay procedimiento aprobado para reenviar avisos fuera de la ventana de reintentos | HU24 / operación |
| Pagos digitales | Solo `CASH_ON_DELIVERY` | Fuera de HU15–HU16 |
| Protección contra borrado de Firestore y privilegios de la cuenta de servicio de Compute (rol Editor, excesivo) | Detectado en la inspección Cloud; no se cambió | Decisión de infraestructura |
| Publicación (EN04) | Release usa `unconfigured.invalid`; APK actual es Debug firmado por cada PC | EN04 |

### 4.4 Deuda técnica y problemas conocidos
- **Reglas y tokens anteriores:** las reglas no consultan Auth en vivo; un token emitido antes de un cambio de correo/verificación puede coincidir con una vinculación no reconciliada. foodApi sí verifica identidad vigente (HU34 §16–17).
- **APK antiguo:** con las reglas publicadas pierde registro de negocio, gestión de responsables y operación de responsables sin VERIFIED. Todo el equipo debe usar el APK nuevo.
- **Datos LOCAL de revisión:** existe un sembrador ficticio de HU17 fuera de Git (`.artifacts/b2-lab/functions/scripts/hu17-review-seed.cjs`: cuentas, local, productos y 29 pedidos). No cubre todo el resto de la app.
- **Firebase en Debug:** el `app/google-services.json` personal es CONECTADO; para LOCAL se copia temporalmente la plantilla a `app/src/debug/google-services.json` (prioritaria) y se elimina después.
- **Instrumentadas** de las correcciones de acceso/avisos solo compiladas.
- **`docs/HU04_PLAN.md` (local):** una prueba del laboratorio HU04 lee su bloque de reglas; no retirarlo ni alterarlo hasta desacoplar esa prueba.
- **Imágenes huérfanas** de Storage no se limpian automáticamente; las imágenes Base64 antiguas siguen soportadas.
- **Pantallas de demostración** (seguimiento, pago con tarjeta, valoración, `FakeDiscoverRepository`) no representan funcionalidad real.
- El parámetro Gradle `chaskiCheckoutApiBaseUrl` conserva un nombre histórico; apunta a `foodApi`.
- HU07: suspensión general limitada a 8 locales activos por transacción.

### 4.5 Ideas propuestas que no se aprobaron
- Optimizar las consultas de hechos de acceso / métricas (P2 de HU34): solo si se mide un problema.
- Caché global de permisos: **rechazada** (seguridad).
- Frame de cliente «lakue» de Pencil: **no aprobado para implementación** (DEC-HU34-29).
- Etiquetas de navegación de DEC-HU34-26 para el cliente: sustituidas por DEC-HU34-29.

## 5. Documentos y fuentes
- Versionados: `README.md`, `docs/ARCHITECTURE.md`, `docs/GUIA_DESARROLLO.md`, `docs/DECISIONES.md` y este documento.
- Compartidos internamente (no versionados): `AGENTS.md` y `CLAUDE.md`, instrucciones para asistentes de IA.
- Locales, fuera de Git: `contexto/` (caso y planificación originales del curso, fuente de los criterios de aceptación), `docs/HU04_PLAN.md` y los registros históricos completos de HU16 y HU34.

## 6. HU28 en desarrollo local (08-11-2026)

Rama aislada `feat/hu28-dashboard`: backend autenticado y filtrado por negocio/local, tres indicadores calculados desde `food_orders`, filtros de 7/30/90 días y local, pantalla Compose con MPAndroidChart 4.0.1. Los índices de Firestore están declarados localmente. Definiciones y contrato: [HU28_DASHBOARD](HU28_DASHBOARD.md).

Verificado: Functions compila y supera 153 pruebas unitarias; una prueba HTTP en Auth/Firestore Emulator cubre propietario, responsable, aislamiento de local, cliente, admin y autenticación; Android genera APK Debug LOCAL y supera 616 pruebas JVM. Pendientes: revisión visual en dispositivo, publicación de índices y `foodApi`, y prueba CONECTADO tras autorización. Ningún cambio de HU28 se desplegó ni se mezcló con la rama local de HU24.
