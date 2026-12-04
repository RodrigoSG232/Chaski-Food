# Decisiones vigentes de Chasqui Food

Decisiones **aprobadas** por el equipo que siguen aplicando y condicionan las próximas historias (HU17 en adelante). Cambiarlas requiere una decisión humana explícita. Entre paréntesis, el identificador original (DEC-HU16-xx, DEC-HU34-xx). Cómo están implementadas: [ARCHITECTURE](ARCHITECTURE.md); pendientes: [ESTADO_IMPLEMENTACION §4](ESTADO_IMPLEMENTACION.md#4-pendientes-y-mejoras-futuras).

## Backend y datos
- **Un solo backend: `foodApi`.** Las operaciones sensibles (registro y aprobación de negocios, asignaciones de responsables, pedidos, avisos) pasan por foodApi; no se crean backends paralelos ni se recupera `checkoutApi` (HU16-07, HU34-08, HU34-13).
- **Esquema propio y versionado** de pedidos: `food_orders` (+ `status_history`), `order_attempts/{uid}/intents`, `delivery_quotes`, `order_events`. Pedido, intento, historial inicial y evento se crean en la misma transacción (HU16-08, HU16-16).
- **El índice `commercial_access_index` es derivado y privado**: coordina UID y correo; Auth, `business_requests` y `store_managers` siguen siendo las fuentes. No es una colección de roles (HU34-20).
- **Sin eliminaciones automáticas** al preparar o reconciliar datos; los conflictos se detectan y se resuelven explícitamente (HU34-24).

## Pedidos (HU15–HU22)
- **Cotización**: foodApi la calcula con HeiGIT, la guarda y entrega `quoteId`; vale 5 minutos, pertenece al UID (no a la sesión) y se reutiliza mientras sea válida. Android nunca fija importes (HU16-01, HU16-06, HU16-20).
- **Tarifa y mínimo:** el reparto cuesta S/0.90 por kilómetro de ruta, sin base fija (`lima-driving-car-v2`). El subtotal de productos debe ser al menos S/25.00; foodApi lo revalida con precios vigentes.
- **Desglose:** el pedido conserva subtotal de productos, costo de reparto, propina opcional y total. La propina no se mezcla con el costo de reparto.
- **Confirmación autoritativa**: la transacción final revalida precios, permisos, responsables, dirección, cotización y horario; sin llamadas a HeiGIT/FCM dentro de la transacción (HU16-17).
- **Idempotencia**: cada intención tiene un `intentId` duradero por UID; repetirla devuelve el resultado original; el mismo ID con otro contenido se rechaza; una compra nueva usa otro ID (HU16-03, HU16-09).
- **Recuperación**: se distinguen éxito, rechazo final e incertidumbre; un timeout no significa fracaso; la intención se guarda en Room **antes** de llamar y una nueva revisión implica nueva intención, nunca un reenvío automático (HU16-02, HU16-18, HU16-22).
- **Consentimiento**: cualquier cambio relevante (incluidas subidas y bajadas de precio) exige nueva revisión (HU16-10).
- **Pedido histórico por valor**: se guardan comprador, negocio/local, líneas con nombre y precio, importes, pago (`CASH_ON_DELIVERY`, PEN), direcciones de recojo y entrega, instrucciones, contacto, cotización, estado y fechas. Editar los datos originales no cambia pedidos pasados (HU16-15).
- **Estado inicial `PENDING_CONFIRMATION`.** HU19 acepta pasando **directo a `PREPARING`**, sin estado `CONFIRMED` (aunque el PDF del curso lo mencione).
- **Cancelación HU18:** el comprador cancela directamente solo mientras el estado siga en `PENDING_CONFIRMATION`. Desde `PREPARING` no se permite cancelar; la transición compite atómicamente con la futura aceptación de HU19. Repetir una cancelación propia ya completada es idempotente. Un pedido con `deliveryId` requiere coordinación logística de HU22 y no se cancela silenciosamente.
- **Respuesta HU19:** solo un responsable VERIFIED asignado al local responde pedidos `PENDING_CONFIRMATION`. Aceptar pasa directamente a `PREPARING` e incluye una estimación de 5–180 minutos; rechazar exige un motivo y «Otro» exige explicación. Durante la suspensión se conserva consulta y rechazo, pero se bloquea la aceptación.
  - **Quién decide:** el propietario no acepta ni rechaza pedidos (403), aunque sea dueño del negocio; tampoco un responsable de otro local. La decisión es una transacción de foodApi que compite con la cancelación HU18: solo una de las dos gana.
  - **Repetición:** reenviar la misma decisión del mismo responsable devuelve el resultado original sin escribir de nuevo; cualquier otra decisión sobre un pedido ya respondido o cancelado → `409 ORDER_STATE_CHANGED`.
  - **Suspensión:** la aceptación se bloquea (`423`) si el negocio no está `APPROVED` o el local no está `ACTIVE`.
  - **Motivos:** `STORE_BUSY` («Alta demanda», preseleccionado en el diálogo), `PRODUCT_UNAVAILABLE`, `CLOSING_SOON` y `OTHER`, este último con explicación de 3 a 300 caracteres. El diálogo del responsable se conserva sin cambios (14-11-2026).
  - **Motivo visible para el comprador (14-11-2026):** el detalle del pedido rechazado muestra el motivo y, en `OTHER`, la explicación registrada. Aplica también a pedidos antiguos que ya tengan esos datos, sin migrar ni modificar documentos; si el motivo falta o no se reconoce, se muestra «Motivo del rechazo no disponible.». Nunca se exponen `rejectedByUid` ni otros identificadores internos. **Los responsables deben redactar la explicación de «Otro» pensando que la leerá el comprador.**
- **Ampliación HU20 (rediseño aprobado 14-11-2026; sustituye al reemplazo de estimación anterior):** HU19 sigue fijando la estimación inicial de 5–180 minutos. HU20 solo **amplía** el plazo mientras el pedido esté `PREPARING`: cada ampliación suma de 5 a 60 minutos, sin tope acumulado por ahora, y la nueva hora es `max(hora estimada vigente, hora del servidor) + minutos` (una hora vencida se recalcula desde ahora).
  - Dos ampliaciones intencionales iguales son operaciones distintas y se suman; reintentar la misma operación (mismo `operationId`) nunca vuelve a sumar. Una pantalla con una revisión desactualizada no amplía: recarga y pide confirmar de nuevo.
  - Cada ampliación queda en el historial; los registros del comportamiento anterior se conservan sin migrar.
  - El comprador ve la hora vigente al abrir, volver o refrescar su pedido; una hora vencida no se presenta como pedido listo. No hay push nuevo ni actualización permanente en tiempo real (el seguimiento avanzado es HU23).
  - **Suspensión:** se permite ampliar pedidos ya aceptados aunque el negocio o local esté suspendido, coherente con «la suspensión solo bloquea aceptar»; está cubierto por pruebas.
  - El contrato de Chaski Rider no cambia. El evento antiguo `PREPARATION_ESTIMATE_UPDATED` (solo si existe `deliveryId`) se conserva, pero hoy ningún flujo escribe `deliveryId` ni lo consume; su destino se decidirá en HU21/HU22, donde existe la preferencia preliminar de coordinar el recojo al pasar a `READY_FOR_PICKUP`.
- **Efectivo contra entrega simulado:** aceptar conserva `PREPARING` y el pago pendiente. El responsable puede marcar `READY_FOR_PICKUP` sin pago previo; foodApi genera allí un código de cuatro dígitos. El endpoint antiguo de pago anticipado rechaza nuevos intentos, aunque los pedidos ya pagados siguen siendo compatibles. *(SUSTITUIDA el 27/28-11-2026: la simulación de Food se retiró; vale solo como antecedente)*
- **Flujo temporal Food:** el responsable registra «Pedido recogido» (`IN_DELIVERY`) y simula la llegada (`AT_CUSTOMER`) sin crear asignación ni evento de Rider. Solo el comprador dueño del pedido confirma recepción y efectivo en una transacción que registra `PAID`, `COMPLETED` y resultado `SUCCESS`; no se efectúa un cobro real. Las acciones son idempotentes y requieren permisos vigentes. *(SUSTITUIDA el 27/28-11-2026: la simulación de Food se retiró; vale solo como antecedente)*
- **Dependencia Rider:** `riderApi` conserva por ahora su contrato anterior de pago anticipado, por lo que no ofrece los nuevos pedidos con pago pendiente. Antes de usar Rider real deberá acordarse el contrato de efectivo contra entrega y su confirmación de pago.
- **Límite entre apps:** Food no crea usuarios repartidores. `riderApi` es una función separada, privada mediante IAM y destinada exclusivamente al backend Rider. Expone el pedido y código; recibe asignación, liberación, fases y tracking. Rider sigue siendo la única autoridad que selecciona al repartidor.
- **Reasignación HU22:** `ASSIGNMENT_RELEASED` solo libera antes del recojo; no cancela la compra ni modifica el código. Una nueva asignación incrementa su versión. Después de `PICKED_UP` no se reasigna automáticamente y Food pasa a `IN_DELIVERY` únicamente por un evento Rider válido.
- **Para recibir pedidos** basta al menos un responsable asignado válido; no se exige que esté conectado. Sin responsables se bloquean confirmaciones nuevas (HU16-05, HU16-12).

> **Actualización 15-11-2026:** los puntos «Dependencia Rider», el destino de `PREPARATION_ESTIMATE_UPDATED` en HU20 y el «Flujo temporal Food» quedan condicionados por la sección siguiente. Su texto se conserva como historial.

## Integración con Chaski Rider (HU21-B/HU22, 15-11-2026)

**Origen:** conformidad técnica de Food (Dante, responsable) y de Chaski Rider (Ángel, responsable del proyecto Rider), tras dos rondas de coordinación (14 y 15-11-2026). El contrato técnico está en [API_CHASKI_RIDER](API_CHASKI_RIDER.md). **No modifica por sí solo la planificación académica:** los criterios revisados de HU21/HU22 requieren aprobación formal (ver `PLAN_HU15_HU22_RIDER.md`, local). Nada de esta sección está implementado salvo que se indique.

### Integración logística
- **Modelo pull desde `READY_FOR_PICKUP`.** Rider descubre los pedidos consultando `riderApi` y administra las ofertas, asignaciones y liberaciones. *Motivo:* reutiliza la API existente y respeta que la asignación es responsabilidad de Rider.
- **Identificadores:** `orderId` para el pedido comercial y `assignment.id/version` para la asignación. Sin `deliveryRequestId` ni `deliveryId` en el contrato inicial. *Motivo:* el modelo pull no necesita una solicitud previa, y ambos proyectos ya identifican cada recorrido sin ellos.
- **Proyectos independientes:** Firebase y Firestore de Food y Rider separados; comunicación solo de backend a backend por REST con OIDC; versión `/integration/v1` con activación coordinada para pedidos de prueba.
- **Descubrimiento:**
  - el backend Rider consulta cada 15 s (valor inicial ajustable);
  - paginación por `readyAt` y `orderId` con `nextCursor`;
  - cada pasada recorre todas las páginas desde el inicio;
  - deduplicación por `orderId`.
- **Pedido sin repartidor:** sigue `READY_FOR_PICKUP`. Sin cancelación automática mientras no se acuerde quién cancela, con qué plazo y cómo lo detecta Rider.

### Validación del recojo (HU21-B)
- **Ciclo del código:**
  - Food genera `pickupCode` al marcar `READY_FOR_PICKUP`;
  - Rider lo muestra **solo** al repartidor de la asignación vigente;
  - el responsable autorizado lo introduce en Food;
  - Food valida permisos, pedido, código y asignación vigente, y guarda `pickupVerification` ligada a `assignmentId/version`.
- **Recojo físico:** validar el código **no** equivale a recoger. Rider confirma el recojo físico con `PICKED_UP`, que Food acepta solo con una verificación y una asignación vigentes.
- **Reasignación normal:** conserva el código e invalida la verificación anterior.
- **Intentos y bloqueo:** 5 fallos acumulados por pedido y ciclo de verificación. Una reasignación no reinicia el contador ni quita un bloqueo.
- **Desbloqueo:**
  - solo un **administrador autorizado de Food**;
  - genera un código nuevo, invalida el anterior e inicia un ciclo nuevo de 5 intentos.
  - **Excepción acotada a HU34-28 (aprobada como interpretación de diseño, 15-11-2026):** el administrador sigue **sin acceso general a pedidos**. La excepción permite **solo** la recuperación de un recojo bloqueado:
    1. identificar la incidencia con datos mínimos;
    2. comprobar que es recuperable;
    3. ejecutar el desbloqueo;
    4. registrar el motivo, el actor y la operación;
    5. regenerar el PIN.

    **No** habilita aceptar o rechazar pedidos, cambiar estimaciones, administrar locales, gestionar entregas ni consultar la bandeja general.
  - Es compatible con el resto de HU34: el administrador sigue siendo un claim y no una experiencia (HU34-28), la autorización la decide el servidor (HU34-06/14/21) y el claim tampoco concede el dashboard (HU28).
  - **Pendiente para E2:** el canal (Android o herramienta administrativa segura). No hay endpoint, permiso ni pantalla aprobados.
- **Auditoría y exposición:**
  - intentos y desbloqueos idempotentes y auditables;
  - nunca se guardan los códigos introducidos;
  - Rider ve `pickupLock`, pero no la auditoría administrativa;
  - Food muestra al responsable la identidad del repartidor vigente.

- **Implementación E2 aprobada (15-11-2026, LOCAL):**
  - rutas y códigos de `API_CHASKI_RIDER` §8;
  - la verificación también se exige al prepago antiguo;
  - desbloqueo por un endpoint de foodApi con el claim `admin` (pantalla en E3);
  - pedidos bloqueados fuera del listado, con `ASSIGNMENT_ACCEPTED` → `409 PICKUP_LOCKED`;
  - `pickupCode` es `null` en el detalle una vez verificado.

  El PIN sigue visible para el responsable de forma **transitoria** hasta E3/E5.

### Pago contra entrega (HU22)
- **Medio y saldo:**
  - `CASH_ON_DELIVERY` con pago inicial `PENDING`;
  - `amountToCollectMinor` es el saldo exacto, en céntimos de PEN;
  - Rider declara el medio con el que se cobró: `CASH`, `YAPE` o `PLIN`;
  - sin pagos parciales.
- **`collection`:** objeto en `COMPLETED_SUCCESSFULLY` contra entrega; `null` en `COMPLETED_UNSUCCESSFULLY` sin dinero recibido; ausente en los demás eventos.
- **Cobro correcto:** pago confirmado y pedido completado en la misma transacción.
- **Cobro discrepante:** pedido `COMPLETED` con `deliveryOutcome=SUCCESS`, pago `PENDING` e incidencia `OPEN`. Nunca se registra como `PAID` un importe incorrecto. *Motivo:* refleja la entrega física sin dar por bueno un cobro erróneo.
- **Reintentos y consulta:** Rider no vuelve a cobrar tras una respuesta perdida; repetir el evento recupera el resultado original. El detalle permite consultar `collectionStatus` y `collectionReview`.
- **Pendiente de diseño:**
  - la conciliación posterior, que debe conservar trazabilidad como ajuste;
  - una entrega fallida con movimiento de dinero, que es una incidencia y no `collection:null`.

- **E4 implementado en LOCAL (15-11-2026):**
  - `paymentStatus` sigue siendo `PENDING` o `PAID`, sin estados nuevos;
  - el cobro exacto se registra con `paymentCollection` (fuente `RIDER`) y la discrepancia con `collectionReview` `OPEN`;
  - una entrega fallida que declare dinero se **rechaza** (422) y se trata como incidencia con Rider;
  - el panel HU28 excluye de las ventas un pedido entregado con la revisión abierta, sin fallar;
  - la declaración de Rider es evidencia logística, no una confirmación bancaria de Yape o Plin.
- **Conciliación (E5.4a, 15-11-2026, aprobada; [REPO] sin desplegar; pantalla Android pendiente para E5.4b).** **No se permite corregir Firestore a mano.**
  - **Quién:** solo un administrador de Food, con el claim `admin` y el correo verificado. Es una excepción acotada que comparte el helper `requireFoodAdmin` con las incidencias de recojo y **no** da acceso general a pedidos. Propietarios y responsables no la tienen.
  - **Evidencia:** texto obligatorio de 5 a 300 caracteres, recortado y sin caracteres de control.
    - Es una **declaración administrativa**, no una comprobación bancaria automática.
    - No debe incluir contraseñas, credenciales bancarias, números de tarjeta ni datos personales innecesarios.
    - No se almacenan archivos ni imágenes.
  - **Cobro completo** (`FULLY_COLLECTED`, confirmado ≥ total de Food): `PAID`, `paidAt` y `paymentCollection {source:"RECONCILED", amountMinor: total, confirmedMinor}`.
  - **Cobro incompleto** (`NOT_FULLY_COLLECTED`, confirmado < total): sigue `PENDING`, sin `PAID` parcial.
    - Se registran `confirmedMinor` y `shortfallMinor`; la revisión queda `RESOLVED`.
    - El saldo no se recupera en esta entrega, pero el modelo permite añadirlo después.
  - **Excedente:**
    - se registran `excessMinor` y `excessStatus: PENDING_REFUND`;
    - la revisión `RESOLVED` **no** implica que se haya devuelto;
    - el excedente nunca suma ventas.
  - **`RECORD_EXCESS_REFUND`:** registra una devolución hecha **fuera de la app**.
    - No hace transferencias ni llama a Yape o Plin.
    - Exige evidencia y el excedente completo (sin devoluciones parciales).
    - Pasa `PENDING_REFUND` a `REFUNDED`.
  - **Auditoría:**
    - `food_orders/{id}/collection_reconciliations/{operationId}`: actor, evidencia, estado anterior y posterior, hash y resultado;
    - `payment_history/reconciliation_{operationId}` con `nature: ADJUSTMENT` o `REFUND_DECLARATION`: **no** es un movimiento de efectivo y no se suma al cobro original.
  - **Panel HU28:** un pedido `PAID` cuenta una vez por su `subtotalMinor` (regla HU28 vigente). Ni `PENDING` + `OPEN` ni `PENDING` + `RESOLVED`/`NOT_FULLY_COLLECTED` son venta, y no dan error; cualquier otro `PENDING` entregado sigue dando 503.
  - **E5.4b [REPO, sin desplegar]:** pantallas de Android implementadas según los diseños HU22 / Conc aprobados.
    - El formulario no preselecciona el resultado ni da por válido el importe.
    - El comprador ve el importe del excedente de su propio pedido, y uno devuelto nunca aparece como pendiente.
    - **Necesidad registrada (sin decidir):** el listado tiene un máximo de 50 por tipo, sin paginación; ampliarlo exige cambiar el backend.
  - **Pendiente:** la coordinación con Rider (§5b del contrato) y las pruebas en dispositivo (E6).
- **E5.5–E5.6 (15-11-2026), preparación de E6:** ver [API_CHASKI_RIDER §5a, §10 y §12](API_CHASKI_RIDER.md) (procedimientos y casos conjuntos vigentes).
  - **[APROBADO]**
    - procedimiento **manual** para entregas fallidas con dinero: se mantiene el 422 y no hay registro integrado;
    - orden de despliegue: índice → APK → foodApi/riderApi con la integración desactivada → Rider → piloto de un local;
    - `newOrderNotifier` no se redespliega.
  - **[PENDIENTE de decisión]** la suspensión de emergencia:
    - B1, retirar el invocador de IAM, como procedimiento;
    - B2, una bandera de código.

    Reducir el piloto (DISABLED) es solo una pausa operativa.

- **E5 (15-11-2026), decisiones del responsable de Food:**
  - **sin compatibilidad con APKs anteriores a E3:** el backend deja de enviar el PIN al responsable en **todos** los locales; actualizar el APK de todos los participantes es requisito previo a E6;
  - **se confía en el cobro declarado por Rider**, sin verificación bancaria, pero Food conserva su total y solo marca `PAID` con el importe exacto; una diferencia queda `PENDING` más la revisión `OPEN`, y se conserva la declaración original;
  - **piloto por locales** con el parámetro `CHASKI_RIDER_ACTIVATION` (desactivado por defecto);
  - **simulaciones bloqueadas en el backend** para los pedidos de Rider y para los locales del ámbito;
  - **LOCAL frente a CLOUD:** en LOCAL la simulación del laboratorio sigue disponible para los pedidos que Rider no tocó y fuera del ámbito; las reglas por pedido valen igual en LOCAL y en CLOUD.
  - **Reducción del piloto ≠ apagado de emergencia:** reducir normalmente el ámbito permite finalizar las entregas legítimas ya iniciadas. Esto **no** equivale a un apagado de emergencia: todavía **no existe** un mecanismo independiente de detención de emergencia (pendiente de decisión).

### Secuencias y resiliencia
- **Secuencia:** `eventSequence` es por pedido, no por repartidor; continúa tras liberaciones y reasignaciones; un evento rechazado sin aplicarse no consume su secuencia.
- **Responsabilidades de Rider:**
  - el backend coordina los eventos con una cola de salida **duradera**;
  - ante un resultado desconocido conserva `eventId`, contenido y secuencia;
  - Android usa identificadores estables hacia su backend;
  - impide asignaciones simultáneas incompatibles.
- **Responsabilidad de Food:** el tracking y los eventos se aceptan solo para la asignación vigente.
- **Pruebas obligatorias:** desconexiones, pérdida del ACK, reintentos y duplicados.

### Simulación y pago anticipado (histórico)
- **Sustitución de la simulación:** la simulación temporal de reparto se sustituirá por el flujo real con Rider. Una vez activada la integración, el **backend** impedirá las transiciones simuladas de los pedidos gestionados por Rider. Durante el desarrollo se conservan mecanismos de prueba aislados en LOCAL. La retirada del código de simulación se evaluará después de aprobar las pruebas reales, sin afectar otros componentes. *(SUSTITUIDA el 27/28-11-2026: la simulación de Food se retiró; vale solo como antecedente)*
- **Pago anticipado:** gestionado por Food, queda como **fase futura opcional**, condicionada al tiempo disponible. El `deliveryCode` del comprador es distinto del `pickupCode` del establecimiento.

## Consultas propias (HU17)
### Seguimiento HU23 (08-11-2026)
- **Aprobado por el usuario:** ETA proporcionado por Rider. Avanzar con simulación LOCAL mientras se recibe el contrato definitivo; actualizar después. En ausencia de ETA real, mostrar «ETA no disponible».
- **Implementación:** consulta propia en foodApi, fases sin mapa antes del recojo, última posición persistida y cierre solo por transición válida. Se usa el evento existente `COMPLETED_SUCCESSFULLY`; no se crea un evento `DELIVERED` incompatible.
- **Resultado de entrega:** `UNSUCCESSFUL` se muestra «Entrega no exitosa»; pedidos antiguos sin resultado, «Finalizado». Solo `SUCCESS` se etiqueta «Entregado».
- **Valores provisionales de implementación:** polling de 10 segundos (20/30 ante fallos), muestra desactualizada después de 120 segundos, extensión opcional `estimatedArrivalAt`. La fuente Rider está aprobada; estos detalles de intercambio aún deben confirmarse con su equipo.
- Sin cambios Cloud, IAM, PIN ni chat en esta historia. El simulador está bajo `functions/test/lab`, fuera del paquete de despliegue.

### Consulta e historial
- **Acceso:** el cliente usa la pestaña **Pedidos**; propietario y responsable, **Cuenta → «Mis compras»**, con la misma lista y detalle. Las rutas usan `verifyBuyerToken` y filtran por `buyerUid`: no exigen experiencia comercial ni conceden `START_PURCHASE` (D1, HU34-01/07).
- **Estados:** una sola tabla en foodApi. Activos: `PENDING_CONFIRMATION`, `PREPARING`, `READY_FOR_PICKUP`, `IN_DELIVERY`; históricos: `COMPLETED`, `CANCELLED`, `REJECTED`. Un estado válido desconocido se muestra como activo («Estado en actualización») y se registra; `status` ausente/nulo o documento corrupto → `503 DATA_INCONSISTENT` (D2, N1).
- **Refresco:** HTTP al abrir, al volver a la app y al deslizar; sin tiempo real ni caché local (D3).
- **Paginación:** un flujo cronológico por `buyerUid` (`createdAt desc, __name__ desc`), sin filtrar por estado en Firestore; lotes de 50 hasta 200 documentos por petición; el cursor apunta al **último documento examinado**, va ligado al UID y a la fase (SHA-256 sin clave: vincula, no autentica) y el servidor revalida el ancla. Una página vacía con cursor nunca se presenta como «sin pedidos».
- **Privacidad:** pedido ajeno o inexistente → mismo 404; el detalle usa los snapshots de HU16 sin coordenadas, datos del comprador, hashes, cotización ni `actorUid`; el historial solo muestra eventos reales de `status_history`. En pedidos `REJECTED` el detalle añade solo el motivo y la explicación de HU19.
- **Lista:** ID visible de 8 caracteres (consultas y navegación usan los 64); hasta dos productos con cantidad y «+N más» desde el snapshot; pago descrito de forma neutral («Efectivo contra entrega»).
- **Checkout:** el carrito muestra «Continuar»; la pantalla siguiente se titula «Confirmar pedido» y, tras el éxito (directo o recuperado), «Pedido enviado» con «Recibimos tu pedido» y «Ver mi pedido» (D4). Tras la compra, Atrás lleva a Pedidos y no vuelve a la revisión. Desde Cuenta → «Recuperar compra pendiente» el título es «Recuperar compra».

## Dashboard comercial (HU28, 08-11-2026)
- **Aprobado por el usuario:** tres indicadores/gráficos; MPAndroidChart 4.0.1. Ventas significa subtotal de productos entregados con éxito, nunca tarifa de reparto ni propina.
- **Período:** 7, 30 o 90 días calendario de Lima, incluido el actual; pedidos y tasa de aceptación por fecha de creación, ventas por fecha de entrega exitosa. Pendientes y cancelados no entran al denominador de aceptación.
- **Permisos:** propietario APPROVED o SUSPENDED consulta únicamente su negocio; responsable VERIFIED consulta únicamente locales asignados. El claim `admin` no concede dashboard. El filtro por local se valida en `foodApi`.
- **Precisión:** se rechazan datos inconsistentes y ventanas que superen 3000 pedidos en cualquiera de las dos consultas, en vez de mostrar agregados parciales. Una venta exige entrega exitosa y `paymentStatus=PAID`, incluso en el flujo Food simulado. El gráfico describe ventas registradas de productos, no cobros bancarios.

## Bandeja y avisos
- **La bandeja es la fuente de verdad**; FCM es solo aviso, puede duplicarse o perderse (HU16-04, HU16-13).
- Los pedidos se asocian al **local (`storeId`)**, no a una persona; un nuevo responsable autorizado ve los existentes (HU34-03).
- Avisos con evento persistente `NEW_ORDER`, procesador independiente, reintentos acotados, dispositivos por UID, destinatarios reautorizados en cada envío y payload mínimo; el **propietario no recibe** avisos de pedidos (HU16-04, HU16-21).
- Lecturas por HTTP autorizadas por foodApi; los documentos privados no se abren al cliente (HU16-19).
- **HU24:** la aceptación, el rechazo y el pedido listo crean un evento de aviso al comprador en la misma transacción que cambia el pedido. Los eventos válidos de Rider crean los avisos de asignación, recojo y resultado de entrega. Cada evento conserva un ID estable para reintentos e idempotencia.
- El dispositivo se registra para cualquier cuenta autenticada con acceso a sus compras; al enviar, el backend revalida la titularidad del pedido o la asignación del responsable. El push lleva solo tipo de evento, ID de evento, ID de pedido y UID destinatario. Un aviso antiguo puede llegar después de un cambio posterior: abrirlo siempre pide el pedido vigente a foodApi.
- Los avisos son de mejor esfuerzo: FCM puede retrasarlos, duplicarlos o perderlos. `NO_RECIPIENTS` es terminal y no existe replay operativo aprobado; el detalle y la bandeja siguen disponibles por HTTP.

## Roles y permisos
- **Una experiencia comercial por cuenta**: cliente, propietario o responsable. Sin autorizaciones comerciales se es cliente; la aprobación del negocio convierte en propietario (HU34-02, HU34-04).
- **Exclusividad**: un propietario aprobado no puede ser responsable (ni de otro negocio ni de sus locales). Un responsable puede tener varios locales. Combinaciones incompatibles → estado de **conflicto** explícito, sin precedencia automática (HU34-04, HU34-11).
- **Solo el cliente compra**. Propietario y responsable conservan la consulta de sus compras personales anteriores (HU34-01, HU34-07).
- **Un responsable no puede registrar un negocio**: debe usar otra cuenta con otro correo (HU34-10, alternativa B).
- **Propietario suspendido**: conserva su experiencia y ve estado y motivo, pero no gestiona locales; podrá apelar cuando exista HU35 (HU34-05).
- **Administrador**: es un claim (`admin`), no una experiencia; añade la sección Administración en Cuenta (solicitudes, supervisión, auditoría), sin dashboard ni acceso a pedidos (HU34-28).
- **Autorización en el servidor**: perder conexión no convierte en cliente; las operaciones protegidas requieren autorización vigente del servidor; no se muestran datos privados desde caché sin autorización verificable (HU34-06, HU34-14, HU34-21).

## Responsables
- Se asignan **por correo**, incluso antes de que exista la cuenta, sin exigir activación (HU34-09).
- El acceso operativo exige **autenticación y correo verificado** (vinculación `VERIFIED`) (HU34-09).
- Si el responsable cambia el correo de su cuenta, **no se transfieren** sus asignaciones; el acceso se suspende hasta una nueva vinculación (HU34-12).
- Revocar una asignación retira consultas y datos de esos locales; sin otras autorizaciones vuelve a cliente (HU34-03).

## Interfaz
- **Se conserva la interfaz actual del cliente** (Inicio, Buscar, Pedidos, Cuenta, catálogo, carrito, direcciones y Checkout) (HU34-29).
- Inicio del propietario: estado del negocio, Locales y responsables, Catálogo general, Horarios y Oferta/precios por local. Responsable: sus locales con selector, estado y accesos autorizados (HU34-27).
- Se conserva la ruta principal `MAIN` y sus ámbitos compartidos (HU34-26).
- **Pencil primero:** las interfaces nuevas se diseñan como frames nuevos con prefijo de historia (p. ej. «HU17 /»), sin sobrescribir los aprobados, y se aprueban antes de programarlas en Compose. Cada `*Screen.kt` nuevo incluye `@Preview` con datos ficticios, sin Hilt, Firebase ni red.
- **Agregar al carrito** vuelve al catálogo del local con el aviso «Producto agregado al carrito · Ver carrito» (HU14, aprobado durante HU17). Sin foto, el producto muestra «Sin imagen».

## Limpieza de datos, compatibilidad y trabajo en equipo (27-11-2026)
- **Authentication:** nunca se elimina, deshabilita ni modifica una cuenta existente (ni contraseñas ni claims) en ninguna limpieza. Los perfiles válidos se conservan aunque no tengan negocios, locales ni pedidos.
- **Eliminación obligatoria en una limpieza aprobada:** negocios sin propietario o con propietario inexistente en Auth; locales sin negocio padre, con un negocio inexistente o a eliminar, o **sin ningún responsable válido** (los seed no son excepción y no se crean asignaciones artificiales); perfiles `users/` cuyo UID no existe en Auth. Se borran también sus dependientes, pero nunca recursos compartidos por entidades válidas. Se conservan `audit_logs`.
- **Procedimiento:** dry-run → manifiesto con SHA-256 → respaldo fuera del repositorio → aprobación del hash → ejecución → verificación de ausencia y comparación del conjunto de UID de Auth antes y después.
- **APK:** sin compatibilidad con APK antiguos de Food; el contrato Food–Rider se mantiene.
- **Responsabilidades:** Rodrigo — HU29, HU32 y HU33; Dante — el resto de funcionalidades; Jan Max — publicación.
- **Git:** todo commit y push requiere autorización expresa. Los commits son incrementos funcionales (pueden incluir su documentación); no se hacen commits solo de documentación, planificación, auditorías, dry-runs, limpiezas, respaldos ni scripts; no se sube código incompleto ni con errores conocidos. Ciclo: desarrollar → compilar → probar → corregir → validar → presentar → autorizar el commit → autorizar el push. Sin PR ni cambios en `main` sin autorización y sin coautorías de IA.
- **Antes de implementar cualquier historia:** auditar el código, las ramas, el backend, Android, los diseños, las pruebas y las decisiones existentes, y clasificar cada pieza como CONSERVAR / COMPLETAR / MEJORAR / REFACTORIZAR / REEMPLAZAR / ELIMINAR. Reemplazar es la última opción.
- **Coordinación con Rider:** se avanza en todo lo que no depende de Rider; las dependencias se registran en `docs/PENDIENTES_INTEGRACION_RIDER.md` y se envían en un único consolidado.
- **CE09:** se requieren **tres dashboards** (decisión del responsable); no es obligatorio usar tres librerías. Distribución pendiente de aprobación.
- **Pendiente (no aprobado):** política offline de HU30/HU31 frente a D3 (opciones en el informe del Bloque 2).
- **Aprobado (Bloque 0, 27-11):** HU21/HU22 se mantienen «En progreso» hasta GENERAL y la prueba integral de excepciones con Rider. Distribución base de HU28: D1 ventas e ingresos (dashboard existente), D2 desempeño operativo y D3 rendimiento de productos, con preferencia por una segunda librería si aporta algo; el diseño definitivo se decide en HU28. **Se retira el flujo de simulación antiguo, incluido `confirm-received`, antes de HU23** (se ejecuta en el siguiente bloque). Política offline: al iniciar HU30/HU31 se hará una auditoría transversal (persistencia, conectividad, reintentos, idempotencia, privacidad y uso de Room/WorkManager) antes de tocar D3.
- **Presentación de decisiones:** cada decisión pendiente incluye contexto, evidencia (archivo:línea), alternativas con sus ventajas y desventajas, impacto por capa y por HU, riesgos, una recomendación justificada y si bloquea o no.
- **Aprobado (28-11, bloque A):** D-A1, pantalla dedicada `order_tracking/{orderId}` que reutiliza `BuyerTrackingViewModel`; D-A2, mapa con el local y el destino tomados de los snapshots del pedido (nunca de la dirección actual del perfil), repartidor, círculo de precisión y encuadre, sin rutas viales ni ETA propia; D-A3, aviso `RIDER_ARRIVED` solo por ARRIVED_AT_CUSTOMER; D-A4, F3 ejecutada; D-A5, commit propio de retirada de simulación (pendiente de autorización). Ya no existen pedidos ni código de la simulación antigua; el único prepago era el simulado.
- **Aprobado (28-11, cierre del bloque A):** D-A6, mapas compartidos en `core/map` (estilo OpenFreeMap y ciclo de vida de `MapView`), manteniendo separados `AddressMapView` y `DeliveryTrackingMap`; D-A7, la pantalla de seguimiento es la única con polling (10 s, backoff de 20/30 s, solo en RESUMED) y el detalle muestra un resumen; D-A8, primero un commit aislado de retirada de simulación (pendiente de autorización) y los de HU23/HU24 cuando estén completos.
- **Despliegue de HU24:** `newOrderNotifier` valida el tipo de aviso contra `BUYER_NOTICE_TYPES` (`buyerOrderEventProcessor.ts:31`); cualquier tipo nuevo exige desplegar newOrderNotifier junto con la Function que lo emite.

## Vigente desde el 28-11-2026 (cierre del bloque A)
- **Política de APK:** no se genera un APK por historia ni se cambian `versionName`/`versionCode` al cerrar una historia. Durante el desarrollo se compila (preferiblemente con tareas específicas, sin empaquetar), se ejecutan las pruebas y se corrige. El responsable pide expresamente el APK cuando quiere validar en su dispositivo; ese APK puede reunir varias historias ya probadas. Los artefactos temporales de las pruebas automatizadas no son versiones distribuibles.
- **Pagos (estado vigente):** la única modalidad del pedido es `CASH_ON_DELIVERY` (`OrderPaymentMethod`, el snapshot y la proyección del comprador); el estado es `PENDING`/`PAID`; Rider declara el medio de cobro (`CASH`/`YAPE`/`PLIN`) solo en `collection` y el comprador no lo elige. La interfaz muestra el método y el importe desde los datos del pedido y no recalcula. **Pendiente de análisis posterior** (sin decisión): billetera digital y tarjeta, pasarela, prepago, almacenamiento de tarjetas y cambios de contrato.
- **HU24 · mejoras de avisos (recomendación, no implementado):**
  - «avisos más insistentes al responsable» → **posponer**: la bandeja ya es la fuente de verdad y el aviso tiene prioridad alta y TTL de 5 min (`fcmSender.ts:18`); un recordatorio necesitaría un planificador, deduplicación por estado vigente y canal con sonido, con más coste y ruido que beneficio actual;
  - «replay de `EXHAUSTED`/`NO_RECIPIENTS`» → **descartar por ahora**: reenviar un aviso viejo de un pedido que pudo cambiar confunde más de lo que ayuda; si se necesitara, sería un procedimiento operativo manual que consulte el estado vigente.
- **Metodología AUTO → PLAN:** al terminar las funcionalidades independientes de un bloque en modo AUTO se presentan las pruebas, los commits y despliegues propuestos y las validaciones pendientes; después se pasa a PLAN para analizar el siguiente bloque, sin implementarlo hasta que se apruebe el plan. El cambio de modo lo hace el responsable si el agente no dispone de un mecanismo soportado.
- **Pencil MCP:** procedimiento verificado en `GUIA_DESARROLLO §5.1`.
- **Commits y documentación (28-11, sustituye a la política anterior):** los commits funcionales llevan código, configuración necesaria y pruebas; la documentación narrativa se mantiene actualizada en local y solo se versiona en un commit agrupado `docs(proyecto): …` cuando el responsable pida cerrar una etapa. Los informes ignorados, `AGENTS.md`, `CLAUDE.md`, `contexto/` y los respaldos siguen fuera de Git.
- **Entrega de resultados (28-11):** cada cierre se informa en el chat como resumen incremental autocontenido (implementaciones, código, cambios documentales con su contenido, pruebas, decisiones, Rider, Git/Cloud). Solo se piden archivos completos si son nuevos, cambiaron sustancialmente, hay una contradicción, contienen diseños por aprobar o son necesarios para decidir.
- **HU24 (28-11, aceptado):** se posponen los avisos más insistentes al responsable y se descarta por ahora el replay de `EXHAUSTED`/`NO_RECIPIENTS`; la bandeja y los endpoints siguen siendo la fuente de verdad.
- **Despliegue de HU23/HU24 (28-11):** orden consumidor → productor (newOrderNotifier `00004-nar`, foodApi `00021-gif`, riderApi `00009-seb`), un paso por Function, verificando cada uno; GENERAL, IAM y secretos preservados.
- **Bloque C (28-11, aprobado):** D-C1 dashboards por `view` con `contractVersion:2` (v1 temporal sin `view`); D-C2 MPAndroidChart en D1 y Vico en D2/D3 tras verificar compatibilidad; D-C3 `pickedUpAt` solo desde `PICKED_UP` (no por la verificación del PIN, sin migrar históricos; los indicadores muestran cobertura); D-C4 límite de 3000 sin resultados parciales; D-C5 horario validado en el servidor (ya existía: `orderService.ts:93`); D-C7 suspensión de emergencia fuera de alcance. Despliegues acumulados hasta HU27.
- **HU28 v2 — definiciones:** *ventas* = COMPLETED + SUCCESS + PAID por `subtotalMinor` (cohorte: completados en la ventana); *ticket promedio* = ventas / pedidos con venta; *en revisión* y *no cobrado* se informan aparte por subtotal y nunca suman. *Operaciones*: cohorte de creados (aceptación = aceptados/(aceptados+rechazados); rechazos por motivo, `NOT_RECORDED` si falta; cancelados; mediana de `acceptedAt−createdAt` y `readyAt−acceptedAt`; cumplimiento frente a la estimación inicial HU19 y a la vigente con ampliaciones HU20) y cohorte de completados (entregas no exitosas; espera de recojo `pickedUpAt−readyAt`; reparto `completedAt−pickedUpAt`), cada mediana con `measured/eligible`. *Productos*: solo pedidos con venta; agrupación por `productId` (nombre del snapshot más reciente) y por el `categoryId` histórico de la línea (nombre actual o `null` si la categoría ya no existe); las líneas deben sumar exactamente el subtotal o 503.
- **D-C8 (28-11, cambia la decisión anterior «sin reintentos»):** la renovación de permisos hace como máximo 2 reintentos breves y secuenciales (validez/30) mientras la lease siga vigente; un fallo nunca la extiende, una revocación se publica al instante y, agotados los reintentos, caduca (bloqueo seguro). `ARCHITECTURE.md` actualizado.
- **D-C9 (28-11):** la suspensión con cascada se ejecuta solo en foodApi: `POST /api/v1/admin/business-suspensions` {operationId, businessId, reason}; `requireFoodAdmin` (claim + correo verificado); una transacción atómica (negocio + locales ACTIVE + auditorías), tope 200 locales activos (`TOO_MANY_ACTIVE_STORES`, sin cambios parciales); recibo idempotente `audit_logs/suspension_{operationId}`; pedidos intactos. Las reglas ya no permiten APPROVED→SUSPENDED desde el cliente (la reactivación sigue igual). Android reintenta un resultado incierto con el mismo operationId (solo en memoria).
- **D-C10 (28-11):** retirar a un responsable o quitarle locales: permitido si otro responsable **VERIFIED** mantiene el local; si no lo hay, se bloquea con 409 `STORE_ORDERS_NEED_MANAGER` mientras el local tenga pedidos en PENDING_CONFIRMATION, PREPARING o READY_FOR_PICKUP (IN_DELIVERY lo atiende Chaski Rider). Una invitación PENDING nunca bloquea. Validación en la transacción de la operación (concurrencia segura); no elimina cuentas, perfiles, locales ni pedidos. La revocación urgente por seguridad no existe aún y no se creó.
- **D-C6 (28-11):** se conserva `Product.prepTimeMinutes` (ya existía, 1–1440 min, editable en catálogo y visible en el detalle); se usa en el orden «Menor tiempo de preparación». Sin ajuste por local en este bloque.
- **HU28 librerías (28-11):** MPAndroidChart en D1 y en el anillo de categorías de D3 (Vico no tiene gráficos circulares); **Vico 2.3.0** para columnas en D2. Vico 2.3.0 pide kotlin-stdlib 2.2.21 y Compose BOM 2025.10.01, por debajo de lo ya resuelto (2.3.21 y BOM 2026.09.00): no fuerza actualizaciones. Las 3.x exigían Kotlin 2.3/2.4.
- **HU28 D3:** cada línea del pedido conserva productId, categoryId, nombre del producto, cantidad y precios; **no** conserva el nombre de la categoría. Las ventas se agrupan por el categoryId histórico y se muestra el nombre actual de esa categoría o «Categoría eliminada»; nunca se reasignan a la categoría actual del producto.
- **HU13 filtros (28-11):** dominio puro `OfferFilters` sobre la oferta completa (sin paginación); precio en céntimos; orden «Predeterminado» (el anterior; no existe una relevancia calculada), precio, local más cercano (distancia ya calculada, sin llamadas HeiGIT) y preparación; la pantalla de filtros es un diálogo de la búsqueda (comparte el ViewModel); se retiró la ruta `filter` de demostración.
- **Banner de Inicio (28-11, pendiente de aprobación visual):** se conserva el componente; propuesta recomendada A «Destacados de tus locales» con el dato real `showInPromotions`, con B (informativo) como respaldo. El sistema de promociones y descuentos queda pendiente de análisis.
- **D-C10 resuelto (28-11, aprobado):** dos modalidades. *Ordinaria* (REVOKE y ASSIGN que quita locales): bloqueada con 409 `STORE_ORDERS_NEED_MANAGER` solo si se retira al último responsable VERIFIED de un local con pedidos PENDING_CONFIRMATION, PREPARING o READY_FOR_PICKUP. *Urgente* (`urgent: true` + `reason` 10–300, solo REVOKE): omite únicamente la continuidad; mantiene identidad, propietario, revisión, exclusividad e idempotencia; auditoría `ACCESS_REVOKE_URGENT` con el motivo; devuelve `ordersNeedingAttention` (0–100, 100 = «100 o más», sin IN_DELIVERY). No cancela ni modifica pedidos; el local sin responsable no recibe pedidos nuevos (`NO_RESPONSIBLE`) y una nueva asignación restablece la continuidad. Las 5 pruebas de seguridad existentes pasaron a revocación urgente sin cambiar sus aserciones.
- **HU12 Inicio D (28-11, aprobado e implementado en local, sin commit):** acceso a Buscar, «Explora por categoría» (categorías reales; la sintética Promociones no es chip), «Destacados cerca de ti» (regla de pertenencia de Promociones: `showInPromotions` o categoría «Promociones»; visibilidad elegida por el local, nunca descuento) y lista de locales. Inicio y Buscar comparten un único `OfferSearchViewModel` (sin consultas duplicadas); tocar una categoría la aplica en Buscar conservando precio y orden. El banner «40% OFF» ya no se muestra; queda el componente reutilizable `PromotionBanner` para promociones reales y HU29. **Pendiente de decisión menor:** categorías homónimas de negocios distintos aparecen como chips separados con el mismo nombre (igual que en Buscar).
- **Bloque D (28-11, aprobado; sustituye «Pendiente: política offline de HU30/HU31»):** D3 se mantiene.
  - **D-D1 (corregida al cierre del bloque D):** caché solo de la oferta PÚBLICA (Room `offer_cache`, una fila por UID: `addressId`, `addressVersion` = `updatedAt` de la dirección en el servidor, `payloadVersion`, `fetchedAt`, oferta serializada), visible ≤ 24 h con marca de antigüedad y purgada desde las 24 h. Una sola fuente (`OfferFeed`) alimenta Inicio, Buscar, local y detalle. **Política de reemplazo:** toda respuesta autoritativa COMPLETA reemplaza la caché, también si no hay locales o productos; una lectura parcial, corrupta o fallida nunca la toca; un error con conexión (servidor, permisos) se muestra como error y nunca se tapa con caché; la caché solo se usa sin red validada. Al reconectar se sigue mostrando marcada («actualizando») hasta completar la lectura. **Contexto:** cuenta + dirección seleccionada localmente + versión de servidor de esa dirección (no se guarda texto, coordenadas ni huellas derivadas de ellas); se invalida al cambiar de dirección, editarla o eliminarla en este dispositivo, cambiar de cuenta y cerrar sesión; una respuesta tardía de otro contexto se cancela o no se guarda. **Limitación aceptada:** una edición hecha en otro dispositivo mientras este sigue offline no se detecta. Con caché no se puede agregar ni pagar.
  - **D-D2:** Firestore pasa a `MemoryCacheSettings` antes del primer uso. El disco heredado se borra con `clearPersistence()` solo en un arranque en frío sin sesión cuyo último logout confirmó `waitForPendingWrites()` (≤ 3 s), o en una instalación nueva; la marca se guarda solo si el borrado terminó. Hasta entonces se conserva la caché heredada (no se descartan escrituras pendientes). `clearPersistence` no es un borrado seguro del soporte.
  - **D-D3:** WorkManager (2.11.2 + hilt-work 1.2.0) con `Configuration.Provider` y contribuyentes por feature (sin cola genérica): `TokenRevocationWorker` (completa `deleteToken()` tras un logout offline; comparte el cerrojo del registro, que revoca primero cualquier pendiente antes de leer su token: un worker antiguo nunca invalida el token de una sesión nueva), `DeviceRegistrationWorker` (tras 3 intentos en proceso; solo la sesión vigente; CAS del servidor), `CheckoutReconciliationWorker` (solo `GET order-attempts`, ≤ 10 intentos, nunca reenvía el POST; Busy si hay recuperación manual) y `OfferCachePruneWorker` (local). Sin tokens ni UID en `inputData` ni en nombres de trabajo. Las direcciones NO se difieren.
  - **D-D4:** en el logout explícito se borran la dirección seleccionada y la oferta cacheada de la cuenta; se conservan el carrito, los intentos de compra, los intentos comerciales y la revocación FCM pendiente. `auth_token` dejó de guardarse (no tenía lectores) y su residuo se elimina al arrancar. Room, la dirección seleccionada y la base de WorkManager quedan fuera de la copia de seguridad y de la transferencia.
  - **HU31 (cierre):** la reconciliación automática tiene un tope PERSISTENTE de 10 intentos por intento (no se reinicia al reiniciar la app ni al volver a programarse); un `Busy` (recuperación manual en curso) no consume intentos; agotado el tope, solo queda «Consultar ahora». No se promete ninguna notificación del resultado: se consulta al volver a la pantalla.
  - **Direcciones (cierre):** sin red no se envía nada y el borrador se conserva; tras un resultado incierto, «Descartar» solo cierra el formulario y lo dice (no revierte nada en el servidor).
  - **Logout (cierre):** la marca de «cierre limpio» se pone en falso antes de comprobar las escrituras pendientes, para que una cancelación no herede la marca de un cierre anterior.
  - **D-D5:** direcciones con `operationId` estable para editar, borrar y predeterminar (el recibo existente marca un reintento como ya aplicado; un borrador modificado usa un id nuevo); HU20 conserva el intento de ampliación en `SavedStateHandle`; HU21 sigue sin guardar el PIN; suspensión, conciliación y revocaciones siguen con recuperación explícita.
  - **Futuro (registrado, sin implementar):** HU27 envío diferido de valoraciones; HU25/HU26 borradores de mensajes o incidencias.

- **Bloque B (28/29-11, aprobado):**
  - **HU27 (D-B1/D-B2/D-B3):** una valoración por pedido COMPLETED del comprador, puntuaciones 1–5 del local y del servicio de entrega (opcional si la entrega no fue exitosa), comentario ≤ 300, plazo de 7 días desde `completedAt` con hora del servidor, sin edición. Agregado público `store_ratings` (solo número y media del local; reparto separado) servido por `GET /store-ratings` en lotes de ≤ 30. Envío diferido: Room v5 `pending_ratings` (clave cuenta + pedido) y `RatingSubmissionWorker` (`APPEND_OR_REPLACE`, tope persistente de 10 intentos, caducidad); `ALREADY_RATED` solo confirma si el contenido guardado coincide.
  - **HU26 (D-B4/D-B5/D-B6 y opción B de evidencias):** incidencia general por pedido (comprador y responsable autorizado; tipos según estado y actor; ventana hasta 7 días tras el estado final; una activa por pedido, rol y tipo). Fotos por **permiso de subida** de foodApi (`incident_upload_permits`, 15 min, 2 activos y 6 por usuario y pedido; 3 huecos por permiso; Storage Rules con un `firestore.get`); el backend valida estructura JPEG (SOI, SOF con dimensiones, EOI; no es decodificación completa), fija la `generation` y marca el permiso CONSUMED. Admin ve las fotos solo vía foodApi (bytes, sin URLs públicas). Incidencia automática `DELIVERY_FAILED` en la misma transacción del evento. Sin cobros ni reembolsos automáticos. **Limpieza de cargas abandonadas (pendiente de aprobación, no ejecutada):** candidatas = archivos bajo permisos vencidos no CONSUMED y sin incidencia; procedimiento en modo simulación primero, nunca sobre evidencias vinculadas.
  - **HU25 (D-B7):** chat mediado por Food (foodApi envía, listener lee), identidad pedido + asignación + versión, ≤ 500 caracteres y ≤ 500 mensajes (`CHAT_LIMIT_REACHED`), sin historial para el comprador al cerrar, mensajes conservados sin borrado automático (**pendiente:** política de retención y acceso administrativo ante incidencias). `CHASKI_DELIVERY_CHAT` desactivado por defecto; extremo del repartidor pendiente de Rider (RID-05).

## Cierre de correcciones finales (29-11-2026)
- **N3 · Autorización y ciclo de vida:** pausa en segundo plano sin invalidar, revalidación al volver según la caducidad real, sin token forzado en regresos ordinarios, panel «Actualizando permisos» para la misma sesión y conservación del `ViewModelStore` salvo cambio de identidad o capacidades. Se mantienen 60 s de lease, renovación a 50 s, timeouts de 12 s, presupuesto de 25 s y D-C8. Detalle en ARCHITECTURE.
- **N4:** ARCHITECTURE actualizado con la política anterior y el límite conocido de D-C8 (timeout efectivo de 10 s en la renovación).
- **Catálogo (opción A):** lectura de `stores` pública solo con `status == ACTIVE`; `categories`/`products` públicos solo si el negocio está APPROVED; `store_product_configs` públicos si el local está ACTIVE y el negocio APPROVED. Propietario y admin leen siempre lo suyo; **N2:** el responsable no lee el catálogo operativo de un negocio suspendido. No se exige `isActive` en reglas (documentos sin datos privados; foodApi revalida la compra). Cierre por horario o pausa sigue siendo público. Limitación aceptada: un local ACTIVE de un negocio no APPROVED sigue visible (la consulta pública no puede evaluar el negocio), pero no su catálogo; la cascada de suspensión lo pasa a INACTIVE.
- **N1 · `updatedBy`:** el APK nuevo deja de escribirlo en `store_product_configs` y lo elimina al actualizar; reglas y foodApi lo aceptan ausente (y, si existe, debe ser el UID de quien escribe). Documentos antiguos: solo inventario (`functions/test/maintenance/inventoryStoreProductConfigEditors.cjs`), sin migración ejecutada. **Pendiente de decisión:** compatibilidad con el APK 1.1.1-e6 (su mapper exige `updatedBy` al leer) y destino de la trazabilidad.
- **HU34 · administración con correo verificado (DEC-HU34-28; antes rotulado por error «CA34-10»):** las acciones administrativas exigen correo verificado tanto en foodApi (`verifiedAdmin`) como en reglas (`admin()`). Los comentarios de código `functions/src/access/commercialAccessService.ts:102` y `firestore.rules:301` conservan el rótulo antiguo (señalado, no corregido: fuera del alcance documental).
- **CA34-10 (criterio real de HU34 §9: «combinación incompatible no acumula permisos silenciosamente; resolución según protocolo») — estado: IMPLEMENTADO en local (`ramaDante`, sin desplegar).**
  - **Bloqueo sin precedencia:** `assertExclusive` → 409 `AUTHORIZATION_CONFLICT` en foodApi; en reglas, el contador `verifiedManagerAssignments` de `commercial_access_index/uid_*` bloquea ambas ramas comerciales y falla cerrado sin contador (Firestore y Storage, `ae43bc1`); Android resuelve el conflicto con solo compras personales.
  - **Protocolo de resolución (DEC-HU34-11, aprobado en E1.3):** lo resuelve el admin con correo verificado mediante `RESOLVE_CONFLICT` en `/access/operations`, con motivo obligatorio, revocando solo la vinculación elegida y con recibo de auditoría. Si dejaría pedidos activos sin otro responsable, exige `acknowledgeOrdersNeedingAttention`; los pedidos se recalculan dentro de la transacción y, sin confirmación, responde 409 `ORDERS_NEED_ATTENTION_CONFIRMATION` sin escribir nada. Cola y detalle en `GET /admin/access/conflicts[/{id}]` y pantalla de admin en Android (`8db9652`, `968409e`).
  - **Pruebas:** `commercialConflicts.emulator.ts` (cola, detalle, continuidad, confirmación obsoleta y admin con correo sin verificar → 403 sin cambios), `commercialRules.emulator.ts`, `commercialAccessPolicy.test.ts`, `AdminAccessConflictsViewModelTest`; árbol `e34b0e9`: unitarias 267, local 121, http 152; con el adaptador HU25 (`2319abf`): unitarias 273 y local 127.
  - **Pendiente:** despliegue en orden (Functions → relleno del contador → APK → reglas) y prueba en dispositivo. No hay notificación automática al usuario afectado.
- **HU06:** `observations` debe ser texto no vacío tras `trim()` también en reglas.
- **HU03:** el teléfono de contacto `users/{uid}.phone` es editable, validado como celular peruano y guardado en E.164 (`+519XXXXXXXX`); sin SMS ni cambios en Authentication.
- **HU18:** solo se cancela en `PENDING_CONFIRMATION`; en otros estados activos el detalle deriva a HU26 («Reportar un problema»).
- **HU25 (D-B7, actualizada):** sin conexión se conservan en memoria los mensajes ya autorizados de la conversación abierta; al reconectar se revalida con foodApi y no se envía hasta confirmar el contexto; cierre, liberación, reasignación o cambio de sesión retiran los mensajes. Sin Room ni WorkManager.
- **Funcionalidades ficticias retiradas:** tarjeta, métodos de pago, referidos y cuentas sociales, avisos de demo.
- **N1 definitivo (29-11, sin compatibilidad con APK anteriores):** las reglas prohíben crear o actualizar `store_product_configs` con `updatedBy`; solo se permite eliminarlo de documentos antiguos. Migración preparada (`functions/test/maintenance/migrateStoreProductConfigEditors.cjs`, dry-run por defecto, `--apply` solo en emulador, precondición `lastUpdateTime`, reanudable). **Pendiente de aprobación:** trazabilidad privada del último editor (recomendada opción B: `store_product_config_editors/{configId}` en la misma transacción con `getAfter`).
- **Esquemas del catálogo:** reglas con claves exactas y tipos para `categories` y `products` (`prepTimeMinutes` entero 1–1440, precio > 0, categoría del mismo negocio). El cliente descarta en la oferta pública productos sin tiempo válido; la gestión del dueño muestra 15 por defecto solo para poder corregirlos.
- **HU25:** los mensajes solo se leen con el chat `OPEN`; cada envío lleva `expectedChatId` (409 `CHAT_CHANGED`); el cierre por eventos de reparto funciona aunque `CHASKI_DELIVERY_CHAT` esté desactivado; `PERMISSION_DENIED` es pérdida de autorización (`AccessLost`), no error de red.
- **HU26:** comprobación de acceso y permiso antes de Storage, reintento idempotente sin volver a Storage, máximo 1200 px (igual que `JpegEncoder`), eliminación de token condicionada a la `generation`, identidad de foto por `md5Hash`, `storage.rules` con lectura mínima del propio hueco con permiso usable. **Pendiente de aprobación:** subida vía foodApi (opción B) para eliminar el token persistente; hasta entonces las evidencias privadas siguen deshabilitadas en Cloud.
- **HU03 · teléfono del pedido (alternativa A, aprobada):** la fuente es `users/{uid}.phone` (`+519XXXXXXXX`). foodApi lo devuelve normalizado en la respuesta de cotización (`buyer: {displayName, phone}`, solo del propio UID) mediante `orders/buyerContact.ts`, la misma función que usa createOrder; Android lo congela en `AcceptedPurchase.buyerPhone`. Ausente, inválido o en formato antiguo → `null` (el teléfono sigue siendo opcional, como antes); **sin respaldo al teléfono de Authentication**. El nombre sigue la regla vigente (perfil y, si falta, Authentication), ahora igual en ambos lados. Si el teléfono cambia entre revisión y compra, `consentHash` difiere → `REVIEW_REQUIRED` (procedimiento existente). Un `intentId` persistido no se modifica: si tuvo éxito, se recupera su resultado original; un intento antiguo con el teléfono de Auth recibe `REVIEW_REQUIRED` y exige nueva confirmación. Rider recibe el mismo `customer.phone` desde `buyerSnapshot.phone` sin cambios de contrato.
- **Pruebas de notificaciones:** las fallas intermitentes provienen de la competencia entre los triggers reales del emulador de Functions y los procesadores invocados por la prueba; sin el emulador de Functions, los procesadores pasan. Pendiente: separar esas pruebas en una ejecución `--only auth,firestore`.
- **HU26 opción B implementada (29-11, en local, sin commit):** las fotos se suben a foodApi (`PUT .../incident-uploads/{permitId}/slots/{1-3}`, cuerpo binario `image/jpeg`, ≤ 5 MB, ≤ 1200 px); el servidor valida identidad, acceso vigente, permiso (y la misma asignación comercial), contenido, deriva la ruta y escribe con `ifGenerationMatch: 0` y la huella SHA-256 en metadatos; mismo contenido = mismo resultado, otro contenido = 409 `EVIDENCE_SLOT_TAKEN`; revalida tras escribir (Firestore y Storage no son atómicos: un huérfano privado queda para el script en modo simulación). El reporte solo vincula objetos con la huella del servidor. `storage.rules` niega todo acceso de clientes a `incident_evidence/`. Interruptor `CHASKI_INCIDENT_EVIDENCE` (`ENABLED`; sin definir en Cloud = desactivado → 403 `EVIDENCE_DISABLED`; `functions/.env.local` lo habilita solo en el emulador); el listado informa `evidenceEnabled` y Android oculta el adjunto.
- **N1-B implementada (29-11, en local, sin commit ni despliegue):** opción B aplicada: `store_product_config_editors/{configId}` en la misma escritura que la configuración, exigida con `getAfter`, sin `updatedBy` en el documento público; migración en dry-run por defecto. Sustituye el «pendiente de aprobación» de la entrada «N1 definitivo». Publicar reglas y ejecutar la migración real en Cloud sigue requiriendo autorización.
- **Sustento de tiempos de autorización:** solo D-C8 (2 reintentos, validez/30) es decisión formal; lease 60 s, renovación 50 s, timeouts 12 s y presupuesto 25 s provienen de commits/KDoc, sin medición. Estimación de carga: ≈72 llamadas/h por usuario activo y 6–10 lecturas de Firestore por llamada (estimación, no medida). Procedimiento de medición: GUIA_DESARROLLO §2.2.1.
