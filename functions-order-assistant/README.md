# Asistente de pedidos

Backend independiente para responder preguntas sobre un pedido propio. No reemplaza a `foodAssistant`: esa función recomienda locales y productos, mientras que `foodOrderAssistant` explica el estado de una compra ya creada.

## Alcance y seguridad

- Exige una sesión Firebase válida y vuelve a verificar el ID token con revocación.
- Un pedido inexistente y un pedido ajeno producen la misma respuesta `not-found`.
- Vertex recibe una proyección mínima: estado, local, productos y cantidades, total, tiempos estimados y dos indicadores operativos.
- No se envían nombre, teléfono, dirección, coordenadas, PIN, UID ni precios unitarios.
- El modelo no puede cancelar, pagar, reembolsar ni modificar pedidos.
- Cada solicitud usa un UUID y se persiste en `order_assistant_requests` para evitar repetir una llamada facturable.
- Cada intercambio completado se guarda por usuario y pedido en `order_assistant_threads/*/order_assistant_exchanges`.
- Android recupera como máximo los últimos 20 intercambios; el modelo continúa recibiendo solo los últimos 8 mensajes.
- Cada hilo e intercambio incluye `expiresAt` a 30 días. Las políticas TTL están declaradas en `firestore.indexes.json` y pueden eliminarlos hasta 24 horas después de vencer.
- El historial solo se consulta o borra mediante la función autenticada; Android no accede directamente a esas colecciones.
- La función permanece bloqueada si el parámetro booleano `ORDER_ASSISTANT_ENABLED` no está activo o si el proyecto no es `chaski-food-9adba`.
- El modelo se selecciona con el parámetro validado `ORDER_ASSISTANT_MODEL`; su valor predeterminado es `gemini-3.8-flash`.

## Estructura

```text
src/orderAssistantPolicy.ts   contrato estricto de entrada y salida
src/orderContext.ts           lectura y proyección segura del pedido
src/vertexProvider.ts         autenticación OAuth/ADC y llamada a Vertex
src/orderAssistantService.ts  idempotencia y coordinación
src/orderAssistantHistory.ts persistencia, lectura, borrado y retención
src/foodOrderAssistant.ts     callable Firebase, sesión y errores públicos
src/foodOrderAssistantHistory.ts callable para listar y borrar el historial
test/                         pruebas unitarias con dobles locales
```

La configuración de Firebase está en `firebase.order-assistant.json` y utiliza la codebase `order-assistant`. No modifica la codebase existente `food-local`.

## Verificación local

Requiere Node 22 y npm:

```bash
npm --prefix functions-order-assistant ci
npm --prefix functions-order-assistant test
```

Las pruebas no llaman a Vertex ni consumen cuota. El proveedor se sustituye por un doble controlado. La función callable real se mantiene desactivada en proyectos de laboratorio para impedir llamadas accidentales pagadas.

Para Android:

```bash
bash gradlew :app:testDebugUnitTest \
  --tests "com.chaskifood.app.feature.orderassistant.*" \
  -PchaskiFirebaseMode=CONECTADO \
  -PchaskiConnectedProjectId=chaski-food-9adba \
  -PchaskiCheckoutApiBaseUrl=https://foodapi-u65lcqarqa-tl.a.run.app/api/v1/ \
  --no-configuration-cache
```

## Pendiente antes de habilitarla

El código no autoriza por sí mismo un despliegue. Antes de publicar se debe revisar y aprobar:

1. La cuenta de servicio dedicada indicada por `ORDER_ASSISTANT_RUNTIME`.
2. Sus permisos mínimos para leer pedidos, escribir idempotencia, verificar Auth e invocar Vertex.
3. El modelo configurado en `ORDER_ASSISTANT_MODEL`, presupuesto, cuotas y alertas de facturación.
4. La activación explícita de `ORDER_ASSISTANT_ENABLED=true` en el entorno Cloud.
5. Una prueba autenticada con un pedido propio y otra con un pedido ajeno.
6. El despliegue de `firestore.indexes.json` para activar la eliminación TTL de `expiresAt`.

No se deben versionar credenciales, tokens, archivos de cuenta de servicio ni secretos locales.
