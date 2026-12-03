# Chaski Food: contexto para desarrollar otra función de IA

Referencia revisada: **03-12-2026**, rama **`IA`**, commit base **`e9ba234`** (`Fix: Corrección estetica del asistente`), con el ajuste local posterior que limita el botón flotante a Inicio. Las rutas de este documento son relativas a la raíz del repositorio, donde están `app/`, `functions/` y `gradlew.bat`.

## 1. Encargo y límites del trabajo

Este documento está dirigido al Codex del compañero que implementará **otra función de IA dentro de Chaski Food**. Su objetivo es permitir ese desarrollo sin interferir con el asistente gastronómico de Rodrigo ni con los servicios existentes.

**Instrucción del propietario: no modificar el asistente actual, su API `foodAssistant` ni `foodApi`.** Esto incluye sus contratos, configuración, permisos, datos privados y despliegues. Tampoco se necesita modificar `riderApi` ni las notificaciones para agregar una función de IA independiente.

La nueva función todavía no está definida en este documento: no hay una HU, proveedor, modelo, usuarios destinatarios ni fuentes de datos acordados aquí. Usa la descripción funcional que el compañero entregue junto con este archivo. Si esa descripción falta, solicita primero el objetivo, quién la usará y qué datos necesita.

Este archivo aporta contexto y restricciones; **no autoriza despliegues, cambios de IAM, reglas, secretos ni escrituras en datos reales**.

## 2. Punto de partida del repositorio

Antes de editar, comprueba tu propio clon:

```powershell
git branch --show-current
git status --short --branch
git log -1 --oneline
```

La referencia de esta entrega está en `IA`. No asumas que tu `main` u otra rama ya contiene estos cambios. No cambies de rama ni descartes trabajo local automáticamente; sigue la indicación del compañero sobre dónde trabajar.

Si aparecen `AGENTS.md` o instrucciones dentro de `contexto/`, léelas. No estaban presentes en el clon revisado para esta entrega y esas rutas están excluidas de Git. Omite `Export/`.

Consulta `docs/ARCHITECTURE.md` y `docs/GUIA_DESARROLLO.md` para orientarte. Algunas secciones conservan referencias históricas a otras ramas y a accesos antiguos del asistente: **para el estado actual prevalecen el código y el commit de referencia**. Hoy el acceso al asistente es flotante, como se explica abajo.

## 3. Arquitectura que utiliza la app

Android usa Kotlin, Jetpack Compose, Material 3, Hilt, corrutinas y `StateFlow`. El código está organizado por funcionalidades:

```text
app/src/main/java/com/chaskifood/app/
  feature/<funcionalidad>/presentation/  Pantallas y ViewModels
  feature/<funcionalidad>/domain/        Modelos y contratos
  feature/<funcionalidad>/data/          Repositorios, SDKs y módulos Hilt
  core/                                Sesión, permisos, navegación y red compartidos
  ui/                                  Tema y componentes
```

La pantalla consume estado del ViewModel. El ViewModel usa un repositorio; las llamadas a Firebase o al proveedor pertenecen a la capa de datos o al backend. No introduzcas llamadas a Gemini directamente desde un composable.

Firebase Auth identifica al usuario. El contexto compartido de acceso distingue cliente, propietario y responsable de local. La navegación usa guardas de autorización; mostrar una pantalla no sustituye la validación del servidor.

| Elemento existente | Función |
|---|---|
| `foodApi` | API HTTP de operación: acceso, cotizaciones, pedidos, dashboards y otros servicios de Food. |
| `foodAssistant` | Callable independiente para el asistente gastronómico actual. No es una ruta de `foodApi`. |
| `riderApi` | Integración logística entre sistemas. |
| Cloud Firestore | Datos persistidos y lecturas/escrituras permitidas por el contrato de cada función. |

El backend existente usa TypeScript, Node.js **22** y Cloud Functions v2. Su carpeta es `functions/` y su codebase en `firebase.json` se llama **`food-local`**. Ese nombre también se usa para Cloud: no significa que todo su contenido sea exclusivamente local.

## 4. Cómo funciona el asistente actual — solo lectura

### Flujo

```text
Botón flotante en MainScreen
  → ruta assistant en ChaskiNavHost
  → AssistantScreen / AssistantViewModel
  → AssistantRepository / FirebaseAssistantRepository
  → Firebase Functions SDK: callable foodAssistant
  → autenticar usuario y validar solicitud
  → recuperar dirección propia y catálogo filtrado en Firestore
  → Vertex AI / Gemini
  → validar selecciones y construir fichas con datos del servidor
  → mostrar respuesta, productos o locales en Android
```

El asistente recomienda comida y locales del catálogo real. No cambia pedidos, realiza pagos ni actúa como autoridad de precios o disponibilidad final.

### Acceso visual que debe conservarse

- Botón circular de **56 dp** con icono de robot, en la esquina inferior derecha **solo de la pestaña Inicio**, encima de la navegación inferior. No aparece en Buscar, Pedidos ni Cuenta.
- Está implementado en `feature/main/presentation/MainScreen.kt`, en el slot `floatingActionButton` de `Scaffold`.
- Se oculta cuando el teclado está visible y respeta el acceso a `ChaskiDestinations.ASSISTANT`.
- El callback `onOpenAssistant` abre la pantalla existente; no hay un segundo chat dentro del botón.
- Inicio recibe `bottomContentPadding` para que sus últimos elementos puedan desplazarse por encima del botón. Las demás pestañas no reservan ese espacio.
- Los accesos anteriores en forma de fila en Inicio y Cuenta fueron retirados.
- La dirección guardada se usa automáticamente, pero **ya no se muestra su texto ni su etiqueta en el asistente**. Sin una dirección válida se ofrece seleccionarla desde las direcciones guardadas.

No reemplaces este botón para abrir la nueva función, no lo dupliques ni coloques otro control encima de él. La nueva función necesita un acceso propio.

### Datos, cobertura y conversación

`AddressRepository` recupera la dirección seleccionada en el dispositivo para la cuenta actual. Android envía su ID y la versión de actualización; el servidor lee `users/{uid}/addresses/{addressId}` bajo la identidad autenticada. El cliente no elige el UID propietario.

El servidor filtra locales por negocio aprobado, local activo, estado operativo `OPEN`, horario de Lima y radio de reparto. La cobertura utiliza distancia en línea recta con la política existente del checkout; no es una ruta vial ni un ETA. Si falta el radio se usa el valor previsto por esa política, 5 km.

El catálogo del asistente es una **muestra acotada**, no una búsqueda exhaustiva: consulta hasta 101 documentos activos para detectar el límite, examina los primeros 100 y toma hasta 12 locales elegibles ordenados por distancia dentro de esa muestra. Prepara hasta 48 ofertas verificadas. Las respuestas pueden mostrar hasta **5 locales o 3 productos**, sin mezclar ambos tipos de ficha en la misma respuesta.

Los nombres, precios e identificadores de las fichas provienen de Firestore. El modelo devuelve índices que el servidor valida. Los precios están en unidades menores (`priceMinor`: 2500 representa S/ 25.00) y no incluyen reparto ni propina.

La conversación visible está en memoria del ViewModel. Se limpia al cambiar de sesión, de dirección seleccionada o de versión de esa dirección. Una respuesta de un contexto anterior se descarta. No hay una colección que almacene automáticamente todo el historial del chat.

`assistant_requests` conserva registros privados por UID y `requestId`, con huella de solicitud, estado y respuesta. Sirve para idempotencia: una consulta finalizada que se reintenta con el mismo ID y contenido devuelve la respuesta guardada sin repetir la llamada al modelo. No reutilizar esa colección para la nueva función. `assistant_usage` corresponde a contadores antiguos y ya no se usa para imponer cuotas; no borrar sus registros.

### Proveedor y comportamiento

La integración actual usa **Vertex AI con OAuth/ADC en el backend**, mediante `google-auth-library`. No usa una API key de Gemini dentro del APK ni Firebase AI Logic/App Check como transporte del asistente.

El comportamiento se define en `functions/src/assistant/vertexProvider.ts`, dentro de `systemInstruction`. No se entrenó un modelo propio: se envían instrucciones, historial acotado y una proyección del catálogo. El domicilio y las coordenadas guardadas no se incorporan a esa proyección para el modelo.

La instrucción diferencia saludos/ayuda (texto sin fichas), consultas sobre locales (fichas de locales) y recomendaciones de comida (fichas de productos). No alterar ese prompt para atender la nueva funcionalidad.

| Configuración actual | Valor observado en el código |
|---|---|
| Función / región | `foodAssistant` / `southamerica-west1` |
| Cuenta de ejecución | `food-assistant@chaski-food-9adba.iam.gserviceaccount.com` |
| Activación | `FOOD_ASSISTANT_ENABLED=true` |
| Cuenta configurable | `FOOD_ASSISTANT_RUNTIME` |
| Modelo configurable | `FOOD_GEMINI_MODEL`, valor por defecto `gemini-3.8-flash` |
| Ubicación de Vertex | Endpoint `global` |
| Timeout de función / proveedor / Android | 60 s / 20 s / 40 s |
| Instancias / concurrencia | `maxInstances: 1` / `concurrency: 4` |
| Entrada | Mensaje de hasta 1000 caracteres; historial de hasta 8 turnos |

El nombre del modelo describe esta implementación; verifica por separado el modelo y proveedor de la nueva función. No cambies los parámetros anteriores para compartir su configuración.

El asistente está abierto a cuentas autenticadas, con comprobación de sesión revocada/deshabilitada. Por decisión expresa se retiraron sus topes diarios propios por usuario/proyecto; siguen los límites técnicos indicados. Esto **no significa que las llamadas de IA sean gratuitas** ni define los límites de la función nueva.

### Contrato actual que no debe cambiarse

Ejemplo ficticio de los datos de una llamada callable a `foodAssistant`:

```json
{
  "requestId": "c46f0ab7-b77c-4182-b837-e962cb6fa009",
  "body": "¿Qué locales están abiertos?",
  "history": [],
  "addressId": "direccion-ejemplo",
  "addressVersion": 1796212800000
}
```

Ejemplo de respuesta de datos; el SDK callable se ocupa de su envoltura de transporte:

```json
{
  "contractVersion": 1,
  "mode": "GEMINI",
  "answer": "Estas son algunas opciones abiertas con cobertura.",
  "offers": [],
  "stores": [
    { "storeId": "local-ejemplo", "name": "Local de ejemplo", "distanceKm": 1.2 }
  ],
  "generatedAtEpochMillis": 1796212800000
}
```

Son ejemplos para entender el contrato, no para invocar esta API desde la función nueva. `addressId`/`addressVersion` son opcionales en el parser por compatibilidad con APKs anteriores; el APK actual envía su selección y los anteriores pueden usar la predeterminada remota. La versión de dirección se compara en milisegundos enteros para coincidir con el mapper de Android. `mode: CATALOG` se usa para la respuesta sin locales elegibles de la muestra.

## 5. Archivos y recursos que debes preservar

Prefijo Android: `app/src/main/java/com/chaskifood/app/`.

| Ruta | Restricción |
|---|---|
| `feature/assistant/**` | No modificar pantallas, ViewModel, modelos, repositorio, bindings Hilt ni transporte. |
| `functions/src/assistant/**` | No modificar `foodAssistant.ts`, `assistantService.ts`, `assistantCatalog.ts`, `assistantPolicy.ts` ni `vertexProvider.ts`. |
| `functions/**` en general | Mantener el backend existente en solo lectura para este trabajo. No añadir la función nueva en esta carpeta. |
| `functions/src/index.ts` | No agregar exports ni cambiar configuración: también define `foodApi`, `riderApi` y sus dependencias. |
| `functions/src/runtimeEnvironment.ts` | No ampliar su lista de targets ni debilitar validaciones para incorporar la nueva función. |
| `functions/src/foodApiHandler.ts` y servicios existentes | No añadir rutas, acciones ni cambios de comportamiento para la función nueva. |
| `feature/main/presentation/MainScreen.kt` | Preservar botón flotante, callback, permisos, visibilidad con teclado y espacio inferior. |
| `core/navigation/ChaskiNavHost.kt`, `ChaskiTab.kt`, `AccessNavigationPolicy.kt` | Preservar ruta `assistant`, bloque de `AssistantScreen` y autorizaciones actuales. |
| `feature/home`, `profile`, `search`, `orders`, `business` | Preservar el `bottomContentPadding` del botón flotante al modificar una pantalla compartida. |
| `firebase.json`, reglas e índices existentes | No cambiar para incorporar o publicar la nueva IA. |
| Variables `FOOD_ASSISTANT_*` y `FOOD_GEMINI_MODEL` | No cambiar, eliminar ni reutilizar como configuración de la función nueva. |
| Cuenta `food-assistant`, IAM y función Cloud `foodAssistant` | No cambiar permisos, identidad, configuración, tráfico ni desplegar. |
| `assistant_requests`, `assistant_usage` | No reutilizar, borrar ni migrar. |

Las pruebas existentes del asistente también se preservan: `functions/test/assistantPolicy.test.ts`, `functions/test/assistantQuota.emulator.ts` y `app/src/test/java/com/chaskifood/app/feature/assistant/presentation/AssistantViewModelTest.kt`.

Puede ser necesario **agregar una ruta y un acceso propios** en archivos Android compartidos. Haz cambios aditivos y pequeños, sin modificar los bloques del asistente, conceder permisos generales ni cambiar las guardas de otras funcionalidades. No reescribas `MainScreen` o `ChaskiNavHost` completos para integrar la nueva pantalla.

## 6. Cómo desarrollar la nueva función sin tocar esas APIs

La propuesta de separación es la siguiente. **Los nombres son ejemplos; estas carpetas y esta función todavía no existen.**

```text
app/src/main/java/com/chaskifood/app/feature/nuevaia/
  presentation/                 Pantalla y ViewModel propios
  domain/                       Contratos y modelos propios
  data/                         Repositorio y DI propios

functions-nueva-ia/
  src/index.ts                  Exporta únicamente la nueva función
  src/...                       Validación, servicio y proveedor propios
  test/                         Pruebas puntuales con datos ficticios
  package.json
  package-lock.json
  tsconfig.json
  .gitignore

firebase.nueva-ia.json           Configuración independiente del nuevo backend
```

- Usar un nombre de función distinto, por ejemplo `foodNuevaIa`, y una codebase distinta de `food-local`.
- La configuración de despliegue nueva debe apuntar a `functions-nueva-ia/` y declarar solo el backend nuevo. No exportar la nueva función desde el `functions/src/index.ts` existente.
- Tener variables, activación, identidad de ejecución y, si hacen falta, secretos propios. No reutilizar la cuenta `food-assistant` ni sus parámetros.
- Definir entrada y respuesta propias, con versión y validación. No extender el contrato de `foodAssistant` con un campo `action` para convertirlo en un servicio genérico.
- Si se persisten resultados, usar una colección propia y validar propietario y sesión en el backend. Separar nombres no sustituye la autorización: Admin SDK no queda restringido por las reglas de cliente de Firestore.
- No importar `functions/src/index.ts` ni arrancar servicios existentes desde el backend nuevo. Evitar imports entre los dos árboles de fuentes que obliguen a cambiar su compilación o empaquetado.
- Se pueden leer contratos y utilidades existentes como referencia. No mover ni refactorizar código del asistente/`foodApi` para crear una librería compartida durante esta tarea.
- No colocar claves de proveedor, tokens de servicio ni credenciales administrativas en Android, `BuildConfig`, Git o documentación.

**Detalle de Hilt/Firebase:** `AssistantDataModule`, dentro de `FirebaseAssistantRepository.kt`, ya proporciona `FirebaseFunctions` sin qualifier para `southamerica-west1`. No agregues otro binding sin qualifier del mismo tipo. Si necesitas una configuración distinta, utiliza una dependencia identificada para la nueva función sin editar ese módulo. Recuerda que el SDK puede compartir instancia por app/región: no reconfigures `useEmulator` de una instancia compartida y afectes al asistente.

## 7. Entornos, configuración local y publicación

| Entorno | Uso |
|---|---|
| `demo-chaski-hu15` | Emuladores con datos ficticios; sin credenciales ni datos reales. |
| `chaski-food-9adba` | Proyecto Firebase real compartido; región de Functions existente `southamerica-west1`. |

El asistente actual se bloquea deliberadamente en `LOCAL`: no llama a Vertex con datos del emulador. Para la función nueva usa un proveedor ficticio en sus pruebas locales. No elimines ese bloqueo del asistente para probar tu desarrollo.

Android valida que el `google-services.json` coincida con el modo de compilación. Este archivo y `local.properties` son personales y están ignorados por Git; un clon nuevo necesita su configuración autorizada. No reemplaces los archivos personales del compañero automáticamente.

No pongas propiedades `chaski*` en el `gradle.properties` versionado. Usa argumentos `-P` o la configuración personal indicada en `docs/GUIA_DESARROLLO.md`.

Una compilación de Android para el proyecto real, una vez que el compañero tenga el JSON correcto, usa:

```powershell
.\gradlew.bat :app:assembleDebug -PchaskiFirebaseMode=CONECTADO -PchaskiConnectedProjectId=chaski-food-9adba -PchaskiCheckoutApiBaseUrl=https://foodapi-u65lcqarqa-tl.a.run.app/api/v1/ --console=plain
```

La URL anterior sigue siendo la de operación de Food; **no debe reemplazarse por el backend nuevo**. La nueva IA debe tener su transporte/configuración aparte.

Si se crea el backend propuesto, compilar su propia carpeta con su propio script; no modificar scripts ni dependencias de `functions/` para compilarlo. Las exclusiones de `functions/.gitignore` no cubren automáticamente un directorio hermano: el backend nuevo necesita sus propias exclusiones de `.env*`, credenciales y archivos generados.

No ejecutar `firebase deploy` general, `--only functions` general ni `gcloud run deploy` sobre servicios existentes. Una futura publicación debe solicitarse y concretarse para **el nombre de la nueva función y su codebase/configuración independientes**, verificando que no actualice o elimine funciones del equipo. La autorización previa de Rodrigo para `foodAssistant` no se extiende a un backend nuevo.

## 8. Validación y entrega al equipo

Haz una compilación de Android si cambias la app y pruebas puntuales de las reglas relevantes de tu nueva función. Usa dobles del proveedor para no generar llamadas de pago en pruebas automáticas. No ejecutes toda la batería ni escribas pruebas que solo repitan la implementación de un cambio visual.

Antes de entregar, revisa `git diff --stat` y el diff completo: no debe haber cambios en `feature/assistant/**`, `functions/**`, las APIs existentes, sus variables ni sus recursos Cloud. Si tocaste navegación o una pantalla compartida, comprueba que el cambio sea únicamente el acceso/ruta nuevo y que preserve el botón flotante.

La entrega debe indicar:

1. Qué problema resuelve la función, quién puede usarla y desde dónde se abre.
2. Carpetas y archivos agregados; cambios mínimos en archivos compartidos.
3. Backend, nombre de función, codebase, contrato y proveedor/modelo propios.
4. Datos utilizados, persistencia, validación de identidad, tratamiento de errores y costos/límites acordados.
5. Qué se compiló/probó y qué queda pendiente de comprobación manual o configuración.
6. Si se publicó algo, el recurso exacto y la autorización correspondiente; si no, dejarlo explícito.

No crear ramas, commits, pushes, despliegues ni documentos adicionales por rutina. Seguir lo que solicite el compañero en su sesión. No declarar una función terminada si solo se implementó la pantalla o si el proveedor real aún no responde.

## 9. Texto inicial para acompañar este archivo al otro Codex

> Lee `CONTEXTO_IA_PARA_COMPANERO.md` y comprueba el estado de mi clon antes de editar. Vamos a implementar la función de IA que te describiré a continuación. Debe tener pantalla, contratos y backend independientes. No modifiques el asistente gastronómico de Rodrigo, su botón flotante, `feature/assistant/**`, `functions/**`, `foodAssistant` ni `foodApi`. No reutilices sus variables, identidad de ejecución o datos privados. Si necesitas navegación compartida, agrega solo la ruta/acceso de la función nueva y conserva los bloques existentes. Avanza con cambios locales y validación proporcional; cualquier publicación o cambio en Firebase/Google Cloud requiere mi instrucción específica sobre el recurso nuevo. No crees ramas ni hagas commits o pushes salvo que te lo pida.
