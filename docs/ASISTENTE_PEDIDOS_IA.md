# Asistente de pedidos con IA

## Propósito

El asistente de pedidos responde preguntas informativas sobre un pedido que ya fue creado por el cliente autenticado. Su objetivo es explicar de forma sencilla el estado actual, el tiempo estimado disponible, la asignación del repartidor y si la cancelación todavía está permitida.

Esta IA no reemplaza a `foodAssistant` (Sumac). Sumac ayuda a descubrir locales y productos antes de comprar; el asistente de pedidos actúa después de crear la compra y solo puede hablar del pedido abierto.

## Flujo del usuario

1. El cliente abre el detalle de uno de sus pedidos.
2. Pulsa **Consultar al asistente**.
3. Android recupera los últimos 20 intercambios guardados para ese usuario y pedido.
4. El cliente formula una pregunta.
5. Cloud Functions vuelve a verificar el token Firebase, incluida su revocación.
6. El backend comprueba que `food_orders/{orderId}` pertenece al UID autenticado.
7. Se construye una proyección mínima y segura del estado actual del pedido.
8. Vertex AI genera una respuesta breve en español.
9. La respuesta y la pregunta se guardan atómicamente en Firestore.
10. Al salir y volver a entrar, el chat se recupera. El cliente también puede borrarlo.

Cada pregunta nueva vuelve a leer `food_orders`. Por eso una conversación puede empezar en `PENDING_CONFIRMATION` y continuar después en `PREPARING`, `IN_DELIVERY` o `COMPLETED` sin quedarse con el estado anterior.

## Alcance funcional

El asistente puede explicar:

- estado actual del pedido;
- productos y cantidades de la compra;
- local que prepara el pedido;
- total y moneda;
- tiempo estimado de preparación, cuando existe;
- si existe una asignación de repartidor;
- si el estado actual todavía permite cancelar.

Estados reconocidos:

- `PENDING_CONFIRMATION`;
- `PREPARING`;
- `READY_FOR_PICKUP`;
- `IN_DELIVERY`;
- `COMPLETED`;
- `CANCELLED`;
- `REJECTED`.

## Acciones que no realiza

Es un asistente estrictamente informativo. No puede:

- crear, cancelar o modificar pedidos;
- aceptar o rechazar pedidos del local;
- pagar, cobrar, reembolsar o cambiar el método de pago;
- asignar, retirar o reemplazar repartidores;
- modificar tiempos de preparación;
- leer o actualizar la ubicación en vivo;
- recomendar locales o productos generales;
- solicitar o revelar PIN, teléfono, dirección o coordenadas.

Estas restricciones son útiles para la siguiente IA: una nueva funcionalidad debe resolver otro proceso de negocio y no ampliar silenciosamente los permisos de este asistente.

## Arquitectura Android

La funcionalidad se encuentra en:

```text
app/src/main/java/com/chaskifood/app/feature/orderassistant/
├── domain/OrderAssistant.kt
├── data/FirebaseOrderAssistantRepository.kt
└── presentation/
    ├── OrderAssistantViewModel.kt
    └── OrderAssistantScreen.kt
```

Responsabilidades:

- `OrderAssistantScreen`: interfaz Compose, mensajes, carga, errores y confirmación para borrar.
- `OrderAssistantViewModel`: mantiene `StateFlow`, usa corrutinas, restaura el historial y descarta resultados si cambia la sesión.
- `OrderAssistantRepository`: contrato de dominio para enviar, cargar y borrar.
- `FirebaseOrderAssistantRepository`: invoca los callables de Firebase y valida estrictamente sus respuestas.

Android no lee ni escribe directamente las colecciones internas del asistente.

## Arquitectura backend

El backend aislado está en:

```text
functions-order-assistant/
├── src/foodOrderAssistant.ts
├── src/foodOrderAssistantHistory.ts
├── src/orderAssistantRuntime.ts
├── src/orderAssistantPolicy.ts
├── src/orderContext.ts
├── src/orderAssistantService.ts
├── src/orderAssistantHistory.ts
└── src/vertexProvider.ts
```

Callables desplegados en `southamerica-west1`:

- `foodOrderAssistant`: genera y persiste una respuesta.
- `foodOrderAssistantHistory`: lista o borra el historial del pedido.

Ambos usan la codebase Firebase independiente `order-assistant` y la cuenta:

```text
order-assistant@chaski-food-9adba.iam.gserviceaccount.com
```

No se debe añadir esta funcionalidad a la codebase `food-local` ni a los archivos de Sumac.

## Uso de Vertex AI

El proveedor llama a Vertex AI mediante OAuth y Application Default Credentials. No utiliza una API key dentro de Android ni almacena claves en el repositorio.

Configuración actual:

```text
ORDER_ASSISTANT_ENABLED=true
ORDER_ASSISTANT_MODEL=gemini-3.8-flash
ORDER_ASSISTANT_RUNTIME=order-assistant@chaski-food-9adba.iam.gserviceaccount.com
```

El modelo es configurable y no debe fijarse desde el cliente. Cada llamada genera consumo facturable de Vertex AI.

## Datos enviados al modelo

Vertex recibe únicamente:

- identificador del pedido;
- estado;
- nombre del local;
- nombres de productos y cantidades;
- total y moneda;
- timestamps operativos permitidos;
- indicadores booleanos de repartidor y cancelación;
- pregunta actual y como máximo los últimos 8 mensajes.

No recibe UID, nombre del cliente, teléfono, dirección, coordenadas, PIN ni precios unitarios.

## Persistencia e idempotencia

Colecciones internas:

```text
order_assistant_requests/{hash(uid:requestId)}
order_assistant_threads/{hash(uid:orderId)}
order_assistant_threads/{threadId}/order_assistant_exchanges/{requestId}
```

`order_assistant_requests` impide que un reintento con el mismo UUID vuelva a pagar una llamada al modelo.

Cada intercambio guarda:

```text
requestId
uid
orderId
question
answer
createdAt
expiresAt
```

La escritura de la respuesta y del intercambio se realiza en una transacción. Android muestra como máximo 20 intercambios y envía al modelo solamente los últimos 8 mensajes.

Los hilos y mensajes tienen una retención de 30 días. Las políticas TTL están declaradas en `firestore.indexes.json`. El usuario también puede borrar inmediatamente su conversación desde la pantalla.

## Controles de seguridad

- Firebase Auth obligatorio.
- Verificación del ID token con comprobación de revocación.
- Comparación entre el UID del callable y el UID del token verificado.
- Un pedido ajeno y uno inexistente producen `not-found` sin revelar cuál caso ocurrió.
- Validación estricta de campos, tamaños, estados y versiones de contrato.
- Cambio de sesión cancela corrutinas y limpia mensajes en Android.
- La cuenta de servicio solo tiene permisos para Vertex, Firestore y lectura de Firebase Auth.
- La función está limitada a una instancia, concurrencia 4 y tiempo máximo controlado.

## Pruebas existentes

Backend:

```bash
npm --prefix functions-order-assistant test
```

Android:

```bash
bash gradlew :app:testDebugUnitTest \
  --tests "com.chaskifood.app.feature.orderassistant.*" \
  --no-configuration-cache
```

Casos cubiertos:

- entrada válida e inválida;
- rechazo de campos inesperados;
- pedido propio frente a pedido ajeno;
- proyección mínima del pedido;
- idempotencia y reintento;
- respuesta estructurada del modelo;
- contrato de historial;
- carga y borrado desde el ViewModel;
- descarte de respuestas cuando cambia la sesión.

## Límites y oportunidades para otra IA

Para evitar duplicación, una nueva IA no debería volver a implementar explicación del estado, tiempo de preparación, asignación del repartidor o historial del pedido.

Procesos distintos que pueden evaluarse por separado incluyen soporte para incidencias, análisis para propietarios, ayuda en la creación de catálogos o asistencia administrativa. Cualquiera de ellos debe tener su propia feature, contrato, cuenta de servicio, colecciones, límites y autorización; no debe reutilizar los permisos del asistente de pedidos solo por conveniencia.

Antes de ampliar capacidades de escritura o automatización, se debe diseñar autorización explícita y confirmación humana. Un modelo generativo no debe modificar datos críticos directamente.
